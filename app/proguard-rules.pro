# kotlinx.serialization: generierte Serializer behalten
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class de.ergcockpit.** {
    *** Companion;
}
-keepclasseswithmembers class de.ergcockpit.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Garmin FIT SDK greift per Reflexion auf Nachrichtenklassen zu
-keep class com.garmin.fit.** { *; }
-dontwarn com.garmin.fit.**
