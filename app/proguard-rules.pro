# Add project specific ProGuard rules here.
# By default, the flags in this file are appended to flags specified
# in /Users/fedex/libs/android_sdk/tools/proguard/proguard-android.txt
# You can edit the include path and order by changing the proguardFiles
# directive in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# WebViewWebEngine is loaded via Class.forName(BuildConfig.WEB_ENGINE_CLASS) to trigger its companion init
-keep class com.simplesoftware.browser.webengine.webview.WebViewWebEngine

# Keep @JavascriptInterface methods exposed to WebView pages
-keepattributes JavascriptInterface
-keepclassmembers class com.simplesoftware.browser.webengine.webview.AndroidJSInterface {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class com.simplesoftware.browser.webengine.webview.WebViewElementHiding$Bridge {
    @android.webkit.JavascriptInterface <methods>;
}