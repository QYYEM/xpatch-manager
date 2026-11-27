package io.xpatch.xp102;

import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.util.Log;

import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import io.xpatch.hook.AppEnv;
import io.xpatch.hook.XpHelper;
import io.xpatch.hook.XpHook;
import io.xpatch.utils.DataUtils;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedInterfaceWrapper;
import io.github.libxposed.api.XposedModule;

public class ModuleLoaderV2 {
    private static final String TAG = "ModuleLoaderV2";

    public static void doLoadApk(String apkPath, ClassLoader moduleClassLoader) {
        try {
            PackageManager pm = AppEnv.appContext.getPackageManager();
            PackageInfo info = pm.getPackageArchiveInfo(apkPath, 0);
            String modulePackageName = null;
            if (info != null && info.applicationInfo != null) {
                info.applicationInfo.sourceDir = apkPath;
                info.applicationInfo.publicSourceDir = apkPath;
                modulePackageName = info.applicationInfo.packageName;
            }

            String initListData;
            try (ZipFile zf = new ZipFile(apkPath)) {
                ZipEntry ze = zf.getEntry("META-INF/xposed/java_init.list");
                if (ze == null) {
                    XpHook.logModule0(null, TAG, "no java_init.list found in " + apkPath);
                    return;
                }
                try (InputStream is = zf.getInputStream(ze)) {
                    initListData = new String(DataUtils.readAllBytes(is));
                }
            }

            if (moduleClassLoader == null || info == null || info.applicationInfo == null) {
                XpHook.logModule0(null, TAG, "invalid module info or classloader for " + apkPath);
                return;
            }

            XpHelper.setClassLoaderTrusted(moduleClassLoader);

            ModuleHookManager hookManager = new ModuleHookManager();
            XposedInterfaceImpl xposedInterface = new XposedInterfaceImpl(info.applicationInfo, hookManager);
            Set<XposedModule> detachedEntries = ConcurrentHashMap.newKeySet();

            for (String className : initListData.split("\n")) {
                className = className.replace("\r", "").trim();
                if (className.isEmpty()) continue;

                try {
                    Class<?> entryClz = moduleClassLoader.loadClass(className);
                    if (XposedModule.class.isAssignableFrom(entryClz)) {
                        Constructor<?> constructor = entryClz.getDeclaredConstructor();
                        constructor.setAccessible(true);
                        XposedModule module = (XposedModule) constructor.newInstance();
                        final String entryClassName = className;
                        final String entryModulePackageName = modulePackageName;

                        Runnable detachImpl = () -> {
                            detachedEntries.add(module);
                            XpHook.logModule0(entryModulePackageName, TAG, "Module detached: " + entryClassName);
                        };

                        try {
                            java.lang.reflect.Method attachMethod = XposedInterfaceWrapper.class
                                    .getDeclaredMethod("attachFramework", XposedInterface.class, Runnable.class);
                            attachMethod.setAccessible(true);
                            attachMethod.invoke(module, xposedInterface, detachImpl);
                        } catch (NoSuchMethodException e) {
                            try {
                                java.lang.reflect.Method oldAttach = XposedInterfaceWrapper.class
                                        .getDeclaredMethod("attachFramework", XposedInterface.class);
                                oldAttach.setAccessible(true);
                                oldAttach.invoke(module, xposedInterface);
                            } catch (NoSuchMethodException ignored) {
                                XpHook.logModule0(modulePackageName, TAG,
                                        "attachFramework method not found");
                            }
                        }

                        if (!detachedEntries.contains(module)) {
                            module.onModuleLoaded(new ModuleLoadedParamImpl());
                        }
                        if (!detachedEntries.contains(module)) {
                            PackageLoadedParamImpl packageParam = new PackageLoadedParamImpl();
                            module.onPackageLoaded(packageParam);
                            module.onPackageReady(packageParam);
                        }

                        XpHook.logModule0(modulePackageName, TAG,
                                "Module loaded successfully: " + className);
                    }
                } catch (Throwable e) {
                    XpHook.logModule0(modulePackageName, "XPatch",
                            "load module " + apkPath + " failed: " + Log.getStackTraceString(e));
                }
            }
        } catch (Throwable e) {
            XpHook.logModule0(null, "XPatch",
                    "load module " + apkPath + " failed: " + Log.getStackTraceString(e));
        }
    }
}
