# Release builds never log: every android.util.Log call is removed.
-assumenosideeffects class android.util.Log {
    public static *** v(...);
    public static *** d(...);
    public static *** i(...);
    public static *** w(...);
    public static *** e(...);
    public static *** println(...);
}
# Bouncy Castle: only Argon2 and Blake2b are used; the rest of the provider is dropped.
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**

# ZXing: only the QR reader is used.
-dontwarn com.google.zxing.**
