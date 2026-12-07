# --- LiteRT-LM -----------------------------------------------------------------------------------------------------------
# Its native library finds Kotlin/Java classes, methods and fields by name (JNI), and the AAR ships no rules of its own.
-keep class com.google.ai.edge.litertlm.** { *; }
-dontwarn com.google.ai.edge.litertlm.**

# --- Anthropic Java SDK and the JSON library under it ---------------------------------------------------------------------
# The SDK (3.17) bundles rules of its own in META-INF/proguard; they are repeated here on purpose, for the parts that break
# silently: Jackson reads the SDK's classes by reflection, from annotations, generic signatures and Kotlin metadata.
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,AnnotationDefault,Signature,InnerClasses,EnclosingMethod
-keep class kotlin.Metadata { *; }
-keep,allowshrinking,allowobfuscation class com.fasterxml.jackson.core.type.TypeReference
-keep,allowshrinking,allowobfuscation class * extends com.fasterxml.jackson.core.type.TypeReference
-keep,allowobfuscation @interface com.anthropic.core.ExcludeMissing
-keep,allowobfuscation class com.anthropic.core.JsonField$IsMissing { <init>(); }
-keepclassmembers class com.fasterxml.jackson.databind.ser.std.NullSerializer { <init>(); }
-keepclassmembers,allowobfuscation class com.anthropic.** {
    @com.fasterxml.jackson.annotation.* *;
}
-keepclassmembers enum com.anthropic.** {
    @com.fasterxml.jackson.annotation.* <fields>;
    public static **[] values();
}
-if class com.anthropic.** { @com.fasterxml.jackson.annotation.* <init>(...); }
-keep,allowobfuscation class com.anthropic.<1> { <init>(...); }
-if @com.fasterxml.jackson.databind.annotation.JsonDeserialize class com.anthropic.**
-keep,allowobfuscation class com.anthropic.<1>
-if @com.fasterxml.jackson.databind.annotation.JsonSerialize class com.anthropic.**
-keep,allowobfuscation class com.anthropic.<1>
-if class com.anthropic.** extends com.fasterxml.jackson.databind.JsonDeserializer
-keep,allowobfuscation class com.anthropic.<1> { <init>(); }
-if class com.anthropic.** extends com.fasterxml.jackson.databind.JsonSerializer
-keep,allowobfuscation class com.anthropic.<1> { <init>(); }

# Kotlin reflection (used by Jackson's Kotlin module) loads these through ServiceLoader.
-keep interface kotlin.reflect.jvm.internal.impl.builtins.BuiltInsLoader
-keep class * implements kotlin.reflect.jvm.internal.impl.builtins.BuiltInsLoader { public protected *; }
-keep interface kotlin.reflect.jvm.internal.impl.resolve.ExternalOverridabilityCondition
-keep class * implements kotlin.reflect.jvm.internal.impl.resolve.ExternalOverridabilityCondition { public protected *; }
-keep interface kotlin.reflect.jvm.internal.impl.km.internal.extensions.MetadataExtensions
-keep class * implements kotlin.reflect.jvm.internal.impl.km.internal.extensions.MetadataExtensions { public protected *; }

# Optional pieces the SDK mentions but this app never loads (JSON-schema generation for structured outputs, tracing, webhooks,
# JVM-only management and annotation classes).
-dontwarn com.github.victools.**
-dontwarn io.opentelemetry.**
-dontwarn com.standardwebhooks.**
-dontwarn io.swagger.v3.oas.annotations.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
-dontwarn org.slf4j.**
-dontwarn java.lang.management.**
-dontwarn javax.management.**
-dontwarn org.jspecify.annotations.**
-dontwarn org.checkerframework.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn okhttp3.internal.platform.**
