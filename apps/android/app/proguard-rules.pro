# Keep platform defaults and explicit WebView/library reflection boundaries for R8 release shrinking.
-keepattributes Signature,InnerClasses,EnclosingMethod

-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

-keepclassmembers class com.quantaedge.smartprint.MainActivity$ThemePreferenceJavascriptInterface {
    *;
}

# PdfBox-Android references optional desktop Java/BouncyCastle/JP2000 classes that are unused on Android.
-dontwarn com.gemalto.jp2.**
-dontwarn java.awt.**
-dontwarn javax.imageio.**
-dontwarn org.apache.commons.logging.**
-dontwarn org.bouncycastle.**
