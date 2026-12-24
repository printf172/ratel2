package com.ratel.runtime;

import com.ratel.api.c;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * runtime 内部 Java 方法 hook（envmock 等框架层伪装用）。
 * 与模块侧 {@link HookProviderImpl} 同一条 LSPlant 链，只是回调是 runtime 自带的。
 */
final class RuntimeHook {

    private RuntimeHook() {
    }

    static void hook(Method target, c handler) {
        if (target == null || handler == null) {
            return;
        }
        try {
            if (Modifier.isAbstract(target.getModifiers())) {
                return;
            }
            target.setAccessible(true);
            HookerAdapter adapter = new HookerAdapter(handler, target);
            Method callback = HookerAdapter.class.getMethod("callback", Object[].class);
            Method backup = (Method) Natives.nativeHookMethod(target, adapter, callback);
            if (backup == null) {
                Bootstrap.log("runtime hook failed: " + target);
                return;
            }
            adapter.backup = backup;
        } catch (Throwable t) {
            Bootstrap.log("runtime hook error: " + target + " -> " + t);
        }
    }
}
