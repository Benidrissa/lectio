# Lectio is open source: shrinking removes unused code, but names stay readable so that crash reports can be read.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# Native libraries look their Java and Kotlin classes up by name. Each library module also ships its own consumer rules.
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keep class com.google.ai.edge.litertlm.** { *; }
-dontwarn com.google.ai.edge.litertlm.**
-keep class com.googlecode.tesseract.android.** { *; }
-keep class com.googlecode.leptonica.android.** { *; }

# PdfBox-Android loads fonts, encodings and security handlers by name and from resources.
-keep class com.tom_roush.** { *; }
-dontwarn com.tom_roush.**
-dontwarn org.bouncycastle.**
-dontwarn com.gemalto.jp2.**
-dontwarn javax.xml.bind.**
-dontwarn java.awt.**

# Apache Commons Compress refers to optional codecs that are not on Android.
-dontwarn org.apache.commons.compress.**
-dontwarn org.tukaani.xz.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.brotli.dec.**
-dontwarn org.objectweb.asm.**

# jsoup and OkHttp refer to optional platform classes.
-dontwarn org.jspecify.annotations.**
-dontwarn com.google.re2j.**
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**

# The daily review job is created by WorkManager from its class name.
-keep class io.github.benidrissa.lectio.app.reminders.ReviewReminderWorker { <init>(android.content.Context, androidx.work.WorkerParameters); }
