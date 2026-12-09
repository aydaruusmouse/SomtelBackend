-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

-keep class com.sarif.auto.BuildConfig { *; }
-keep class com.sarif.auto.UssdAccessibilityService { *; }
-keepclassmembers class * extends android.telephony.TelephonyManager$UssdResponseCallback { *; }

# RS256 license JWT
-keep class com.sarif.auto.LicenseJwtVerifier { *; }
-keep class com.sarif.auto.LicenseJwtVerifier$** { *; }

# Release: strip verbose/debug/info logging — those lines print USSD screens and SMS bodies
# (balances, account numbers). Warnings/errors stay and are masked at the call site.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
