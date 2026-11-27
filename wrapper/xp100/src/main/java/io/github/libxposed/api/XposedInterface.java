package io.github.libxposed.api;

import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.os.ParcelFileDescriptor;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;

import io.github.libxposed.api.utils.DexParser;

public interface XposedInterface {

    int API = 100;

    int FRAMEWORK_PRIVILEGE_ROOT = 0;

    int FRAMEWORK_PRIVILEGE_CONTAINER = 1;

    int FRAMEWORK_PRIVILEGE_APP = 2;

    int FRAMEWORK_PRIVILEGE_EMBEDDED = 3;

    int PRIORITY_DEFAULT = 50;

    int PRIORITY_LOWEST = -10000;

    int PRIORITY_HIGHEST = 10000;

    interface BeforeHookCallback {

        Member getMember();

        Object getThisObject();

        Object[] getArgs();

        void returnAndSkip(Object result);

        void throwAndSkip(Throwable throwable);
    }

    interface AfterHookCallback {

        Member getMember();

        Object getThisObject();

        Object[] getArgs();

        Object getResult();

        Throwable getThrowable();

        boolean isSkipped();

        void setResult(Object result);

        void setThrowable(Throwable throwable);
    }

    interface Hooker {
    }

    interface MethodUnhooker<T> {

        T getOrigin();

        void unhook();
    }

    String getFrameworkName();

    String getFrameworkVersion();

    long getFrameworkVersionCode();

    int getFrameworkPrivilege();

    MethodUnhooker<Method> hook(Method origin, Class<? extends Hooker> hooker);

    MethodUnhooker<Method> hook(Method origin, int priority, Class<? extends Hooker> hooker);

    <T> MethodUnhooker<Constructor<T>> hook(Constructor<T> origin, Class<? extends Hooker> hooker);

    <T> MethodUnhooker<Constructor<T>> hook(Constructor<T> origin, int priority, Class<? extends Hooker> hooker);

    boolean deoptimize(Method method);

    <T> boolean deoptimize(Constructor<T> constructor);

    Object invokeOrigin(Method method, Object thisObject, Object... args) throws InvocationTargetException, IllegalArgumentException, IllegalAccessException;

    <T> void invokeOrigin(Constructor<T> constructor, T thisObject, Object... args) throws InvocationTargetException, IllegalArgumentException, IllegalAccessException;

    Object invokeSpecial(Method method, Object thisObject, Object... args) throws InvocationTargetException, IllegalArgumentException, IllegalAccessException;

    <T> void invokeSpecial(Constructor<T> constructor, T thisObject, Object... args) throws InvocationTargetException, IllegalArgumentException, IllegalAccessException;

    <T> T newInstanceOrigin(Constructor<T> constructor, Object... args) throws InvocationTargetException, IllegalArgumentException, IllegalAccessException, InstantiationException;

    <T, U> U newInstanceSpecial(Constructor<T> constructor, Class<U> subClass, Object... args) throws InvocationTargetException, IllegalArgumentException, IllegalAccessException, InstantiationException;

    void log(String message);

    void log(String message, Throwable throwable);

    DexParser parseDex(ByteBuffer dexData, boolean includeAnnotations) throws IOException;

    ApplicationInfo getApplicationInfo();

    SharedPreferences getRemotePreferences(String group);

    String[] listRemoteFiles();

    ParcelFileDescriptor openRemoteFile(String name) throws FileNotFoundException;
}
