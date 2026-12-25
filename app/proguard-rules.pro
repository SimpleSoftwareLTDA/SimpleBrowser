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