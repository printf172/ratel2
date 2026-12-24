package com.virjar.ratel.api.rposed;

/**
 * Rposed 兼容层：整方法替换（对齐 1.x RC_MethodReplacement）。
 */
public abstract class RC_MethodReplacement extends RC_MethodHook {

    public static final RC_MethodReplacement DO_NOTHING = new RC_MethodReplacement() {
        @Override
        protected Object replaceHookedMethod(MethodHookParam param) throws Throwable {
            return null;
        }
    };

    public RC_MethodReplacement() {
        super();
    }

    public RC_MethodReplacement(int priority) {
        super(priority);
    }

    @Override
    protected final void beforeHookedMethod(MethodHookParam param) throws Throwable {
        try {
            param.setResult(replaceHookedMethod(param));
        } catch (Throwable t) {
            param.setThrowable(t);
        }
    }

    @Override
    protected final void afterHookedMethod(MethodHookParam param) throws Throwable {
    }

    protected abstract Object replaceHookedMethod(MethodHookParam param) throws Throwable;
}
