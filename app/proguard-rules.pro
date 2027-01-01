# Keep Compose & Biometric & AdMob safe while obfuscating your app code
-keep class com.google.android.gms.ads.** { *; }
-keep class androidx.biometric.** { *; }
-keepattributes *Annotation*
