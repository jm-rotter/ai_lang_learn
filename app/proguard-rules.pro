# Anthropic SDK + Jackson rely on reflection for (de)serialization: keep them intact.
-keep class com.anthropic.** { *; }
-keep class com.fasterxml.jackson.** { *; }
-keep class kotlin.Metadata { *; }
-keep class kotlin.reflect.** { *; }
-keepattributes Signature,*Annotation*,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations
-dontwarn **

# kotlinx.serialization (our own @Serializable models)
-keepclassmembers class app.kaiwa.data.** { *; }
-keep class app.kaiwa.data.**$$serializer { *; }
