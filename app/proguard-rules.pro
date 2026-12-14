# Keep annotations and reflection targets
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# ML Kit Selfie Segmentation
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn org.tensorflow.**

# Google Mobile Ads
-keep class com.google.android.gms.ads.** { *; }
-dontwarn com.google.android.gms.ads.**
