-keep class * extends androidx.room3.RoomDatabase { <init>(); }
-keepclassmembers @kotlinx.serialization.Serializable class app.milewage.** {
    static ** Companion;
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class app.milewage.**$$serializer { *; }
