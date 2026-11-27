

package de.robv.android.xposed;

public final class SELinuxHelper {
    private SELinuxHelper() {
    }

    public static boolean isSELinuxEnabled() {

        return true;
    }

    public static boolean isSELinuxEnforced() {

        return true;
    }

    public static String getContext() {
        return null;
    }

    public static BaseService getAppDataFileService() {
        return sServiceAppDataFile;
    }

    private static final BaseService sServiceAppDataFile = new DirectAccessService();

}
