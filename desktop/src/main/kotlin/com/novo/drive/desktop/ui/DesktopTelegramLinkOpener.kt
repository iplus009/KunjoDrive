package com.novo.drive.desktop.ui

import com.novo.drive.presentation.platform.TelegramLinkOpener
import com.sun.jna.Platform
import java.awt.Desktop
import java.io.File
import java.net.URI

/**
 * Windows registers tg: in the registry, macOS checks Telegram.app / open -Ra, and Linux uses
 * xdg-mime, so the probe launches nothing.
 */
class DesktopTelegramLinkOpener : TelegramLinkOpener {

    override val canOpenTelegram: Boolean by lazy {
        when {
            Platform.isWindows() -> runCatching {
                ProcessBuilder("reg", "query", "HKEY_CLASSES_ROOT\\tg")
                    .redirectErrorStream(true)
                    .start()
                    .apply { inputStream.readBytes() }
                    .waitFor() == 0
            }.getOrDefault(false)

            Platform.isMac() -> runCatching {
                val home = System.getProperty("user.home").orEmpty()
                File("/Applications/Telegram.app").exists() ||
                    (home.isNotEmpty() && File(home, "Applications/Telegram.app").exists()) ||
                    ProcessBuilder("open", "-Ra", "Telegram")
                        .redirectErrorStream(true)
                        .start()
                        .apply { inputStream.readBytes() }
                        .waitFor() == 0
            }.getOrDefault(false)

            else -> runCatching {
                val handler = ProcessBuilder("xdg-mime", "query", "default", "x-scheme-handler/tg")
                    .redirectErrorStream(true)
                    .start()
                    .apply { waitFor() }
                    .inputStream.bufferedReader().use { it.readText() }.trim()
                handler.isNotEmpty() && handler != "No application registered"
            }.getOrDefault(false)
        }
    }

    override fun open(link: String): Boolean = openDesktopUri(link)
}

internal fun openDesktopUri(link: String): Boolean {
    val uri = runCatching { URI(link) }.getOrNull() ?: return false
    val browsed = runCatching {
        if (Desktop.isDesktopSupported()) {
            val desktop = Desktop.getDesktop()
            if (desktop.isSupported(Desktop.Action.BROWSE)) {
                desktop.browse(uri)
                return@runCatching true
            }
        }
        false
    }.getOrDefault(false)
    if (browsed) return true

    val command = when {
        Platform.isLinux() -> listOf("xdg-open", link)
        Platform.isMac() -> listOf("open", link)
        Platform.isWindows() -> listOf("rundll32", "url.dll,FileProtocolHandler", link)
        else -> return false
    }
    return runCatching {
        ProcessBuilder(command)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        true
    }.getOrDefault(false)
}
