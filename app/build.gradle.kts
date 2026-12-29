plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlinxSerialization)
    alias(libs.plugins.compose.compiler)
}

apply(from = rootProject.file("xray/libxray.gradle.kts"))

apply(from = rootProject.file("gradle/aether.gradle.kts"))

val supportedAbis = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
val requestedAbi = providers.gradleProperty("warpedAbi").orNull
val splitApks = providers.gradleProperty("warpedSplitApks").orNull?.toBooleanStrict() == true
val releaseName = providers.gradleProperty("warpedVersionName").orNull
val releaseCode = providers.gradleProperty("warpedVersionCode").orNull?.toInt()

require(requestedAbi == null || requestedAbi in supportedAbis)

require(!splitApks || requestedAbi == null)

require((releaseName == null) == (releaseCode == null))

val abis = requestedAbi?.let { listOf(it) } ?: supportedAbis
val coreSource =
    rootProject.file(providers.gradleProperty("warpedCoreSource").getOrElse("../warped-core"))
val buildNative =
    providers.gradleProperty("warpedNative").orNull?.toBooleanStrict()
        ?: coreSource.resolve("aether/Cargo.toml").isFile
val python = if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3"
val offline = gradle.startParameter.isOffline

val prepareWarpedCore =
    tasks.register<Exec>("prepareWarpedCore") {
        workingDir(rootProject.projectDir)
        commandLine(
            python,
            "-B",
            "native/prepare.py",
            "--source",
            coreSource,
        )
        abis.forEach { args("--abi", it) }
        if (offline) args("--check-only")
    }

val prepareWarpedHelpers =
    tasks.register<Exec>("prepareWarpedHelpers") {
        val targets = abis.filterNot { it == "armeabi-v7a" }
        onlyIf { targets.isNotEmpty() }
        workingDir(rootProject.projectDir)
        commandLine(python, "-B", "native/helpers.py")
        targets.forEach { args("--abi", it) }
        if (offline) args("--check-only")
    }

android {
    namespace = "org.openwarpkit.warped"
    compileSdk {
        version =
            release(libs.versions.compileSdk.get().toInt()) {
                minorApiLevel = libs.versions.compileSdkMinor.get().toInt()
            }
    }

    defaultConfig {
        applicationId = "org.openwarpkit.warped"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = releaseCode ?: libs.versions.versionCode.get().toInt()
        versionName = releaseName ?: libs.versions.versionName.get()
        testInstrumentationRunner =
            if (providers.gradleProperty("warpedWifiLab").orNull == "true")
                "org.openwarpkit.warped.WifiLabRunner"
            else "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters.addAll(abis) }
    }

    if (splitApks) {
        splits.abi {
            isEnable = true
            reset()
            include(*supportedAbis.toTypedArray())
            isUniversalApk = true
        }
    }

    sourceSets {
        getByName("main") {
            jniLibs.directories += "build/aether/jniLibs"
            assets.directories += "build/aether/assets"
            assets.directories += "../xray/notices"
        }
        getByName("debug") {
            if (buildNative) {
                jniLibs.directories += "../native/build/jniLibs"
                jniLibs.directories += "../native/build/helpers"
            } else {
                jniLibs.directories += "build/aether/stockHelpers"
            }
        }
        getByName("release") {
            jniLibs.directories += "../native/build/jniLibs"
            jniLibs.directories += "../native/build/helpers"
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols +=
                listOf(
                    "**/libwarped_core.so",
                    "**/libaether_cli.so",
                    "**/libpsiphon.so",
                    "**/liblyrebird.so",
                )
        }
    }
    buildFeatures {
        aidl = true
        compose = true
        buildConfig = true
    }
    compileOptions { isCoreLibraryDesugaringEnabled = true }
    lint { disable += "MissingTranslation" }
}

tasks.named("preBuild") {
    dependsOn("prepareAether", "prepareLibXray")
    if (buildNative) dependsOn(prepareWarpedCore, prepareWarpedHelpers)
}

tasks
    .matching { it.name == "preReleaseBuild" }
    .configureEach {
        dependsOn(prepareWarpedCore, prepareWarpedHelpers)
    }

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    implementation(libs.wgtunnel.hevtunnel)
    implementation(libs.androidsvg)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.work.runtime)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.bundles.androidx.compose.ui)
    implementation(libs.bundles.androidx.compose.material)
    implementation(libs.androidx.activity.compose)
    implementation(libs.bundles.material.icons)
    implementation(libs.bundles.kotlinx.serialization)
    implementation(libs.quickie.foss)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test)
    debugImplementation(libs.androidx.compose.manifest)
}
