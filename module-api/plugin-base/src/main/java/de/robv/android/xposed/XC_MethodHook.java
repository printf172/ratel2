package de.robv.android.xposed;

import com.ratel.api.c;

import java.lang.reflect.Member;
import java.util.HashMap;
import java.util.Map;

/**
 * Xposed 兼容层：方法与回调（语义对齐 Xposed API）。
 */
public abstract class XC_MethodHook {

    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
    }

    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
    }

    public static final class MethodHookParam {
        public Member method;
        public Object thisObject;
        public Object[] args;
        // 包内可见：XposedBridge（同包）在 before/after 阶段同步结果
        Object result;
        Throwable throwable;
        boolean returnEarly;
        private Map<String, Object> extras;

        public Object getResult() {
            return result;
        }

        public void setResult(Object result) {
            this.result = result;
            this.throwable = null;
            this.returnEarly = true;
        }

        public Object getResultOrThrowable() throws Throwable {
            if (throwable != null) {
                throw throwable;
            }
            return result;
        }

        public Throwable getThrowable() {
            return throwable;
        }

        public boolean hasThrowable() {
            return throwable != null;
        }

        public void setThrowable(Throwable throwable) {
            this.throwable = throwable;
            this.result = null;
            this.returnEarly = true;
        }

        public Object getObjectExtra(String key) {
            return extras == null ? null : extras.get(key);
        }

        public void setObjectExtra(String key, Object o) {
            if (extras == null) {
                extras = new HashMap<>();
            }
            extras.put(key, o);
        }
    }

    /** hook 句柄（与 Xposed 语义一致）。 */
    public class Unhook {
        private final Member hookedMethod;
        private final c.e handle;

        Unhook(Member hookedMethod, c.e handle) {
            this.hookedMethod = hookedMethod;
            this.handle = handle;
        }

        public Member getHookedMethod() {
            return hookedMethod;
        }

        public boolean isHooked() {
            return handle != null;
        }

        public void unhook() {
            if (handle != null) {
                handle.b();
            }
        }
    }
}
