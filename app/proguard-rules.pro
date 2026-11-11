# Keep Kotlinx Serialization models
-keepclassmembers class * {
    @kotlinx.serialization.Serializable <fields>;
}
-keepattributes *Annotation*,InnerClasses,EnclosingMethod
