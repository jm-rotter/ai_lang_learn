-keep class kotlin.Metadata { *; }
-keep class kotlin.reflect.** { *; }
-keepattributes Signature,*Annotation*,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations
-dontwarn **

# kotlinx.serialization (our own @Serializable models)
-keepclassmembers class app.kaiwa.data.** { *; }
-keep class app.kaiwa.data.**$$serializer { *; }

# On-device LLM (JNI + Gson reflection) and the kuromoji tokenizer (loads its dictionary reflectively).
-keep class com.google.ai.edge.litertlm.** { *; }
-keep class com.google.gson.** { *; }
-keep class com.atilika.kuromoji.** { *; }
