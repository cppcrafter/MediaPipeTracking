# MediaPipe Tasks ships its own consumer rules; keep the JNI entry points anyway.
-keep class com.google.mediapipe.** { *; }
-dontwarn com.google.mediapipe.**
