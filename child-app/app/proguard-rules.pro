# AMAAN child app: the app has no reflection-based serialization, so R8 needs very little.
# Keep the classes Android instantiates from the manifest by name.
-keep class com.amaan.app.GuardService { *; }
-keep class com.amaan.app.BootReceiver { *; }
-keep class com.amaan.app.GeofenceReceiver { *; }
-keep class com.amaan.app.MainActivity { *; }

# Kotlin coroutines internals referenced by reflection-free but service-loaded classes.
-dontwarn kotlinx.coroutines.**
-keepclassmembers class kotlinx.coroutines.** { volatile <fields>; }
