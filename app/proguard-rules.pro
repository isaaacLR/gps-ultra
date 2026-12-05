# osmdroid
-keep class org.osmdroid.** { *; }
-dontwarn org.osmdroid.**

# App models are serialized manually with org.json, nothing reflective is needed,
# but keep enum names stable because they are stored in preferences.
-keepclassmembers enum com.gpsultra.app.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

-dontwarn org.slf4j.**
-dontwarn javax.annotation.**
