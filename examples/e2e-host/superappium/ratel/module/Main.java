package ratel.module;

import android.app.Activity;
import android.util.Log;
import android.view.View;

import com.ratel.plugin.HostApp;
import com.ratel.plugin.MethodHook;
import com.ratel.plugin.RatelHelpers;
import com.ratel.plugin.RatelModule;
import com.virjar.ratel.api.extension.superappium.ViewImage;
import com.virjar.ratel.api.extension.superappium.ViewImages;

/** SuperAppium e2e：对当前 Activity 的 View 树跑 XPath。 */
public class Main extends RatelModule {

    @Override
    protected void handleLoadPackage(HostApp app) throws Throwable {
        RatelHelpers.findAndHookMethod(Activity.class, "onResume", new MethodHook() {
            @Override
            public void afterHookedMethod(Param param) {
                try {
                    Activity activity = (Activity) param.thisObject();
                    View root = activity.getWindow().getDecorView();
                    ViewImage viewImage = new ViewImage(root);
                    ViewImages all = viewImage.xpath("//*");
                    Log.i("RatelSuperAppium", "superappium xpath nodes=" + all.size()
                            + " rootType=" + viewImage.getType());
                } catch (Throwable t) {
                    Log.i("RatelSuperAppium", "superappium failed: " + t);
                }
            }
        });
    }
}
