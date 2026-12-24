package com.virjar.ratel.api.rposed;

import com.ratel.api.c;
import com.ratel.api.i;

import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

/**
 * Rposed 兼容层：RposedBridge（底层 = ratel2 LSPlant hook）。
 * 对齐 1.x RposedBridge 常用方法：hookMethod / hookAllMethods / unhookMethod / log。
 */
public final class RposedBridge {

    public static final ClassLoader BOOTCLASSLOADER = RposedBridge.class.getClassLoader();
    public static final String TAG = "RATEL-Xposed-Bridge";
    public static final int XPOSED_BRIDGE_VERSION = 82;
    public static boolean disableHooks = false;

    private static final ThreadLocal<ArrayDeque<RC_MethodHook.MethodHookParam>> PARAM_STACK =
            new ThreadLocal<ArrayDeque<RC_MethodHook.MethodHookParam>>() {
                @Override
                protected ArrayDeque<RC_MethodHook.MethodHookParam> initialValue() {
                    return new ArrayDeque<>();
                }
            };

    private RposedBridge() {
    }

    public static int getXposedVersion() {
        return XPOSED_BRIDGE_VERSION;
    }

    public static void log(String text) {
        android.util.Log.i(TAG, text);
    }

    public static void log(Throwable t) {
        android.util.Log.i(TAG, android.util.Log.getStackTraceString(t));
    }

    public static RC_MethodHook.Unhook hookMethod(Member hookMethod, RC_MethodHook callback) {
        if (callback == null) {
            throw new IllegalArgumentException("callback must not be null");
        }
        c handler = buildHandler(hookMethod, callback);
        c.e handle;
        if (hookMethod instanceof java.lang.reflect.Constructor) {
            handle = i.k((java.lang.reflect.Constructor<?>) hookMethod, handler);
        } else if (hookMethod instanceof Method) {
            handle = i.a((Method) hookMethod, handler);
        } else {
            throw new IllegalArgumentException(
                    "ratel2 Rposed 兼容层只支持 Method/Constructor: " + hookMethod);
        }
        if (handle == null) {
            throw new IllegalStateException("hook failed: " + hookMethod);
        }
        return callback.new Unhook(hookMethod, handle);
    }

    private static c buildHandler(final Member target, final RC_MethodHook callback) {
        return new c() {
            @Override
            public void a(c.d param) throws Throwable {
                RC_MethodHook.MethodHookParam mp = new RC_MethodHook.MethodHookParam();
                mp.method = target;
                mp.thisObject = param.b;
                mp.args = param.c;
                PARAM_STACK.get().push(mp);
                callback.beforeHookedMethod(mp);
                if (mp.returnEarly) {
                    if (mp.hasThrowable()) {
                        param.b(mp.getThrowable());
                    } else {
                        param.a(mp.getResult());
                    }
                } else if (mp.args != param.c) {
                    param.c = mp.args;
                }
            }

            @Override
            public void b(c.d param) throws Throwable {
                ArrayDeque<RC_MethodHook.MethodHookParam> stack = PARAM_STACK.get();
                RC_MethodHook.MethodHookParam mp = stack.peek();
                if (mp == null) {
                    return;
                }
                mp.setResultUnchecked(param.d);
                mp.setThrowableUnchecked(param.e);
                try {
                    callback.afterHookedMethod(mp);
                    if (mp.returnEarly) {
                        if (mp.hasThrowable()) {
                            param.b(mp.getThrowable());
                        } else {
                            param.a(mp.getResult());
                        }
                    }
                } finally {
                    stack.pop();
                }
            }
        };
    }

    public static void unhookMethod(Member hookMethod, RC_MethodHook callback) {
        if (hookMethod instanceof java.lang.reflect.Constructor) {
            i.l((java.lang.reflect.Constructor<?>) hookMethod);
        } else if (hookMethod instanceof Method) {
            i.h((Method) hookMethod);
        }
    }

    public static Set<RC_MethodHook.Unhook> hookAllMethods(Class<?> hookClass,
                                                            String methodName,
                                                            RC_MethodHook callback) {
        Set<RC_MethodHook.Unhook> result = new HashSet<>();
        for (Method m : hookClass.getDeclaredMethods()) {
            if (m.getName().equals(methodName) && !Modifier.isAbstract(m.getModifiers())) {
                try {
                    result.add(hookMethod(m, callback));
                } catch (Throwable t) {
                    log(t);
                }
            }
        }
        return result;
    }

    public static Set<RC_MethodHook.Unhook> hookAllMethodsSafe(Class<?> hookClass,
                                                                String methodName,
                                                                RC_MethodHook callback) {
        return hookAllMethods(hookClass, methodName, callback);
    }

    public static Set<RC_MethodHook.Unhook> hookAllConstructors(Class<?> hookClass,
                                                                 RC_MethodHook callback) {
        Set<RC_MethodHook.Unhook> result = new HashSet<>();
        for (java.lang.reflect.Constructor<?> ctor : hookClass.getDeclaredConstructors()) {
            try {
                result.add(hookMethod(ctor, callback));
            } catch (Throwable t) {
                log(t);
            }
        }
        return result;
    }

    /** 绕过 hook 直接调原方法（经 LSPlant backup）。 */
    public static Object invokeOriginalMethod(Member method, Object thisObject, Object[] args)
            throws Throwable {
        if (!(method instanceof Method)) {
            throw new IllegalArgumentException("ratel2 Rposed 兼容层只支持方法: " + method);
        }
        return i.j((Method) method, thisObject, args);
    }
}
