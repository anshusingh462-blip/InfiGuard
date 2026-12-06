-keep class net.zetetic.database.sqlcipher.** { *; }
-keep class com.lambdapioneer.argon2kt.** { *; }

# Zero-leakage: strip all debug/info/verbose logs in release APK/AAB
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
}
