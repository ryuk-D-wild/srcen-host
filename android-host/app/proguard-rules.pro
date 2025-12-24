# Add project specific ProGuard rules here.
# Keep OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-keep class okhttp3.** { *; }
-keep class okio.** { *; }

# Keep WebSocket listener
-keep class * extends okhttp3.WebSocketListener { *; }

# Keep Activity
-keep class com.screenshare.host.MainActivity { *; }
