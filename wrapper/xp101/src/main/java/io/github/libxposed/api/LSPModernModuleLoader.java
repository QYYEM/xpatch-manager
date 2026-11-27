package io.github.libxposed.api;

import android.content.pm.PackageInfo;
import android.util.Log;

import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import io.xpatch.hook.AppEnv;
import io.xpatch.hook.XpHelper;
import io.xpatch.hook.XpHook;
import io.xpatch.utils.DataUtils;

public class LSPModernModuleLoader {
    public static void doLoadApk(String apkPath, ClassLoader moduleClassLoader){
        try {
            PackageInfo info = AppEnv.appContext.getPackageManager().getPackageArchiveInfo(apkPath, 0);
            if (info != null && info.applicationInfo != null) {
                info.applicationInfo.sourceDir = apkPath;
                info.applicationInfo.publicSourceDir = apkPath;
            }
            String modulePackageName = info != null && info.applicationInfo != null ? info.applicationInfo.packageName : null;

            String data;
            try (ZipFile zf = new ZipFile(apkPath)) {
                ZipEntry ze = zf.getEntry("META-INF/xposed/java_init.list");
                try (InputStream is = zf.getInputStream(ze)) {
                    data = new String(DataUtils.readAllBytes(is));
                }
            }

            XpHelper.setClassLoaderTrusted(moduleClassLoader);

            if (moduleClassLoader != null && info != null && info.applicationInfo != null){
                for (String className : data.split("\n")) {
                    try {
                        className = className.replace("\r", "").trim();
                        if (className.isEmpty()) {
                            continue;
                        }

                        Class<?> entryClz = moduleClassLoader.loadClass(className);
                        if (XposedModule.class.isAssignableFrom(entryClz)){
                            Constructor<?> constructor = entryClz.getDeclaredConstructor();
                            constructor.setAccessible(true);
                            XposedModule module = (XposedModule) constructor.newInstance();

                            XposedInterface xposedInterface = new XposedInterfaceImpl(info.applicationInfo);
                            module.attachFramework(xposedInterface);
                            module.onModuleLoaded(new ModuleLoadedParamImpl());

                            PackageLoadedParamImpl packageLoadedParam = new PackageLoadedParamImpl();
                            module.onPackageLoaded(packageLoadedParam);
                            module.onPackageReady(packageLoadedParam);
                        }
                    }catch (Throwable e){
                        XpHook.logModule0(modulePackageName, "XPatch","load module " + apkPath + " failed " + Log.getStackTraceString(e));
                    }
                }
            }
        }catch (Throwable e){
            XpHook.logModule0(null, "XPatch","load module " + apkPath + " failed " + Log.getStackTraceString(e));
        }
    }
}
