import com.android.build.api.dsl.ManagedVirtualDevice

plugins {
    id("com.android.test")
    alias(libs.plugins.baselineprofile)
}

android {
    namespace = "com.simplesoftware.browser.baselineprofile"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    compileSdkMinor = libs.versions.android.compileSdkMinor.get().toInt()

    defaultConfig {
        // Baseline Profiles are collected on Android 13+ (API 33) or on a rooted device
        minSdk = 28
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // the same flavors as :app, so every variant of the app has a matching producer variant
    flavorDimensions += listOf("appstore")
    productFlavors {
        create("generic") { dimension = "appstore" }
        create("google") { dimension = "appstore" }
        create("foss") { dimension = "appstore" }
    }

    targetProjectPath = ":app"

    testOptions.managedDevices.allDevices {
        // a tablet: on Auto, screens of 600dp or more get the TV interface (UiModeSelector), so the journeys
        // exercise the TV bar and panels. AOSP images can be rooted and run without Google services.
        create<ManagedVirtualDevice>("tabletApi34") {
            device = "Pixel Tablet"
            apiLevel = 34
            systemImageSource = "aosp"
        }
    }
}

baselineProfile {
    managedDevices += "tabletApi34"
    // only the managed device, so the command also works on a machine with no device attached;
    // -Pandroidx.baselineprofile.forceonlyconnecteddevices=true generates on a connected device instead
    useConnectedDevices = false
}

dependencies {
    implementation(libs.androidx.benchmark.macro.junit4)
    implementation(libs.androidx.test.uiautomator)
    implementation(libs.androidx.test.ext.junit)
    implementation(libs.junit)
}
