# CompileOnly deps (host provides them at runtime): silence missing-class warnings.
-dontwarn com.ahu.ahutong.core.plugin.**
-dontwarn androidx.**
-dontwarn kotlin.**
-dontwarn kotlinx.**
# Entry class is instantiated reflectively by name; keep it and its member descriptors.
-keep class com.example.helloplugin.HelloPlugin { *; }
-keepattributes Signature,*Annotation*,InnerClasses,EnclosingMethod
