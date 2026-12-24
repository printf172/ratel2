package com.virjar.ratel.api.rposed;

import com.virjar.ratel.api.rposed.callbacks.RC_LoadPackage;

/** Rposed 兼容层：模块入口（对齐 1.x IRposedHookLoadPackage）。 */
public interface IRposedHookLoadPackage extends IRposedMod {

    void handleLoadPackage(RC_LoadPackage.LoadPackageParam lpparam) throws Throwable;
}
