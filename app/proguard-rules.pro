# VYRO ProGuard / R8 rules.
#
# STAGE A (engine rebuild, 2026-12-05): this file is referenced by
# app/build.gradle.kts (release.proguardFiles) but did not exist, so
# enabling minify/shrink would have failed the release build.
# Minify is currently OFF (isMinifyEnabled = false); these rules exist so
# turning it on later does not break the engine: the Chaquopy Python
# bridge is reached by name from Python, Room entities are reached by
# reflection, and ExoPlayer/ffmpeg-kit keep their own rules in their AARs.

# Chaquopy: keep the bridge module entry points and the Python runtime.
-keep class com.chaquo.python.** { *; }
-keep class com.supaspeed.pro.data.ytdlp.** { *; }

# Room: entities/DAOs are accessed by reflection and codegen.
-keep class com.supaspeed.pro.data.download.** { *; }
-keep class * extends androidx.room.RoomDatabase { *; }

# Kotlin serialization / coroutines helpers used by the engine.
-keepattributes Signature, InnerClasses, EnclosingMethod
-dontwarn com.chaquo.python.**
-dontwarn org.conscrypt.**
