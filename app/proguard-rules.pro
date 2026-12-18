# Keep readable class/method names and line numbers for in-app crash logs and open-source auditability
-dontobfuscate
-keepattributes SourceFile,LineNumberTable

# kotlinx.serialization rules
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class org.cuesync.app.**$$serializer { *; }
-keepclassmembers class org.cuesync.app.** {
    *** Companion;
}
-keepclasseswithmembers class org.cuesync.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}
