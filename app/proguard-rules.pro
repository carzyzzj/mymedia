# JS bridge：@JavascriptInterface 标注的方法必须保留名字，否则 WebView 调用不到
-keepclassmembers class com.cctv.tv.player.** {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclasseswithmembers class com.cctv.tv.player.** {
    @android.webkit.JavascriptInterface <methods>;
}

# WebView 通过反射/系统调用拿到的类
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod

# GeckoView：内部 JNI 与反射调用面很大，保留全部（体积换稳定）
-keep class org.mozilla.geckoview.** { *; }
-keep interface org.mozilla.geckoview.** { *; }
-dontwarn org.mozilla.geckoview.**

# GeckoView 依赖内的 snakeyaml 引用了 Android 上不存在的 java.beans（运行时走不到）
-dontwarn java.beans.**
-dontwarn org.yaml.snakeyaml.**

# 序列化/枚举用到的基础类
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
