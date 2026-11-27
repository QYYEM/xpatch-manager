package io.xpatch.core.entry;

import java.lang.reflect.Executable;
import java.lang.reflect.InvocationTargetException;

public class NativeHookBridge {
    public static native boolean hookMethod(Executable method, Class<?> directCallback);

    public static native Object nativeInvoke(Executable method, Object thisObject, Object... args) throws IllegalAccessException, IllegalArgumentException, InvocationTargetException;

    public static native boolean deopt(Executable method);

    public static native void disableProfileSaver();
}
