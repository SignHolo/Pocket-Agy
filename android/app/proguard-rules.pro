# Keep Kotlinx Serialization generated serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.pocketagy.app.core.model.**$$serializer { *; }
-keepclassmembers class com.pocketagy.app.core.model.** {
    *** Companion;
}
-keepclasseswithmembers class com.pocketagy.app.core.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
