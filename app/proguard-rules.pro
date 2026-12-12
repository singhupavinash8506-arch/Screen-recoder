# Master Screen Recorder - R8 rules.
# The app has no reflection, no serialization libraries and no JNI, so the default
# optimize rules are enough. These rules only strip logging from release builds.

-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static int wtf(...);
    public static int println(...);
}

# Kotlin parameter null-checks carry parameter names as strings; drop them in release.
# (Checks on our own `!!` and platform return values are kept.)
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNullParameter(...);
    public static void checkParameterIsNotNull(...);
}

-repackageclasses ''
-allowaccessmodification
