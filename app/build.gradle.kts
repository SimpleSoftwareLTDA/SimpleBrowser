plugins {
    id("simplesoftware.android.application")
    alias(libs.plugins.ksp)
    alias(libs.plugins.baselineprofile)
}

android {
    namespace = "com.simplesoftware.browser"

    defaultConfig {
        applicationId = "com.simplesoftware.browser"
        versionCode = 16
        versionName = "1.2.7-rc1"
        buildConfigField("String", "WEB_ENGINE_CLASS",
            "\"com.simplesoftware.browser.webengine.webview.WebViewWebEngine\"")
        //usage statistics the user can turn off (UsageStats); the token only lets the app send events
        buildConfigField("Boolean", "USAGE_STATS", "true")
        buildConfigField("String", "POSTHOG_TOKEN", "\"phc_BXfTPhiiGYmsnRGbPRJhdzang9xUmGRbguytg3pzZoY5\"")
    }


    val releaseKeystorePath = providers.environmentVariable("KEYSTORE_PATH").orNull

    signingConfigs {
        create("release") {
            if (releaseKeystorePath != null) {
                storeFile = file(releaseKeystorePath)
                storePassword = providers.environmentVariable("KEYSTORE_PASSWORD").orNull
                keyAlias = providers.environmentVariable("KEY_ALIAS").orNull
                keyPassword = providers.environmentVariable("KEY_PASSWORD").orNull
            }
        }
    }

    buildTypes {
        getByName("debug") {
            // -PdebugNotDebuggable: a debug build ART runs at full speed, for the benchmarks of AdblockBenchActivity
            isDebuggable = !project.hasProperty("debugNotDebuggable")
            applicationIdSuffix = ".dev"
        }
        getByName("release") {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (releaseKeystorePath != null)
                signingConfigs.getByName("release") else null
        }
    }

    splits {
        abi {
            isEnable = project.hasProperty("enableAbiSplits")
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86_64")
            isUniversalApk = false
        }
    }

    flavorDimensions += listOf("appstore")
    productFlavors {
        create("generic") {
            dimension = "appstore"
            isDefault = true
            buildConfigField("Boolean", "BUILT_IN_AUTO_UPDATE", "true")
            buildConfigField("Boolean", "CAN_INSTALL_APKS", "true")
        }
        create("google") {
            dimension = "appstore"
            //now auto-update violates Google Play policies
            buildConfigField("Boolean", "BUILT_IN_AUTO_UPDATE", "false")
            //keep the Play Store build free of REQUEST_INSTALL_PACKAGES for a simpler review
            buildConfigField("Boolean", "CAN_INSTALL_APKS", "false")
        }
        create("foss") {
            dimension = "appstore"
            applicationIdSuffix = ".foss"
            buildConfigField("Boolean", "USAGE_STATS", "false")
            buildConfigField("String", "POSTHOG_TOKEN", "\"\"")
            buildConfigField("Boolean", "BUILT_IN_AUTO_UPDATE", "false")
            buildConfigField("Boolean", "CAN_INSTALL_APKS", "true")
        }
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

}

//https://github.com/robolectric/robolectric/issues/7642
tasks.withType<Test>().configureEach {
    jvmArgs(
        "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED",
        "--add-opens=java.base/java.io=ALL-UNNAMED"
    )
}

ksp {
    // exported schemas are used by migration tests
    arg("room.schemaLocation", "$projectDir/schemas")
}

// Baseline and Startup Profiles (see docs/architecture/baseline-profiles.md). The profiles are generated on
// demand, never during a release build, and one profile in src/main serves the generic, google and foss flavors.
baselineProfile {
    dexLayoutOptimization = true
    automaticGenerationDuringBuild = false
    mergeIntoMain = true
    saveInSrc = true
}

dependencies {
    // installs the bundled Baseline Profile on sideloaded installs (GitHub releases) and after updates
    implementation(libs.androidx.profileinstaller)
    baselineProfile(project(":baselineprofile"))

    implementation(project(":app:common"))
    implementation(project(":adblock"))

    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.webkit)
    implementation(libs.androidx.recyclerview)
    implementation(libs.kotlin.stdlib)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.lifecycle.runtime.ktx)

    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.room.ktx)

    implementation(libs.qrcodegen)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.exoplayer.dash)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media3.session)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.kotlinx.coroutines.test)
}