package com.ratel.manager;

import android.app.Service;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import java.util.Set;

/**
 * 守护服务（1.x AppWatchDogService 的现代替代）：只对显式加入守护集合的受管 app 定期
 * 调其控制 provider（getClientInfo）。进程死亡后这次 IPC 会触发系统重新拉起 app 进程，
 * 不依赖 Android 10+ 已失效的 /proc 进程枚举。
 */
public class WatchDogService extends Service {

    private static final String TAG = "RatelWatchDog";

    private Handler handler;

    private final Runnable loop = new Runnable() {
        @Override
        public void run() {
            try {
                tick();
            } catch (Throwable t) {
                Log.w(TAG, "tick failed", t);
            }
            handler.postDelayed(this, 5000);
        }
    };

    private void tick() {
        Set<String> watched = ManagerControlProvider.watched(this);
        for (String pkg : watched) {
            String result;
            try {
                Bundle res = getContentResolver().call(
                        Uri.parse("content://" + pkg + ".ratel.control"),
                        "getClientInfo", null, null);
                result = res == null ? "null" : "ok";
            } catch (Throwable t) {
                result = "err:" + t;
                // provider 拉不起（系统拒跨应用唤醒 / 进程状态异常）→ 回退 startActivity 引导 app
                try {
                    Intent li = getPackageManager().getLaunchIntentForPackage(pkg);
                    if (li != null) {
                        li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(li);
                        result = result + " (startActivity fallback)";
                    }
                } catch (Throwable t2) {
                    result = result + " fallback fail:" + t2;
                }
            }
            Log.i(TAG, "ping " + pkg + " -> " + result);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        handler = new Handler(Looper.getMainLooper());
        handler.post(loop);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        if (handler != null) {
            handler.removeCallbacks(loop);
        }
        super.onDestroy();
    }
}
