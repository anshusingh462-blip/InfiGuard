-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keep class com.infiguard.app.data.** { *; }
-keep class com.infiguard.app.consensus.** { *; }
-keep class net.zetetic.database.sqlcipher.** { *; }
-keep class com.lambdapioneer.argon2kt.** { *; }
-keep class com.google.crypto.tink.** { *; }
-keep class * extends androidx.room.RoomDatabase { *; }
-keep class * extends androidx.work.ListenableWorker { public <init>(...); }
-keep class com.infiguard.app.sync.NostrRelaySyncWorker { *; }
-keep class com.google.android.gms.ads.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**

# Zero-leakage: strip debug/verbose/info logs in release APK/AAB
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
}
