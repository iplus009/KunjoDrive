// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.android.kotlin.multiplatform.library) apply false
    alias(libs.plugins.compose.multiplatform) apply false
}

allprojects {
    val isWindowsHost = System.getProperty("os.name").orEmpty().lowercase().contains("win")
    tasks.withType<Test>().configureEach {
        if (isWindowsHost) {
            jvmArgs("-Dfile.encoding=UTF-8")
            doFirst {
                val path = projectDir.absolutePath
                val jnuCharset = runCatching {
                    java.nio.charset.Charset.forName(System.getProperty("sun.jnu.encoding", "UTF-8"))
                }.getOrDefault(Charsets.UTF_8)
                if (path.any { it.code > 127 } && !jnuCharset.newEncoder().canEncode(path)) {
                    logger.warn(
                        "Workspace path '{}' cannot be encoded by Windows native code page ({}). " +
                            "JDK test workers may fail with ClassNotFoundException; run Gradle from an ASCII path/junction " +
                            "(e.g. D:\\Projects\\Sanchayika) or enable Windows UTF-8 system locale.",
                        path,
                        jnuCharset.name()
                    )
                }
            }
        } else {
            jvmArgs("-Dfile.encoding=UTF-8", "-Dsun.jnu.encoding=UTF-8")
        }
    }
}
