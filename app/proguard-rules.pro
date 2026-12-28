# Go calls these by name
-keep class go.** { *; }
-keep class app.unfeed.go.** { *; }
-keepclasseswithmembernames class * { native <methods>; }
