# Preserve @JavascriptInterface methods used by the fallback auth bridge
-keepattributes JavascriptInterface
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.aurora.cinema.AuthPersistenceBridge$** { *; }
