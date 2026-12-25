package com.simplesoftware.browser.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.simplesoftware.browser.baselineprofile.BrowserJourneys.coldStart
import com.simplesoftware.browser.baselineprofile.BrowserJourneys.targetPackage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Generates the Startup Profile: only the cold start of MainActivity until the first frame and the browser
 * UI are shown. R8 uses it to lay out the startup code at the beginning of the DEX files
 * (baselineProfile.dexLayoutOptimization in app/build.gradle.kts).
 */
@RunWith(AndroidJUnit4::class)
class StartupProfileGenerator {

    @get:Rule
    val baselineProfileRule = BaselineProfileRule()

    @Test
    fun startup() = baselineProfileRule.collect(
        packageName = targetPackage,
        includeInStartupProfile = true,
    ) {
        coldStart()
    }
}
