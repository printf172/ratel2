package de.robv.android.xposed;

import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Xposed 兼容层：模块入口（assets/xposed_init 声明的类可实现本接口）。
 * ratel2 runtime 检测到该接口时构造 LoadPackageParam 并回调 handleLoadPackage。
 */
public interface IXposedHookLoadPackage {

    void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable;
}
