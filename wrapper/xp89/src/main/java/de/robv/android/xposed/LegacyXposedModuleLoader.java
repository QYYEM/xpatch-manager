package de.robv.android.xposed;

import android.content.pm.PackageInfo;
import android.util.Log;

import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import de.robv.android.xposed.callbacks.XC_LoadPackage;
import io.xpatch.hook.AppEnv;
import io.xpatch.hook.XpHelper;
import io.xpatch.hook.XpHook;
import io.xpatch.utils.DataUtils;

public class LegacyXposedModuleLoader {
    public static void loadForApk(String apkPath, ClassLoader moduleClassLoader){
        try {
            PackageInfo info = AppEnv.appContext.getPackageManager().getPackageArchiveInfo(apkPath, 0);
            String modulePackageName = info != null ? info.packageName : null;
            XposedBridge.setModulePackageName(modulePackageName);

            ZipFile zf = new ZipFile(apkPath);
            ZipEntry ze = zf.getEntry("assets/xposed_init");
            InputStream is = zf.getInputStream(ze);
            String data = new String(DataUtils.readAllBytes(is));
            zf.close();

            XpHelper.setClassLoaderTrusted(moduleClassLoader);
            if (moduleClassLoader != null){
                for (String className : data.split("\n")) {
                    try {
                        className = className.replace("\r", "").trim();
                        Class<?> entryClz = moduleClassLoader.loadClass(className);
                        if (IXposedHookLoadPackage.class.isAssignableFrom(entryClz) || IXposedHookZygoteInit.class.isAssignableFrom(entryClz)){
                            Object impl = entryClz.newInstance();
                            if (impl instanceof IXposedHookZygoteInit){
                                IXposedHookZygoteInit.StartupParam param = new IXposedHookZygoteInit.StartupParam();
                                param.modulePath = apkPath;
                                param.startsSystemServer = false;
                                ((IXposedHookZygoteInit) impl).initZygote(param);
                            }

                            if (impl instanceof IXposedHookLoadPackage){
                                XC_LoadPackage.LoadPackageParam param = new XC_LoadPackage.LoadPackageParam();
                                param.appInfo = AppEnv.baseApp;
                                param.classLoader = AppEnv.appClassLoader;
                                param.packageName = AppEnv.packageName;
                                param.processName = AppEnv.processName;
                                param.isFirstApplication = true;
                                ((IXposedHookLoadPackage) impl).handleLoadPackage(param);
                            }
                        }
                    }catch (Throwable e){
                        XpHook.logModule0(modulePackageName, "XPatch","load module "+apkPath+" failed " + Log.getStackTraceString(e));
                    }
                }
            }

        }catch (Exception e){
            XpHook.logModule0(null, "XPatch","load module "+apkPath+" failed " + Log.getStackTraceString(e));
        }
    }
}
