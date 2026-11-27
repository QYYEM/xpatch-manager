package io.xpatch.core.wrapper;

public interface WrapperBridge {
    void postInit();

    void loadModule(String apkPath);
}
