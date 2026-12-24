package com.ratel.runtime;

import com.ratel.api.c;
import com.ratel.api.f;

import java.lang.reflect.Method;

/**
 * hook 能力实现（runtime 内部，经 h 桥静态注入 api）。
 * LSPlant 细节、native 调用、适配器构造全部收在本类——插件只见 plugin-base 语义门面。
 */
final class HookProviderImpl implements f {

    /** 已 hook 方法的适配器（invokeOriginalMethod 需要拿到 backup） */
    private static final java.util.concurrent.ConcurrentHashMap<Method, HookerAdapter> ADAPTERS =
            new java.util.concurrent.ConcurrentHashMap<>();

    @Override
    public c.e a(Method target, c handler) {
        if (target == null || handler == null) {
            return null;
        }
        try {
            target.setAccessible(true);
            // LSPlant 回调约定：hooker 持有 public Object callback(Object[] args)
            HookerAdapter adapter = new HookerAdapter(handler, target);
            Method callback = HookerAdapter.class.getMethod("callback", Object[].class);
            Method backup = (Method) Natives.nativeHookMethod(target, adapter, callback);
            if (backup == null) {
                return null;
            }
            adapter.backup = backup; // native hook 成功后回填，callback 中调原方法
            ADAPTERS.put(target, adapter);
            return new c.e(target);
        } catch (Throwable t) {
            Bootstrap.log("hookMethod failed: " + target + " → " + t);
            return null;
        }
    }

    @Override
    public boolean b(Method target) {
        boolean ok = Natives.nativeUnhook(target);
        ADAPTERS.remove(target);
        return ok;
    }

    @Override
    public boolean c(Method method) {
        return Natives.nativeDeoptimize(method);
    }

    @Override
    public Object d(Method target, Object thisObject, Object[] args) throws Throwable {
        HookerAdapter adapter = ADAPTERS.get(target);
        if (adapter == null || adapter.backup == null) {
            throw new IllegalStateException("invokeOriginalMethod: 该方法未被 hook: " + target);
        }
        try {
            return adapter.backup.invoke(thisObject, args);
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw e.getCause() != null ? e.getCause() : e;
        }
    }

    @Override
    public c.e e(java.lang.reflect.Constructor<?> target, c handler) {
        if (target == null || handler == null) {
            return null;
        }
        try {
            target.setAccessible(true);
            HookerAdapter adapter = new HookerAdapter(handler, target);
            Method callback = HookerAdapter.class.getMethod("callback", Object[].class);
            Method backup = (Method) Natives.nativeHookConstructor(target, adapter, callback);
            if (backup == null) {
                return null;
            }
            adapter.backup = backup;
            return new c.e(target);
        } catch (Throwable t) {
            Bootstrap.log("hookConstructor failed: " + target + " -> " + t);
            return null;
        }
    }

    @Override
    public boolean f(java.lang.reflect.Constructor<?> target) {
        return Natives.nativeUnhookConstructor(target);
    }
}
