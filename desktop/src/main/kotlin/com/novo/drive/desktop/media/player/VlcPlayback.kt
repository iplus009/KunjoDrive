package com.novo.drive.desktop.media.player

import com.novo.drive.core.common.SafeLog
import com.sun.jna.NativeLibrary
import com.sun.jna.Platform
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import uk.co.caprica.vlcj.binding.support.runtime.RuntimeUtil
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.factory.discovery.NativeDiscovery

/**
 * Prefers the bundled libVLC (Windows, macOS, Linux AppImage), then the distro or system VLC;
 * without either, previews keep the external player.
 */
object VlcPlayback {

    private val initialized = AtomicBoolean(false)

    val factory: MediaPlayerFactory? by lazy {
        initialized.set(true)
        runCatching { createFactory() }
            .onFailure { SafeLog.w(TAG, "Inline playback unavailable: ${it.message}") }
            .getOrNull()
    }

    val available: Boolean get() = factory != null

    fun release() {
        if (initialized.compareAndSet(true, false)) {
            runCatching { factory?.release() }
        }
    }

    private fun createFactory(): MediaPlayerFactory {
        val bundle = bundled()
        if (bundle != null) {
            val bundledFactory = runCatching {
                bundle.plugins?.let { setPluginPath(it) }
                val vlcName = RuntimeUtil.getLibVlcLibraryName()
                val vlcCoreName = RuntimeUtil.getLibVlcCoreLibraryName()
                NativeLibrary.addSearchPath(vlcName, bundle.libraries.absolutePath)
                NativeLibrary.addSearchPath(vlcCoreName, bundle.libraries.absolutePath)
                if (Platform.isMac()) {
                    runCatching { NativeLibrary.getInstance(vlcCoreName) }
                }
                MediaPlayerFactory(null as NativeDiscovery?, LIBVLC_ARGS)
            }.onFailure {
                SafeLog.w(TAG, "Bundled libVLC failed (${it.message}); falling back to system discovery")
            }.getOrNull()
            if (bundledFactory != null) return bundledFactory
        }
        return MediaPlayerFactory(NativeDiscovery(), LIBVLC_ARGS)
    }

    private fun bundled(): VlcBundle? {
        appImageBundle()?.let { return it }
        val root = System.getProperty("compose.application.resources.dir")
            ?.let { File(it, "vlc") }
            ?: return null
        if (File(root, "libvlc.dll").exists()) return VlcBundle(root, null)

        val libraries = File(root, "lib")
        if (!File(libraries, "libvlc.dylib").exists()) return null
        return VlcBundle(libraries, File(root, "plugins").takeIf { it.isDirectory })
    }

    private fun appImageBundle(): VlcBundle? {
        val libraries = System.getenv("APPDIR")?.takeIf { it.isNotBlank() }?.let { File(it, "usr/lib") }
            ?: return null
        if (!File(libraries, "libvlc.so.5").exists()) return null
        return VlcBundle(libraries, File(libraries, "vlc/plugins").takeIf { it.isDirectory })
    }

    private fun setPluginPath(plugins: File) {
        runCatching { PosixLibC.INSTANCE.setenv(PLUGIN_ENV_NAME, plugins.absolutePath, 1) }
            .onFailure { SafeLog.w(TAG, "Could not point libVLC at the bundled plugins") }
    }

    private val LIBVLC_ARGS = listOf("--no-video-title-show", "--quiet")
    private const val PLUGIN_ENV_NAME = "VLC_PLUGIN_PATH"
    private const val TAG = "VlcPlayback"
}
