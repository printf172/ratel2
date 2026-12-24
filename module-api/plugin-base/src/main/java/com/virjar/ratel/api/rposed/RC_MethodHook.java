package com.virjar.ratel.api.rposed;

import com.ratel.api.c;
import com.virjar.ratel.api.rposed.callbacks.IRUnhook;
import com.virjar.ratel.api.rposed.callbacks.RCallback;

import java.lang.reflect.Member;

/**
 * Rposed 兼容层：方法 hook 回调（语义对齐 1.x RC_MethodHook）。
 */
public abstract class RC_MethodHook extends RCallback {

    public RC_MethodHook() {
        super();
    }

    public RC_MethodHook(int priority) {
        super(priority);
    }

    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
    }

    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
    }

    public static class MethodHookParam extends RCallback.Param {
        public Member method;
        public Object thisObject;
        public Object[] args;
        public boolean returnEarly = false;
        public Class<?>[] parameterTypes = null;
        private Object result;
        private Throwable throwable;

        public MethodHookParam() {
            super();
        }

        public Object getResult() {
            return result;
        }

        public void setResult(Object result) {
            this.result = result;
            this.throwable = null;
            this.returnEarly = true;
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

        public Object getResultOrThrowable() throws Throwable {
            if (throwable != null) {
                throw throwable;
            }
            return result;
        }

        /** 包内：after 阶段回填原方法结果（不触发 returnEarly）。 */
        void setResultUnchecked(Object result) {
            this.result = result;
            this.throwable = null;
            this.returnEarly = false;
        }

        /** 包内：after 阶段回填原方法异常。 */
        void setThrowableUnchecked(Throwable throwable) {
            this.throwable = throwable;
        }
    }

    /** hook 句柄（对齐 1.x RC_MethodHook.Unhook）。 */
    public class Unhook implements IRUnhook<RC_MethodHook> {
        private final Member hookedMethod;
        private final c.e handle;

        Unhook(Member hookedMethod, c.e handle) {
            this.hookedMethod = hookedMethod;
            this.handle = handle;
        }

        public Member getHookedMethod() {
            return hookedMethod;
        }

        @Override
        public RC_MethodHook getCallback() {
            return RC_MethodHook.this;
        }

        @Override
        public void unhook() {
            if (handle != null) {
                handle.b();
            }
        }
    }
}
