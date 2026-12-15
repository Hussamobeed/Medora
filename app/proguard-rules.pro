# Gson models & serialized state
-keep class com.shelfcurl.pdf.model.** { *; }
-keep class com.shelfcurl.pdf.medical.model.** { *; }
-keep class com.shelfcurl.pdf.medical.cache.** { *; }
-keep class com.shelfcurl.pdf.imagesearch.** { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes Signature, InnerClasses, EnclosingMethod
-keepclassmembers class * {
    @com.google.gson.annotations.SerializedName <fields>;
}

# PdfBox / BouncyCastle / AWT stubs
-dontwarn org.bouncycastle.**
-dontwarn java.awt.**
-dontwarn javax.imageio.**

# OkHttp / Okio / TLS providers
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.codehaus.mojo.animal_sniffer.**

# Coil / SVG
-dontwarn coil.**
-dontwarn com.caverock.androidsvg.**
