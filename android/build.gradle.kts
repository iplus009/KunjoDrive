import com.android.build.api.variant.FilterConfiguration
import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.novo.drive"
    compileSdk {
        version = release(37)
    }

    val isWindowsHost = System.getProperty("os.name").orEmpty().lowercase().contains("win")
    val hasNonAsciiPath = projectDir.absolutePath.any { it.code > 127 }
    val forceNativeBuild = providers.gradleProperty("forceNativeBuild").orNull?.toBoolean() == true
    val enableNativeBuild = !(isWindowsHost && hasNonAsciiPath) || forceNativeBuild

    defaultConfig {
        applicationId = "com.novo.drive"
        minSdk = 26
        targetSdk = 37
        versionCode = libs.versions.appVersionCode.get().toInt()
        versionName = libs.versions.appVersion.get()

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters.addAll(listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64"))
        }

        if (enableNativeBuild) {
            externalNativeBuild {
                cmake {
                    cppFlags += "-std=c++17"
                }
            }
        }
    }

    if (!enableNativeBuild) {
        val cppFiles = file("src/main/cpp").walkTopDown().filter { it.isFile }.toList()
        val newestCpp = cppFiles.maxOfOrNull { it.lastModified() } ?: 0L
        val prebuiltAbis = listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
        val prebuiltSos = prebuiltAbis.map { file("src/main/jniLibs/$it/libnovo_core.so") }
        val missingAbis = prebuiltAbis.filterIndexed { i, _ -> !prebuiltSos[i].isFile }
        val staleAbis = prebuiltAbis.filterIndexed { i, _ ->
            prebuiltSos[i].isFile && newestCpp > prebuiltSos[i].lastModified()
        }
        logger.warn(
            "Skipping CMake native build (libnovo_core.so) because Windows Ninja cannot build inside non-ASCII path '${projectDir.absolutePath}'. Use an ASCII workspace path (or -PforceNativeBuild=true) to compile libnovo_core.so locally; Linux CI builds it automatically."
        )
        if (missingAbis.isNotEmpty()) {
            logger.warn(
                "Prebuilt libnovo_core.so is missing for ABIs: ${missingAbis.joinToString(", ")}. Built APKs will fall back to JvmFallbackSecurityDelegate on those ABIs."
            )
        }
        if (staleAbis.isNotEmpty()) {
            logger.warn(
                "C++ sources under android/src/main/cpp are newer than prebuilt jniLibs/*/libnovo_core.so for ABIs: ${staleAbis.joinToString(", ")}. Rebuild from an ASCII path (e.g. D:\\Projects\\Sanchayika) to avoid packaging stale native binaries."
            )
        }
    } else {
        sourceSets {
            getByName("main") {
                jniLibs.setSrcDirs(emptyList<Any>())
            }
        }
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
                version = "3.22.1"
            }
        }
    }

    val splitAbis = providers.gradleProperty("splitAbis").orNull?.toBoolean() ?: false
    splits {
        abi {
            isEnable = splitAbis
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
            isUniversalApk = splitAbis
        }
    }

    val envProps = Properties().apply {
        val f = rootProject.file(".env")
        if (f.exists()) {
            FileInputStream(f).use { load(it) }
        }
    }
    val keystorePath = System.getenv("KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
        ?: envProps.getProperty("KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
    val officialReleaseKeystore = if (keystorePath != null) {
        file(keystorePath)
    } else {
        rootProject.file("certs/kunjo-release.jks")
    }
    val resolvedStorePassword = System.getenv("KEYSTORE_PASSWORD")
        ?: envProps.getProperty("KEYSTORE_PASSWORD")
        ?: (project.findProperty("KEYSTORE_PASSWORD") as? String)

    val resolvedKeyPassword = System.getenv("KEY_PASSWORD")
        ?: envProps.getProperty("KEY_PASSWORD")
        ?: resolvedStorePassword

    val resolvedKeyAlias = System.getenv("KEY_ALIAS")
        ?: envProps.getProperty("KEY_ALIAS")
        ?: "kunjo"

    val hasReleaseSigning = officialReleaseKeystore.isFile &&
        officialReleaseKeystore.length() > 0L &&
        !resolvedStorePassword.isNullOrBlank() &&
        !resolvedKeyPassword.isNullOrBlank()

    signingConfigs {
        create("release") {
            if (hasReleaseSigning) {
                storeFile = officialReleaseKeystore
                storePassword = resolvedStorePassword
                keyAlias = resolvedKeyAlias
                keyPassword = resolvedKeyPassword
                enableV1Signing = true
                enableV2Signing = true
            }
        }
    }
    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    val allowDebugReleaseSigning =
        providers.gradleProperty("allowDebugReleaseSigning").orNull?.toBoolean() == true

    gradle.taskGraph.whenReady {
        val releasePackagingPrefixes = listOf(
            "assemble",
            "bundle",
            "package",
            "sign",
            "install",
            "publish"
        )
        val runningReleaseTask = allTasks.any {
            it.project == project &&
                it.name.contains("Release") &&
                !it.name.contains("UnitTest") &&
                !it.name.contains("AndroidTest") &&
                releasePackagingPrefixes.any { prefix -> it.name.startsWith(prefix) }
        }
        if (runningReleaseTask && !hasReleaseSigning) {
            if (allowDebugReleaseSigning) {
                logger.warn(
                    "Release keystore or signing passwords not configured; falling back to debug signing config (-PallowDebugReleaseSigning=true)."
                )
            } else {
                throw GradleException(
                    "Release keystore or signing passwords not configured. Provide KEYSTORE_FILE / KEYSTORE_PASSWORD / KEY_PASSWORD (or pass -PallowDebugReleaseSigning=true for local unsigned testing)."
                )
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }
}

@Suppress("UnstableApiUsage")
androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            val abi = output.filters
                .find { it.filterType == FilterConfiguration.FilterType.ABI }
                ?.identifier
                ?: "universal"
            val extension = output.outputFileName.get().substringAfterLast('.')
            output.outputFileName.set(
                output.versionName.map { version ->
                    "KunjoDrive-v$version-$abi-${variant.buildType}.$extension"
                }
            )
        }
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(project(":ui"))

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.google.android.material)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.material3.adaptive)
    implementation(libs.androidx.compose.material3.adaptive.navigation.suite)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(platform(libs.koin.bom))
    implementation(libs.koin.android)
    implementation(libs.koin.compose.viewmodel)
    implementation(libs.koin.androidx.workmanager)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.room.paging)

    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.paging.runtime)

    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.datasource)
    if (providers.gradleProperty("withFfmpegDecoder").isPresent) {
        implementation(libs.androidx.media3.decoder.ffmpeg)
    }

    implementation(libs.coil.compose)
    implementation(libs.coil.video)
    implementation(libs.telephoto.zoomable.coil)

    implementation(libs.androidx.biometric)
    implementation(libs.androidx.documentfile)
    implementation(libs.androidx.exifinterface)
    implementation(libs.zip4j)
    implementation(libs.zxing.core)
    implementation(libs.mlkit.text.recognition)
    implementation(libs.mlkit.barcode.scanning)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.tdlib)

    testImplementation(libs.junit)
    testImplementation(libs.koin.test)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.androidx.room.testing)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.work.testing)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
