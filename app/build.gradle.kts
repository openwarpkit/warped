plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlinxSerialization)
    alias(libs.plugins.compose.compiler)
}

apply(from = rootProject.file("xray/libxray.gradle.kts"))

apply(from = rootProject.file("gradle/aether.gradle.kts"))

val supportedAbis = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
val requestedAbi = providers.gradleProperty("warpedAbi").orNull

require(requestedAbi == null || requestedAbi in supportedAbis)

val abis = requestedAbi?.let { listOf(it) } ?: supportedAbis
val coreSource =
    rootProject.file(providers.gradleProperty("warpedCoreSource").getOrElse("../warped-core"))
val buildNative =
    providers.gradleProperty("warpedNative").orNull?.toBooleanStrict()
        ?: coreSource.resolve("aether/Cargo.toml").isFile

val prepareWarpedCore =
    tasks.register<Exec>("prepareWarpedCore") {
        val windows = System.getProperty("os.name").startsWith("Windows")
        workingDir(rootProject.projectDir)
        commandLine(
            if (windows) "python" else "python3",
            "-B",
            "native/prepare.py",
            "--source",
            coreSource,
        )
        abis.forEach { args("--abi", it) }
        if (gradle.startParameter.isOffline) args("--check-only")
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
        versionCode = libs.versions.versionCode.get().toInt()
        versionName = libs.versions.versionName.get()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            if (requestedAbi == null) abiFilters.addAll(setOf("arm64-v8a", "armeabi-v7a", "x86_64"))
            else abiFilters.add(requireNotNull(requestedAbi))
        }
    }

    sourceSets {
        getByName("main") {
            jniLibs.directories += "build/aether/jniLibs"
            jniLibs.directories += "../native/build/jniLibs"
            assets.directories += "build/aether/assets"
            assets.directories += "../xray/notices"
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
        compose = true
        buildConfig = true
    }
    compileOptions { isCoreLibraryDesugaringEnabled = true }
    lint { disable += "MissingTranslation" }
}

tasks.named("preBuild") {
    dependsOn("prepareAether", "prepareLibXray")
    if (buildNative) dependsOn(prepareWarpedCore)
}

tasks
    .matching { it.name == "preReleaseBuild" }
    .configureEach {
        dependsOn(prepareWarpedCore)
    }

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    implementation(libs.wgtunnel.hevtunnel)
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
