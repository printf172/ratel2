package ratel.module;

import android.util.Log;

import com.virjar.ratel.api.rposed.IRposedHookLoadPackage;
import com.virjar.ratel.api.rposed.RC_MethodHook;
import com.virjar.ratel.api.rposed.RposedBridge;
import com.virjar.ratel.api.rposed.RposedHelpers;
import com.virjar.ratel.api.rposed.callbacks.RC_LoadPackage;

/**
 * Rposed 兼容层 e2e：旧 1.x 模块入口（IRposedHookLoadPackage）+ RposedHelpers hook。
 */
public class Main implements IRposedHookLoadPackage {

    @Override
    public void handleLoadPackage(RC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        Log.i("RatelRposed", "rposed compat entry package=" + lpparam.packageName
                + " process=" + lpparam.processName);
        RposedHelpers.findAndHookMethod("android.app.Activity", lpparam.classLoader, "onResume",
                new RC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        String pkg = (String) RposedHelpers.callMethod(param.thisObject, "getPackageName");
                        Log.i("RatelRposed", "rposed onResume -> "
                                + param.thisObject.getClass().getName() + " pkg=" + pkg);
                        Object r = RposedBridge.invokeOriginalMethod(param.method,
                                param.thisObject, param.args);
                        Log.i("RatelRposed", "rposed invokeOriginal ok=" + (r == null));
                    }
                });
    }
}
