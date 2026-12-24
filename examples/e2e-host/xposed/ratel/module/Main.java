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
        // 构造器 hook（LSPlant 支持构造器；after 应在构造体执行完后回调）
        try {
            Class<?> mc = lpparam.classLoader.loadClass("com.ratel.e2ehost.MainActivity");
            java.lang.reflect.Constructor<?> ctor = mc.getDeclaredConstructor();
            XposedBridge.hookMethod(ctor, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    Log.i("RatelXposed", "xposed ctor before");
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Log.i("RatelXposed", "xposed ctor after");
                }
            });
        } catch (Throwable t) {
            Log.i("RatelXposed", "xposed ctor hook failed: " + t);
        }
    }
}
