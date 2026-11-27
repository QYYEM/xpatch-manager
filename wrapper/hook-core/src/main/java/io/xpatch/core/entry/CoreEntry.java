package io.xpatch.core.entry;

import java.io.File;

import io.xpatch.hook.XpHelper;
import io.xpatch.hook.XpHook;

public class CoreEntry {
    public static void InitHookCore() throws Exception {
        String path = XpHelper.extractSo("hook_core.so");
        System.load(path);
        NativeHookBridge.disableProfileSaver();
        new File(path).delete();
        XpHook.setXpHook(new HookBridge.HookApi());
    }
}
