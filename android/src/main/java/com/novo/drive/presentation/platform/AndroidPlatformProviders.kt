package com.novo.drive.presentation.platform

import android.Manifest
import android.app.Activity
import android.os.Build
import android.os.Environment
import android.provider.OpenableColumns
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.novo.drive.BuildConfig
import com.novo.drive.R
import com.novo.drive.core.files.DocumentTreePaths
import com.novo.drive.core.files.StandardBackupFolder
import com.novo.drive.core.permissions.manifestPermission
import com.novo.drive.core.permissions.openAllFilesAccess
import com.novo.drive.core.permissions.openAppSettings
import com.novo.drive.core.permissions.openBatteryOptimization
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.novo.drive.presentation.platform.FileOpener
import com.novo.drive.presentation.platform.LocalFileOpener
import com.novo.drive.domain.model.AppTheme
import com.novo.drive.domain.model.UserPreferences
import com.novo.drive.domain.repository.SettingsRepository
import com.novo.drive.presentation.applock.requireDeviceOwner
import com.novo.drive.presentation.common.openLink
import com.novo.drive.presentation.common.shareLocalFiles
import com.novo.drive.presentation.components.FileSystemFolderPickerDialog
import com.novo.drive.presentation.components.FolderListResult
import com.novo.drive.presentation.components.LocalFolderItem
import com.novo.drive.presentation.player.IplusPlayerActivity
import com.novo.drive.presentation.theme.IplusDriveTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.io.File

@Composable
fun ProvidePlatformActions(content: @Composable () -> Unit) {
    val capabilities = koinInject<PlatformCapabilities>()
    val settingsRepository = koinInject<SettingsRepository>()
    val context = LocalContext.current
    val activity = LocalActivity.current

    val prefs by settingsRepository.preferences.collectAsStateWithLifecycle(UserPreferences())
    val darkTheme = when (prefs.theme) {
        AppTheme.LIGHT -> false
        AppTheme.DARK,
        AppTheme.CYBER_GUARD,
        AppTheme.HUSSUU_CYBER,
        AppTheme.MINIMAL_DRIVE,
        AppTheme.DONUT_NEON -> true
        AppTheme.SYSTEM -> isSystemInDarkTheme()
    }

    val urlOpener = remember(context) { UrlOpener { url -> openLink(context, url) } }
    val telegramLinkOpener = remember(context) { AndroidTelegramLinkOpener(context) }

    var activeFolderPickerCallback by remember { mutableStateOf<((PickResult) -> Unit)?>(null) }

    val folderCallback = remember { CallbackHolder<PickResult>() }
    val folderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        val path = uri?.let { DocumentTreePaths.treeToFilePath(context, it) }
        folderCallback.fire(
            when {
                uri == null -> PickResult.Canceled
                path == null -> PickResult.Unreadable
                else -> PickResult.Picked(path)
            }
        )
    }
    val folderPicker = remember {
        FolderPicker { onPicked ->
            activeFolderPickerCallback = onPicked
        }
    }

    val fileCallback = remember { CallbackHolder<PickResult>() }
    val pickerScope = rememberCoroutineScope()
    val fileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) {
            fileCallback.fire(PickResult.Canceled)
            return@rememberLauncherForActivityResult
        }
        pickerScope.launch {
            val resolved = withContext(Dispatchers.IO) {
                val direct = DocumentTreePaths.documentToFilePath(context, uri)
                if (direct != null && File(direct).canRead()) {
                    direct
                } else {
                    stagePickedDocument(context, uri)
                }
            }
            fileCallback.fire(
                if (resolved == null) PickResult.Unreadable else PickResult.Picked(resolved)
            )
        }
    }
    val filePicker = remember {
        FilePicker { onPicked ->
            fileCallback.arm(onPicked)
            fileLauncher.launch(arrayOf("*/*"))
        }
    }

    val multiCallback = remember { CallbackHolder<List<String>>() }
    val multiLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        // Retain long-lived permission when the provider supports it (e.g. profile photo);
        // temporary grants still work for immediate imports like uploads or chat attachments.
        val references = uris.map { uri ->
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            uri.toString()
        }
        multiCallback.fire(references)
    }
    val multiFilePicker = remember {
        MultiFilePicker { onPicked ->
            multiCallback.arm(onPicked)
            multiLauncher.launch(arrayOf("*/*"))
        }
    }

    val fileOpener = remember(context) {
        FileOpener { file ->
            runCatching {
                val ext = file.extension.lowercase()
                val isVideo = ext in listOf("mp4", "mkv", "avi", "mov", "webm", "flv", "3gp", "ts", "m4v")
                val isAudio = ext in listOf("mp3", "m4a", "flac", "wav", "ogg", "aac", "opus", "wma")

                if (isVideo || isAudio) {
                    IplusPlayerActivity.play(context, file, isAudio)
                } else {
                    val uri = FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        file
                    )
                    val mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                        ?: when (ext) {
                            "jpg", "jpeg", "png", "webp", "gif", "bmp" -> "image/*"
                            "pdf" -> "application/pdf"
                            "apk" -> "application/vnd.android.package-archive"
                            "zip", "rar", "7z", "tar", "gz" -> "application/zip"
                            "txt" -> "text/plain"
                            "doc", "docx" -> "application/msword"
                            "xls", "xlsx" -> "application/vnd.ms-excel"
                            "ppt", "pptx" -> "application/vnd.ms-powerpoint"
                            else -> "*/*"
                        }
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, mimeType)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(Intent.createChooser(intent, file.name).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                }
            }.onFailure { err ->
                android.widget.Toast.makeText(
                    context,
                    com.novo.drive.core.common.bi("No app found to open this file.", "ফাইলটি খোলার জন্য কোনো অ্যাপ পাওয়া যায়নি"),
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    val fileSharer = remember(context) {
        FileSharer { paths, mimeType, chooserTitle ->
            shareLocalFiles(context, paths, mimeType, chooserTitle)
        }
    }

    val consentCallback = remember { CallbackHolder<Boolean>() }
    val consentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        consentCallback.fire(result.resultCode == Activity.RESULT_OK)
    }
    val deleteConsentLauncher = remember {
        DeleteConsentLauncher { request, onResult ->
            consentCallback.arm(onResult)
            consentLauncher.launch(IntentSenderRequest.Builder(request).build())
        }
    }

    val permissionCallback = remember { CallbackHolder<Unit>() }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissionCallback.fire(Unit) }
    val permissionRequester = remember {
        PermissionRequester { permissions, onDone ->
            val manifest = buildSet {
                permissions.mapNotNullTo(this) { it.manifestPermission }
                if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
                    Manifest.permission.READ_EXTERNAL_STORAGE in this
                ) {
                    add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                }
            }.toList()
            if (manifest.isEmpty()) {
                onDone()
            } else {
                permissionCallback.arm { onDone() }
                permissionLauncher.launch(manifest.toTypedArray())
            }
        }
    }

    val systemScreens = remember(context) {
        object : SystemScreens {
            override fun openAppSettings() = openAppSettings(context)
            override fun openAllFilesAccess() = openAllFilesAccess(context)
            override fun openBatteryOptimization() = openBatteryOptimization(context)
        }
    }

    val deviceOwnerGate = remember(activity) {
        DeviceOwnerGate { title, subtitle, onDenied, onConfirmed ->
            requireDeviceOwner(
                activity = activity as? FragmentActivity,
                title = title,
                subtitle = subtitle,
                onDenied = onDenied,
                onConfirmed = onConfirmed
            )
        }
    }

    val standardFolders = remember {
        StandardBackupFolder.entries.map { StandardFolderOption(it.labelRes, it.path) }
    }
    val appIcon: @Composable (Modifier) -> Unit = { modifier ->
        AsyncImage(
            model = R.mipmap.ic_launcher,
            contentDescription = null,
            modifier = modifier
        )
    }

    val externalStorageRoot = remember {
        Environment.getExternalStorageDirectory().absolutePath
    }

    CompositionLocalProvider(
        LocalAppIcon provides appIcon,
        LocalFileOpener provides fileOpener,
        LocalStandardFolders provides standardFolders,
        LocalUrlOpener provides urlOpener,
        LocalTelegramLinkOpener provides telegramLinkOpener,
        LocalFolderPicker provides folderPicker,
        LocalFilePicker provides filePicker,
        LocalMultiFilePicker provides multiFilePicker,
        LocalFileSharer provides fileSharer,
        LocalDeleteConsentLauncher provides deleteConsentLauncher,
        LocalPermissionRequester provides permissionRequester,
        LocalSystemScreens provides systemScreens,
        LocalDeviceOwnerGate provides deviceOwnerGate,
        LocalAppVersion provides BuildConfig.VERSION_NAME,
        LocalPlatformScreens provides AndroidPlatformScreens,
        LocalPlatformCapabilities provides capabilities
    ) {
        content()

        activeFolderPickerCallback?.let { callback ->
            IplusDriveTheme(
                appTheme = prefs.theme,
                darkTheme = darkTheme,
                dynamicColor = prefs.dynamicColor
            ) {
                FileSystemFolderPickerDialog(
                    rootPath = externalStorageRoot,
                    listSubfolders = { path ->
                        withContext(Dispatchers.IO) {
                            val dir = File(path)
                            val javaFiles = runCatching { dir.listFiles() }.getOrNull()
                            if (javaFiles == null) {
                                FolderListResult.Unreadable
                            } else {
                                val items = javaFiles.filter { it.isDirectory }
                                    .sortedBy { it.name.lowercase() }
                                    .map { LocalFolderItem(it.name, it.absolutePath) }
                                FolderListResult.Success(items)
                            }
                        }
                    },
                    createSubfolder = { parentPath, name ->
                        withContext(Dispatchers.IO) {
                            runCatching { File(parentPath, name).mkdir() }.getOrDefault(false)
                        }
                    },
                    onUseSaf = {
                        val cb = callback
                        activeFolderPickerCallback = null
                        folderCallback.arm(cb)
                        folderLauncher.launch(null)
                    },
                    onConfirm = { path ->
                        activeFolderPickerCallback = null
                        callback(PickResult.Picked(path))
                    },
                    onDismiss = {
                        activeFolderPickerCallback = null
                        callback(PickResult.Canceled)
                    }
                )
            }
        }
    }
}

private fun stagePickedDocument(context: android.content.Context, uri: Uri): String? = runCatching {
    val name = runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "picked_file"
    val safeName = com.novo.drive.core.files.FileNameUtils.sanitize(name)
    val dir = File(context.cacheDir, "picked").apply { mkdirs() }
    val target = File(dir, "${System.nanoTime()}_$safeName")
    val copied = context.contentResolver.openInputStream(uri)?.use { input ->
        target.outputStream().buffered().use { output -> input.copyTo(output) }
        true
    } ?: false
    if (!copied) {
        target.delete()
        null
    } else {
        target.absolutePath
    }
}.getOrNull()
