package ratel.module;

import android.app.Activity;
import android.util.Log;

import com.ratel.plugin.HostApp;
import com.ratel.plugin.MethodHook;
import com.ratel.plugin.RatelHelpers;
import com.ratel.plugin.RatelModule;
import com.ratel.plugin.VirtualEnv;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * 一机多号 e2e 测试模块：记录当前用户 + 数据文件内容，
 * 收到 intent extra ratelSwitchUser 时切换用户（重启进程）。
 */
public class Main extends RatelModule {
    private static final String TAG = "RatelVenv";

    @Override
    protected void handleLoadPackage(HostApp app) throws Throwable {
        Log.i(TAG, "venv-module loaded package=" + app.packageName()
                + " model=" + VirtualEnv.model()
                + " user=" + VirtualEnv.currentUser()
                + " users=" + VirtualEnv.availableUsers());
        RatelHelpers.findAndHookMethod(Activity.class, "onResume", new MethodHook() {
            @Override
            public void afterHookedMethod(Param param) {
                Activity activity = (Activity) param.thisObject();
                String target = null;
                if (activity.getIntent() != null) {
                    target = activity.getIntent().getStringExtra("ratelSwitchUser");
                }
                if (target != null) {
                    // 切换用户会杀进程：不写 marker，直接切
                    Log.i(TAG, "venv-switch-target=" + target);
                    VirtualEnv.switchUser(target);
                    return;
                }
                File marker = new File(activity.getFilesDir(), "venv-marker.txt");
                String before = read(marker);
                String user = VirtualEnv.currentUser();
                Log.i(TAG, "venv-user=" + user);
                Log.i(TAG, "venv-before=[" + before + "]");
                write(marker, before + "<" + user + ">");
                Log.i(TAG, "venv-after=[" + before + "<" + user + ">]");
                Log.i(TAG, "venv-fp=" + fingerprint(activity));
                Log.i(TAG, "venv-loc=" + location(activity));
                Log.i(TAG, "venv-elapsed=" + android.os.SystemClock.elapsedRealtime()
                        + "," + (android.os.SystemClock.elapsedRealtimeNanos() / 1000000L));
                Log.i(TAG, "venv-install=" + installTime(activity));
                Log.i(TAG, "venv-filetime=" + new java.io.File(
                        activity.getApplicationInfo().sourceDir).lastModified());
                Log.i(TAG, "venv-src=" + activity.getApplicationInfo().sourceDir);
                Log.i(TAG, "venv-bootid=" + readBootId());
                sdcard();
                size(activity);
                Log.i(TAG, "venv-build=" + android.os.Build.MANUFACTURER + "|"
                        + android.os.Build.BRAND + "|" + android.os.Build.MODEL + "|"
                        + android.os.Build.DEVICE + "|" + android.os.Build.FINGERPRINT + "|"
                        + android.os.Build.SERIAL + "|" + android.os.Build.ID + "|"
                        + android.os.Build.DISPLAY);
                Log.i(TAG, "venv-settings=" + android.provider.Settings.Secure.getString(
                        activity.getContentResolver(),
                        android.provider.Settings.Secure.ANDROID_ID)
                        + "|" + android.provider.Settings.Secure.getString(
                        activity.getContentResolver(), "advertising_id")
                        + "|" + android.provider.Settings.Secure.getString(
                        activity.getContentResolver(), "oaid"));
                Log.i(TAG, "venv-buildprop=" + buildPropLine("ro.product.model")
                        + "|" + buildPropLine("ro.build.fingerprint"));
            }
        });
    }

    /** SdcardFake：/sdcard 被重定向到每用户目录（marker 隔离验证）。 */
    private static void sdcard() {
        try {
            File f = new File("/sdcard/ratel-venv-sdcard.txt");
            String before = read(f);
            Log.i(TAG, "venv-sdcard-before=[" + before + "]");
            write(f, before + "<" + VirtualEnv.currentUser() + ">");
            Log.i(TAG, "venv-sdcard-after=[" + before + "<" + VirtualEnv.currentUser() + ">]");
        } catch (Throwable t) {
            Log.i(TAG, "venv-sdcard-err=" + t);
        }
    }

    /** SizeFake：内存总量 / statvfs 块数（每用户偏移）。 */
    private static void size(Activity activity) {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager)
                    activity.getSystemService(android.content.Context.ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            Log.i(TAG, "venv-mem=" + mi.totalMem);
            Log.i(TAG, "venv-blocks=" + new android.os.StatFs("/data").getBlockCount());
        } catch (Throwable t) {
            Log.i(TAG, "venv-size-err=" + t);
        }
    }

    /** 文件特征伪装（envmock LinuxFileFake）：/proc boot_id 被重定向到假文件。 */
    private static String readBootId() {
        try (java.io.FileInputStream in = new java.io.FileInputStream(
                "/proc/sys/kernel/random/boot_id")) {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[128];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), "UTF-8").trim();
        } catch (Throwable t) {
            return "ERR:" + t;
        }
    }

    /** 安装时间伪装（envmock）：PackageInfo.firstInstallTime。 */
    private static String installTime(Activity activity) {
        try {
            long first = activity.getPackageManager()
                    .getPackageInfo(activity.getPackageName(), 0).firstInstallTime;
            return String.valueOf(first);
        } catch (Throwable t) {
            return "ERR:" + t;
        }
    }

    /** 定位伪装（envmock）：LocationManager.getLastKnownLocation 返回假坐标。 */
    private static String location(Activity activity) {
        try {
            android.location.LocationManager lm = (android.location.LocationManager)
                    activity.getSystemService(android.content.Context.LOCATION_SERVICE);
            if (lm == null) {
                return "lm=null";
            }
            android.location.Location loc = lm.getLastKnownLocation("gps");
            return loc == null ? "loc=null" : (loc.getLatitude() + "," + loc.getLongitude());
        } catch (Throwable t) {
            return "ERR:" + t;
        }
    }

    /** 设备指纹（envmock 生效时）：IMEI / android_id / serial / MAC。 */
    private static String fingerprint(Activity activity) {
        try {
            android.telephony.TelephonyManager tm = (android.telephony.TelephonyManager)
                    activity.getSystemService(android.content.Context.TELEPHONY_SERVICE);
            String imei = tm == null ? "null" : tm.getImei();
            String aid = android.provider.Settings.Secure.getString(
                    activity.getContentResolver(), android.provider.Settings.Secure.ANDROID_ID);
            String serial = android.os.Build.getSerial();
            String mac = "";
            try {
                android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager)
                        activity.getApplicationContext()
                                .getSystemService(android.content.Context.WIFI_SERVICE);
                if (wm != null && wm.getConnectionInfo() != null) {
                    mac = wm.getConnectionInfo().getMacAddress();
                }
            } catch (Throwable ignored) {
            }
            return "imei=" + imei + ";aid=" + aid + ";serial=" + serial + ";mac=" + mac;
        } catch (Throwable t) {
            return "ERR:" + t;
        }
    }

    private static String read(File f) {
        if (!f.isFile()) {
            return "";
        }
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return "ERR:" + t;
        }
    }

    private static String buildPropLine(String key) {
        try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(
                new FileInputStream("/system/build.prop"), "UTF-8"))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith(key + "=")) {
                    return line.substring(key.length() + 1).trim();
                }
            }
        } catch (Throwable t) {
            return "ERR:" + t;
        }
        return "";
    }

    private static void write(File f, String s) {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(s.getBytes("UTF-8"));
        } catch (Throwable t) {
            Log.i(TAG, "venv-write-failed=" + t);
        }
    }
}
