package com.novo.drive.presentation.files

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.util.ArrayDeque
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class IplusLocalStorageItem(
    val file: File,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModified: Long,
    val extension: String
)

typealias LocalStorageItem = IplusLocalStorageItem

object IplusLocalFileOperations {

    /**
     * Formats bytes into clean human-readable binary IEC notation with 2 decimal precision.
     */
    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var size = bytes.toDouble()
        var unitIndex = 0
        while (size >= 1024.0 && unitIndex < units.size - 1) {
            size /= 1024.0
            unitIndex++
        }
        return if (unitIndex == 0) {
            "${bytes} B"
        } else {
            "%.1f %s".format(size, units[unitIndex])
        }
    }

    private fun canonicalSafe(file: File): File = runCatching { file.canonicalFile }.getOrElse { file.absoluteFile }

    private fun isSameOrDescendant(source: File, destination: File): Boolean {
        val srcPath = canonicalSafe(source).toPath().normalize()
        val destPath = canonicalSafe(destination).toPath().normalize()
        return destPath == srcPath || (source.isDirectory && destPath.startsWith(srcPath))
    }

    /**
     * Generates a unique destination file in [targetDir] if a file named [sourceName] already exists.
     */
    fun resolveUniqueCopyDestination(targetDir: File, source: File): File {
        val initial = File(targetDir, source.name)
        if (!initial.exists()) return initial
        val isDir = source.isDirectory
        val baseName = if (isDir) source.name else source.nameWithoutExtension
        val ext = if (isDir || source.extension.isEmpty()) "" else ".${source.extension}"
        var index = 1
        while (true) {
            val candidate = File(targetDir, "$baseName ($index)$ext")
            if (!candidate.exists()) return candidate
            index++
        }
    }

    /**
     * High-speed Zero-Copy Kernel DMA Transfer via Linux sendfile(2) / FileChannel.
     */
    suspend fun copyFileZeroCopy(source: File, destination: File): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            if (!source.exists()) return@runCatching false
            if (isSameOrDescendant(source, destination)) return@runCatching false
            if (source.isDirectory) {
                copyDirectoryRecursively(source, destination)
            } else {
                destination.parentFile?.mkdirs()
                var expectedSize = 0L
                var transferred = 0L
                FileInputStream(source).channel.use { srcChannel ->
                    FileOutputStream(destination).channel.use { destChannel ->
                        expectedSize = srcChannel.size()
                        while (transferred < expectedSize) {
                            val count = destChannel.transferFrom(srcChannel, transferred, expectedSize - transferred)
                            if (count <= 0) break
                            transferred += count
                        }
                    }
                }
                if (transferred < expectedSize) {
                    runCatching { destination.delete() }
                    return@runCatching false
                }
                destination.setLastModified(source.lastModified())
                true
            }
        }.getOrDefault(false)
    }

    private suspend fun copyDirectoryRecursively(sourceDir: File, destDir: File): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            if (!sourceDir.exists() || !sourceDir.isDirectory) return@runCatching false
            if (isSameOrDescendant(sourceDir, destDir)) return@runCatching false
            if (!destDir.exists() && !destDir.mkdirs()) return@runCatching false
            val children = sourceDir.listFiles() ?: return@runCatching false
            for (child in children) {
                val target = File(destDir, child.name)
                val ok = if (child.isDirectory) {
                    copyDirectoryRecursively(child, target)
                } else {
                    copyFileZeroCopy(child, target)
                }
                if (!ok) return@runCatching false
            }
            true
        }.getOrDefault(false)
    }

    /**
     * Atomic POSIX move if on same filesystem; otherwise zero-copy fallback with delete.
     */
    suspend fun moveFile(source: File, destination: File): Boolean = withContext(Dispatchers.IO) {
        if (!source.exists()) return@withContext false
        val srcCanon = canonicalSafe(source).toPath().normalize()
        val destCanon = canonicalSafe(destination).toPath().normalize()
        if (srcCanon == destCanon) return@withContext true
        if (source.isDirectory && destCanon.startsWith(srcCanon)) return@withContext false
        if (source.renameTo(destination)) return@withContext true
        val copied = copyFileZeroCopy(source, destination)
        if (copied) {
            deleteRecursivelySafe(source)
        } else {
            false
        }
    }

    /**
     * Non-recursive iterative Breadth-First Search (BFS) directory delete to avoid stack overflow.
     */
    suspend fun deleteRecursivelySafe(root: File): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            if (!root.exists()) return@runCatching true
            if (!root.isDirectory) return@runCatching root.delete()

            val dirsToClean = ArrayDeque<File>()
            val stack = ArrayDeque<File>()
            stack.push(root)

            while (stack.isNotEmpty()) {
                val current = stack.pop()
                dirsToClean.push(current)
                val children = current.listFiles() ?: continue
                for (child in children) {
                    if (child.isDirectory) {
                        stack.push(child)
                    } else {
                        child.delete()
                    }
                }
            }

            while (dirsToClean.isNotEmpty()) {
                dirsToClean.pop().delete()
            }
            !root.exists()
        }.getOrDefault(false)
    }

    /**
     * Renames a file or directory.
     */
    suspend fun rename(file: File, newName: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val target = File(file.parentFile, newName)
            if (target.exists()) return@runCatching false
            file.renameTo(target)
        }.getOrDefault(false)
    }

    /**
     * Resolves storage roots (Internal primary storage and SD cards).
     */
    fun getStorageRoots(): List<File> {
        val roots = mutableListOf<File>()
        val primary = File("/storage/emulated/0")
        if (primary.exists() && primary.canRead()) {
            roots.add(primary)
        } else {
            val userHome = File(System.getProperty("user.home", "/"))
            if (userHome.exists() && userHome.canRead()) roots.add(userHome)
        }

        // Check external SD card mounts
        val storageDir = File("/storage")
        if (storageDir.exists() && storageDir.isDirectory) {
            storageDir.listFiles()?.forEach { file ->
                if (file.name != "emulated" && file.name != "self" && file.canRead()) {
                    roots.add(file)
                }
            }
        }
        return roots.distinctBy { it.absolutePath }
    }
}

typealias LocalFileOperations = IplusLocalFileOperations

