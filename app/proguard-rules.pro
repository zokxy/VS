-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class ru.vsdiary.custom.data.**$$serializer { *; }
-keepclassmembers class ru.vsdiary.custom.data.** {
    *** Companion;
}
-keepclasseswithmembers class ru.vsdiary.custom.data.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keepclassmembers class ru.vsdiary.custom.sync.VsJsBridge {
    @android.webkit.JavascriptInterface <methods>;
}
