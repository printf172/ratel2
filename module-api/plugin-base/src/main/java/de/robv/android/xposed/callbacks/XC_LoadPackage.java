package de.robv.android.xposed.callbacks;

import android.content.pm.ApplicationInfo;

/**
 * Xposed 兼容层：LoadPackageParam（宿主进程信息）。
 */
public abstract class XC_LoadPackage extends XCallback {

    public XC_LoadPackage() {
        super();
    }

    public XC_LoadPackage(int priority) {
        super(priority);
    }

    /** 由 ratel2 runtime 构造并填充（字段与 Xposed 一致，public）。 */
    public static final class LoadPackageParam {
        public String packageName;
        public String processName;
        public ClassLoader classLoader;
        public ApplicationInfo appInfo;
        public boolean isFirstApplication;

        public LoadPackageParam() {
        }
    }

    protected abstract void handleLoadPackage(LoadPackageParam lpparam) throws Throwable;

    public final void init() {
    }
}
