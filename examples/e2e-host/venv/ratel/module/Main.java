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
                    // 切用户会杀进程；先去掉 extra，避免系统重启 Activity 时再次触发切换
                    // （否则 onResume 每次都被同一个 extra 触发，形成杀进程-重启循环）
                    activity.getIntent().removeExtra("ratelSwitchUser");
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
                Log.i(TAG, "venv-vsys=[" + read(new File("/sdcard/ratel-venv-syscall.txt")) + "]");
                Log.i(TAG, "venv-rawsvc=[" + read(new File("/sdcard/ratel-venv-rawsvc.txt")) + "]");
                Log.i(TAG, "venv-buildprop=" + buildPropLine("ro.product.model")
                        + "|" + buildPropLine("ro.build.fingerprint"));
                Log.i(TAG, "venv-carrier=" + carrier(activity));
                Log.i(TAG, "venv-extra=" + extra(activity));
                Log.i(TAG, "venv-sigs=" + sigSha(activity, activity.getPackageName())
                        + "|" + sigSha(activity, "android"));
                Log.i(TAG, "venv-ver=" + android.os.Build.VERSION.RELEASE + "|"
                        + android.os.Build.VERSION.SDK_INT);
            }
        });
    }

    /** 签名代理回归：宿主包应被替换为原始证书，其它包（android）必须保持原样。 */
    private static String sigSha(Activity activity, String pkg) {
        try {
            android.content.pm.Signature[] sigs = activity.getPackageManager()
                    .getPackageInfo(pkg, android.content.pm.PackageManager.GET_SIGNATURES)
                    .signatures;
            if (sigs == null || sigs.length == 0) {
                return "";
            }
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(sigs[0].toByteArray());
            StringBuilder sb = new StringBuilder();
            for (byte b : d) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "ERR:" + t;
        }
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

    private static String carrier(Activity a) {
        try {
            android.telephony.TelephonyManager tm = (android.telephony.TelephonyManager)
                    a.getSystemService(android.content.Context.TELEPHONY_SERVICE);
            return tm.getNetworkOperator() + "|" + tm.getSimOperator() + "|"
                    + tm.getNetworkOperatorName() + "|" + tm.getSimOperatorName() + "|"
                    + tm.getSimCountryIso() + "|" + tm.getNetworkCountryIso();
        } catch (Throwable t) {
            return "ERR:" + t;
        }
    }

    private static String extra(Activity a) {
        StringBuilder sb = new StringBuilder();
        try {
            sb.append("inst=").append(a.getPackageManager()
                    .getInstallerPackageName(a.getPackageName()));
        } catch (Throwable t) {
            sb.append("inst=ERR");
        }
        try {
            android.content.pm.InstallSourceInfo isi = a.getPackageManager()
                    .getInstallSourceInfo(a.getPackageName());
            sb.append(";installing=").append(isi.getInstallingPackageName());
        } catch (Throwable t) {
            sb.append(";installing=ERR");
        }
        try {
            String wlan = "";
            java.util.Enumeration<java.net.NetworkInterface> en =
                    java.net.NetworkInterface.getNetworkInterfaces();
            while (en.hasMoreElements()) {
                java.net.NetworkInterface ni = en.nextElement();
                if ("wlan0".equals(ni.getName())) {
                    byte[] hw = ni.getHardwareAddress();
                    if (hw != null) {
                        StringBuilder m = new StringBuilder();
                        for (byte b : hw) {
                            m.append(String.format("%02x", b));
                        }
                        wlan = m.toString();
                    }
                }
            }
            sb.append(";wlan=").append(wlan);
        } catch (Throwable t) {
            sb.append(";wlan=ERR");
        }
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager)
                    a.getApplicationContext()
                            .getSystemService(android.content.Context.WIFI_SERVICE);
            sb.append(";scan=").append(wm == null ? -1 : wm.getScanResults().size());
        } catch (Throwable t) {
            sb.append(";scan=ERR");
        }
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            String g = (String) sp.getMethod("get", String.class).invoke(null, "ro.debuggable");
            int gi = (Integer) sp.getMethod("getInt", String.class, int.class)
                    .invoke(null, "ro.debuggable", -1);
            boolean gb = (Boolean) sp.getMethod("getBoolean", String.class, boolean.class)
                    .invoke(null, "ro.debuggable", true);
            sb.append(";debug=").append(g).append("/").append(gi).append("/").append(gb);
        } catch (Throwable t) {
            sb.append(";debug=ERR");
        }
        try {
            android.bluetooth.BluetoothAdapter ba =
                    android.bluetooth.BluetoothAdapter.getDefaultAdapter();
            sb.append(";bt=").append(ba == null ? "null"
                    : (ba.getAddress() + "/" + ba.getName()));
        } catch (Throwable t) {
            sb.append(";bt=ERR");
        }
        return sb.toString();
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
