# Entry class is instantiated reflectively by name; keep it and its member descriptors.
-keep class com.example.helloplugin.HelloPlugin { *; }
-keepattributes Signature,*Annotation*,InnerClasses,EnclosingMethod
# No blanket -dontwarn: everything the plugin references is either packaged or on the compileOnly
# (host-provided) classpath, so a missing-class error here is real — a library the host does not ship.
