-keepattributes *Annotation*, InnerClasses, EnclosingMethod, Signature
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keep,includedescriptorclasses class app.encore.tv.**$$serializer { *; }
-keepclassmembers class app.encore.tv.** { *** Companion; kotlinx.serialization.KSerializer serializer(...); }
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# libass (ass-media) reads MatroskaExtractor's private fields by name (extractorOutput, subtitleSample).
-keepclassmembers class androidx.media3.extractor.mkv.MatroskaExtractor { <fields>; }
-keepclassmembers class androidx.media3.extractor.mkv.MatroskaExtractor$Track { *; }
-keep class io.github.peerless2012.ass.** { *; }
