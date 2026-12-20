# PocketGit: no minification in v1. Keep Room entities and serialization DTOs intact.
-keep class com.pocketgit.** { *; }
-keepclassmembers class * {
    @androidx.room.* <fields>;
    @androidx.room.* <methods>;
}
