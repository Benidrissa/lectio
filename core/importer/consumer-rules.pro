# Tesseract4Android ships no rules of its own: its native code finds these classes and their fields by name, so they must keep them.
-keep class com.googlecode.tesseract.android.** { *; }
-keep class com.googlecode.leptonica.android.** { *; }
# jsoup mentions optional annotation and regex libraries that are not on the phone.
-dontwarn org.jspecify.annotations.**
-dontwarn com.google.re2j.**
