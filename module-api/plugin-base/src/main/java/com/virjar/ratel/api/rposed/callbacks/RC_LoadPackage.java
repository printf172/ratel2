package com.virjar.ratel.api.rposed.callbacks;

import android.content.pm.ApplicationInfo;

import com.virjar.ratel.api.rposed.IRposedHookLoadPackage;

/**
 * Rposed 兼容层：加载包回调（LoadPackageParam 对齐 1.x 字段）。
 */
public abstract class RC_LoadPackage extends RCallback implements IRposedHookLoadPackage {

    public RC_LoadPackage() {
        super();
    }

    public RC_LoadPackage(int priority) {
        super(priority);
    }

    public static final class LoadPackageParam extends Param {
        public String packageName;
        public String processName;
        public ClassLoader classLoader;
        public ApplicationInfo appInfo;
        public boolean isFirstApplication;
        /** 1.x 扩展字段：模块 apk 路径。 */
        public String modulePath;

        public LoadPackageParam() {
            super();
        }
    }
}
