# ML Kit finds its parts by class name and creates them through their empty constructor. Its own rules
# keep the classes but not the constructors, which strict R8 then removes: recognition fails silently
# in release builds only.
-keep class * implements com.google.firebase.components.ComponentRegistrar { <init>(); }
