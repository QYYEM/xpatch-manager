package io.github.libxposed.api;

import android.app.AppComponentFactory;
import android.content.pm.ApplicationInfo;
import android.os.Build;

@SuppressWarnings("unused")
public interface XposedModuleInterface {

    interface ModuleLoadedParam {

        boolean isSystemServer();

        String getProcessName();
    }

    interface PackageLoadedParam {

        String getPackageName();

        ApplicationInfo getApplicationInfo();

        boolean isFirstPackage();

        ClassLoader getDefaultClassLoader();
    }

    interface PackageReadyParam extends PackageLoadedParam {

        ClassLoader getClassLoader();

        AppComponentFactory getAppComponentFactory();
    }

    interface SystemServerStartingParam {

        ClassLoader getClassLoader();
    }

    default void onModuleLoaded(ModuleLoadedParam param) {
    }

    default void onPackageLoaded(PackageLoadedParam param) {
    }

    default void onPackageReady(PackageReadyParam param) {
    }

    default void onSystemServerStarting(SystemServerStartingParam param) {
    }
}
