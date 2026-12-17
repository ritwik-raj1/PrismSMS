# AAPT2 generates rules for Android components from the current manifest.
# Keep enum names tied to saved state, backups, preferences and cache order.
-keep enum app.prism.sms.** { *; }
# Keep newer APIs behind their existing Android version checks.
-keep class app.prism.sms.Main$BackApi { *; }
-keep class app.prism.sms.Main$InsetsCompat { *; }
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
