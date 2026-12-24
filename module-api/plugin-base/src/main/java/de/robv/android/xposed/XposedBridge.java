package de.robv.android.xposed;

import com.ratel.api.c;
import com.ratel.api.i;

import java.lang.reflect.Constructor;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

/**
 * Xposed 兼容层：XposedBridge 最小实现（底层 = ratel2 LSPlant hook）。
 *
 * <p>支持 {@link #hookMethod}、{@link #hookAllMethods}、{@link #unhookMethod}、
 * log、getXposedVersion。构造器 hook（{@link #hookAllConstructors}）不支持——
 * ratel2 底层只 hook 方法，调用会打日志并返回空集合。</p>
 */
public final class XposedBridge {

    public static final ClassLoader BOOTCLASSLOADER = XposedBridge.class.getClassLoader();

    private static final int XPOSED_API_VERSION = 82;

    /**
     * 每次 hook 调用保存的 MethodHookParam（before 阶段压栈、after 阶段弹栈）：
     * 保证同一模块的 before/after 共享同一 param（extras/args 语义）。
     */
    private static final ThreadLocal<ArrayDeque<XC_MethodHook.MethodHookParam>> PARAM_STACK =
            new ThreadLocal<ArrayDeque<XC_MethodHook.MethodHookParam>>() {
                @Override
                protected ArrayDeque<XC_MethodHook.MethodHookParam> initialValue() {
                    return new ArrayDeque<>();
                }
            };

    private XposedBridge() {
    }

    public static int getXposedVersion() {
        return XPOSED_API_VERSION;
    }

    public static void log(String text) {
        android.util.Log.i("Xposed", text);
    }

    public static void log(Throwable t) {
        android.util.Log.i("Xposed", android.util.Log.getStackTraceString(t));
    }

    public static XC_MethodHook.Unhook hookMethod(Member hookMethod, XC_MethodHook callback) {
        if (!(hookMethod instanceof Method)) {
            throw new IllegalArgumentException("ratel2 Xposed 兼容层只支持方法 hook: " + hookMethod);
        }
        if (callback == null) {
            throw new IllegalArgumentException("callback must not be null");
        }
        final Method target = (Method) hookMethod;
        c handler = new c() {
            @Override
            public void a(c.d param) throws Throwable {
                XC_MethodHook.MethodHookParam mp = new XC_MethodHook.MethodHookParam();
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
                ArrayDeque<XC_MethodHook.MethodHookParam> stack = PARAM_STACK.get();
                XC_MethodHook.MethodHookParam mp = stack.peek();
                if (mp == null) {
                    return;
                }
                mp.result = param.d;
                mp.throwable = param.e;
                mp.returnEarly = false;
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
        c.e handle = i.a(target, handler);
        if (handle == null) {
            throw new IllegalStateException("hook failed: " + target);
        }
        return callback.new Unhook(target, handle);
    }

    public static void unhookMethod(Member hookMethod) {
        if (hookMethod instanceof Method) {
            i.h((Method) hookMethod);
        }
    }

    /** 绕过 hook 直接调原方法（Xposed API）。 */
    public static Object invokeOriginalMethod(Member method, Object thisObject, Object[] args)
            throws Throwable {
        if (!(method instanceof Method)) {
            throw new IllegalArgumentException("ratel2 Xposed 兼容层只支持方法: " + method);
        }
        return i.j((Method) method, thisObject, args);
    }

    public static Set<XC_MethodHook.Unhook> hookAllMethods(Class<?> hookedClass,
                                                           String methodName,
                                                           XC_MethodHook callback) {
        Set<XC_MethodHook.Unhook> result = new HashSet<>();
        for (Method m : hookedClass.getDeclaredMethods()) {
            if (m.getName().equals(methodName) && !Modifier.isAbstract(m.getModifiers())) {
                try {
                    result.add(hookMethod(m, callback));
                } catch (Throwable t) {
                    log("hookAllMethods failed: " + m + " -> " + t);
                }
            }
        }
        return result;
    }

    /** 不支持：ratel2 底层只 hook 方法（构造器 hook 需要另一条链路）。 */
    public static Set<XC_MethodHook.Unhook> hookAllConstructors(Class<?> hookedClass,
                                                                 XC_MethodHook callback) {
        log("hookAllConstructors 不支持（ratel2 底层只 hook 方法）: " + hookedClass);
        return new HashSet<>();
    }
}
