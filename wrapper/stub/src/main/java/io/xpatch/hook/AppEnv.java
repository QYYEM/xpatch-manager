package io.xpatch.hook;

import android.content.Context;
import android.content.pm.ApplicationInfo;

public class AppEnv {
    public static String packageName;
    public static String processName;
    public static ApplicationInfo baseApp;
    public static String selfApk;
    public static String source_apk_path;
    public static String o_apk_path;
    public static ClassLoader appClassLoader;
    public static Context appContext;
    public static int core_ver = 1;
    public static boolean dynamicMode;
    public static boolean fp;
    public static long read_version_code = -1;
    public static String buildNonce;

    public static boolean isInMainProc() {
        return true;
    }
}
