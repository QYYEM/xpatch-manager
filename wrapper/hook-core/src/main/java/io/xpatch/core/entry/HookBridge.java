package io.xpatch.core.entry;

import java.lang.reflect.Executable;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;

import io.xpatch.hook.XpHook;
import io.xpatch.hook.XpHookDispatcher;

public class HookBridge {
    private static HashMap<Executable, HookCallback> hookMap = new HashMap<>();

    public static class HookApi extends XpHook {
        @Override
        public boolean hook(Member executable) {
            return NativeHookBridge.hookMethod((Executable) executable, HookCallback.class);
        }

        @Override
        public void deopt(Member executable) throws UnsupportedOperationException {
            NativeHookBridge.deopt((Executable) executable);
        }

        @Override
        public Object invoke(Member member, Object this0, Object... args) throws InvocationTargetException, IllegalArgumentException, IllegalAccessException {
            HookCallback callback = hookMap.get(member);
            if (callback == null) {
                return NativeHookBridge.nativeInvoke((Executable) member, this0, args);
            } else {
                return NativeHookBridge.nativeInvoke(callback.backup, this0, args);
            }
        }
    }

    public static class HookCallback {
        private final boolean isStatic;
        private final Class<?> returnType;
        private final Executable target;
        public Executable backup;

        public HookCallback(Executable executable) {
            hookMap.put(executable, this);
            this.target = executable;
            this.isStatic = Modifier.isStatic(executable.getModifiers());
            if (executable instanceof Method) {
                Method method = (Method) executable;
                this.returnType = method.getReturnType();
            } else {
                this.returnType = null;
            }
        }

        public Object callback(Object[] args) throws Throwable {
            Object[] replaceResult = new Object[2];
            boolean[] originalCalled = new boolean[1];
            XpHook.XpParam param = new XpHook.XpParam() {
                @Override
                public Object getResult() {
                    return replaceResult[0];
                }

                @Override
                public void setResult(Object result) {
                    markResolved();
                    replaceResult[0] = result;
                    if (!originalCalled[0]) {
                        setSkipped(true);
                    }
                    replaceResult[1] = null;
                }

                @Override
                public void setThrowable(Throwable throwable) {
                    markResolved();
                    replaceResult[1] = throwable;
                    if (!originalCalled[0] && throwable != null) {
                        setSkipped(true);
                    }
                }

                @Override
                public Throwable getThrowable() {
                    return (Throwable) replaceResult[1];
                }

                @Override
                protected Object invokeOriginalMethod() throws Throwable {
                    originalCalled[0] = true;
                    setSkipped(false);
                    try {
                        Object result = NativeHookBridge.nativeInvoke(backup, this0, args);
                        replaceResult[0] = result;
                        replaceResult[1] = null;
                        return result;
                    } catch (InvocationTargetException targetException) {
                        Throwable throwable = targetException.getTargetException();
                        replaceResult[1] = throwable;
                        throw throwable;
                    }
                }
            };

            param.member = target;
            param.target = target;

            if (isStatic) {
                param.this0 = null;
                param.args = args;
            } else {
                param.this0 = args[0];
                param.args = new Object[args.length - 1];
                for (int i = 0; i < args.length - 1; i++) {
                    param.args[i] = args[i + 1];
                }
            }

            XpHookDispatcher.dispatch(param);
            if (!originalCalled[0] && !param.isResolved() && !param.isSkipped() && param.getThrowable() == null) {
                param.proceed();
            }

            if (param.getThrowable() != null) {
                throw param.getThrowable();
            } else {
                return param.getResult();
            }
        }
    }
}
