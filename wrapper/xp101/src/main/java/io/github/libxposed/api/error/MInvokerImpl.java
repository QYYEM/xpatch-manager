package io.github.libxposed.api.error;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Objects;

import io.xpatch.core.InvokeHelper;
import io.xpatch.hook.XpHook;
import io.github.libxposed.api.XposedInterface;

public class MInvokerImpl implements XposedInterface.Invoker<MInvokerImpl, Method> {
    private Type type = Type.ORIGIN;
    private final Method executable;

    public MInvokerImpl(Method executable) {
        this.executable = Objects.requireNonNull(executable, "executable");
    }

    @Override
    public MInvokerImpl setType(Type type) {
        this.type = type;
        return this;
    }

    @Override
    public Object invoke(Object thisObject, Object... args) throws InvocationTargetException, IllegalArgumentException, IllegalAccessException {
        return XpHook.invoke0(executable, thisObject, args);
    }

    @Override
    public Object invokeSpecial(Object thisObject, Object... args) throws InvocationTargetException, IllegalArgumentException, IllegalAccessException {
        return new InvokeHelper(executable).invokeSpecial(thisObject, args);
    }
}
