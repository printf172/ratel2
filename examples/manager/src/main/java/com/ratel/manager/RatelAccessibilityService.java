package com.ratel.manager;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;

/**
 * 群控无障碍服务（1.x RatelAccessibilityService 的轻量版）：群控脚本可经全局动作/手势
 * 操作其他 app。服务连接后在 logcat 打 "RatelAccessibility connected"。
 */
public class RatelAccessibilityService extends AccessibilityService {

    private static final String TAG = "RatelAccessibility";
    private static RatelAccessibilityService instance;

    public static RatelAccessibilityService getInstance() {
        return instance;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        Log.i(TAG, "RatelAccessibility connected");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // 群控事件入口（后续可在此接入脚本/远程指令）
    }

    @Override
    public void onInterrupt() {
        Log.i(TAG, "RatelAccessibility interrupted");
    }

    @Override
    public void onDestroy() {
        instance = null;
        super.onDestroy();
    }

    /** 全局返回键（群控脚本可用）。 */
    public boolean performBack() {
        return performGlobalAction(GLOBAL_ACTION_BACK);
    }

    /** 单击坐标（群控脚本可用）。 */
    public boolean click(int x, int y) {
        Path path = new Path();
        path.moveTo(x, y);
        GestureDescription gd = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, 60))
                .build();
        return dispatchGesture(gd, null, null);
    }
}
