package io.github.libxposed.api;

import android.content.pm.ApplicationInfo;

@SuppressWarnings("unused")
public interface XposedModuleInterface {

    interface ModuleLoadedParam {

        boolean isSystemServer();

        String getProcessName();
    }

    interface SystemServerLoadedParam {

        ClassLoader getClassLoader();
    }

    interface PackageLoadedParam {

        String getPackageName();

        ApplicationInfo getApplicationInfo();

        ClassLoader getDefaultClassLoader();

        ClassLoader getClassLoader();

        boolean isFirstPackage();
    }

    default void onPackageLoaded(PackageLoadedParam param) {
    }

    default void onSystemServerLoaded(SystemServerLoadedParam param) {
    }
}
