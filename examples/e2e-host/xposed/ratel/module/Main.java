package ratel.module;

import android.util.Log;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Xposed 兼容层 e2e：旧 Xposed 模块入口（IXposedHookLoadPackage）+ XposedHelpers hook。
 */
public class Main implements IXposedHookLoadPackage {

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        Log.i("RatelXposed", "xposed compat entry package=" + lpparam.packageName
                + " process=" + lpparam.processName);
        XposedHelpers.findAndHookMethod("android.app.Activity", lpparam.classLoader, "onResume",
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        String pkg = (String) XposedHelpers.callMethod(param.thisObject, "getPackageName");
                        Log.i("RatelXposed", "xposed onResume -> "
                                + param.thisObject.getClass().getName() + " pkg=" + pkg);
                        Object r = XposedBridge.invokeOriginalMethod(param.method,
                                param.thisObject, param.args);
                        Log.i("RatelXposed", "xposed invokeOriginal ok=" + (r == null));
                    }
                });
    }
}
