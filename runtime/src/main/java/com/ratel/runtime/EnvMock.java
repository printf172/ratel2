package com.ratel.runtime;

import com.ratel.api.c;

import java.io.File;
import java.lang.reflect.Method;

/**
 * 设备环境伪装（1.x envmock 的核心子集）：按用户伪装 IMEI / MEID / IMSI / ICCID /
 * 手机号 / serial / android_id / MAC / 系统属性。
 *
 * <p>全部经 LSPlant 在 Java 层 hook（before 直接返回假值，绕过原方法与权限校验）：
 * TelephonyManager、Settings.NameValueTable.getString(android_id)、Build.getSerial、
 * SystemProperties.get(serial 相关)、WifiInfo.getMacAddress。</p>
 *
 * <p>仅虚拟环境模型非 DISABLE 时启用；MULTI 下每用户指纹持久化、START_UP 每次启动重新生成。</p>
 */
final class EnvMock {

    private static boolean installed = false;
    private static String sPkg;
    private static DeviceFingerprint sFp;

    private EnvMock() {
    }

    static void init(String pkg, String apkPath) {
        if (installed) {
            return;
        }
        String model = VirtualEnvRuntime.model();
        boolean multi = VirtualEnvRuntime.MODEL_MULTI.equals(model);
        if (!multi && !VirtualEnvRuntime.MODEL_START_UP.equals(model)
                && !VirtualEnvRuntime.MODEL_INSTALL.equals(model)) {
            return;
        }
        installed = true;
        try {
            File dir;
            if (multi) {
                dir = new File("/data/data/" + pkg + "/files/ratel/users/"
                        + VirtualEnvRuntime.currentUser() + "/fake");
            } else {
                dir = new File("/data/data/" + pkg + "/files/ratel/fake/startup");
            }
            DeviceFingerprint fp = DeviceFingerprint.loadOrCreate(
                    new File(dir, "fingerprint.properties"), multi);
            sPkg = pkg;
            sFp = fp;
            Bootstrap.log("envMock: fingerprint user="
                    + (multi ? VirtualEnvRuntime.currentUser() : "-")
                    + " installOffset=" + fp.installTimeOffset
                    + " elapsedDiff=" + fp.elapsedRealtimeDiff
                    + " path=" + dir);
            installTelephony(fp);
            installSettings(fp);
            installBuild(fp);
            installSystemProperties(fp);
            installWifi(fp);
            installWifiSsid(fp);
            installLocation(fp);
            installMediaDrm(fp);
            installBinderProxies(fp);
            installClock(fp);
            try {
                // native 侧系统属性伪装（__system_property_get）：Java SystemProperties hook 之外的路径
                Natives.nativeSetFakeProperty("ro.serialno", fp.serial);
                Natives.nativeSetFakeProperty("ro.boot.serialno", fp.serial);
                Natives.nativeSetFakeProperty("ro.build.serial", fp.serial);
            } catch (Throwable t) {
                Bootstrap.log("envMock native property failed: " + t);
            }
            installFileTime(apkPath, fp);
            Bootstrap.log("envMock: installed (persist=" + multi + ") serial=" + fp.serial);
        } catch (Throwable t) {
            Bootstrap.log("envMock init failed: " + t);
        }
    }

    /** before-hook 回调基类。 */
    private abstract static class Before extends c {
        @Override
        public void a(c.d param) throws Throwable {
            before(param);
        }

        abstract void before(c.d param) throws Throwable;
    }

    /** after-hook 回调基类。 */
    private abstract static class After extends c {
        @Override
        public void b(c.d param) throws Throwable {
            after(param);
        }

        abstract void after(c.d param) throws Throwable;
    }

    // ---- TelephonyManager ----

    private static void installTelephony(final DeviceFingerprint fp) {
        try {
            Class<?> tm = Class.forName("android.telephony.TelephonyManager");
            for (final Method m : tm.getDeclaredMethods()) {
                String name = m.getName();
                if (!("getDeviceId".equals(name) || "getImei".equals(name) || "getMeid".equals(name)
                        || "getSubscriberId".equals(name) || "getSimSerialNumber".equals(name)
                        || "getLine1Number".equals(name) || "getIccSerialNumber".equals(name))) {
                    continue;
                }
                if (!String.class.equals(m.getReturnType())) {
                    continue;
                }
                RuntimeHook.hook(m, new Before() {
                    @Override
                    void before(c.d param) {
                        Object[] args = param.c;
                        boolean slot1 = args != null && args.length > 0
                                && args[0] instanceof Integer && ((Integer) args[0]) == 1;
                        String name = param.a.getName();
                        String v;
                        if ("getImei".equals(name) || "getDeviceId".equals(name)) {
                            v = slot1 ? fp.imei2 : fp.imei;
                        } else if ("getMeid".equals(name)) {
                            v = slot1 ? fp.meid2 : fp.meid;
                        } else if ("getSubscriberId".equals(name)) {
                            v = fp.subscriberId;
                        } else if ("getSimSerialNumber".equals(name)
                                || "getIccSerialNumber".equals(name)) {
                            v = fp.iccid;
                        } else {
                            v = fp.line1Number;
                        }
                        param.a(v);
                    }
                });
            }
        } catch (Throwable t) {
            Bootstrap.log("envMock telephony failed: " + t);
        }
    }

    // ---- Settings.Secure/System/Global.getString（android_id 等） ----

    private static void installSettings(final DeviceFingerprint fp) {
        try {
            Class<?> nvt = Class.forName("android.provider.Settings$NameValueTable");
            for (final Method m : nvt.getDeclaredMethods()) {
                if (!"getString".equals(m.getName()) || m.getParameterCount() != 2) {
                    continue;
                }
                RuntimeHook.hook(m, new Before() {
                    @Override
                    void before(c.d param) {
                        Object[] args = param.c;
                        if (args != null && args.length >= 2) {
                            if ("android_id".equals(args[1])) {
                                param.a(fp.androidId);
                            } else if ("bluetooth_address".equals(args[1])) {
                                param.a(fp.mac);
                            }
                        }
                    }
                });
            }
        } catch (Throwable t) {
            Bootstrap.log("envMock settings failed: " + t);
        }
    }

    // ---- Build.getSerial ----

    private static void installBuild(final DeviceFingerprint fp) {
        try {
            Class<?> build = Class.forName("android.os.Build");
            Method m = build.getMethod("getSerial");
            RuntimeHook.hook(m, new Before() {
                @Override
                void before(c.d param) {
                    param.a(fp.serial);
                }
            });
        } catch (Throwable t) {
            Bootstrap.log("envMock build.getSerial failed: " + t);
        }
    }

    // ---- SystemProperties（ro.serialno 等） ----

    private static void installSystemProperties(final DeviceFingerprint fp) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            for (final Method m : sp.getDeclaredMethods()) {
                if (!"get".equals(m.getName()) || !String.class.equals(m.getReturnType())) {
                    continue;
                }
                RuntimeHook.hook(m, new Before() {
                    @Override
                    void before(c.d param) {
                        Object[] args = param.c;
                        if (args == null || args.length == 0 || !(args[0] instanceof String)) {
                            return;
                        }
                        String key = (String) args[0];
                        if ("ro.serialno".equals(key) || "ro.boot.serialno".equals(key)
                                || "ro.build.serial".equals(key)) {
                            param.a(fp.serial);
                        }
                    }
                });
            }
        } catch (Throwable t) {
            Bootstrap.log("envMock system properties failed: " + t);
        }
    }

    // ---- WifiInfo.getMacAddress ----

    private static void installWifi(final DeviceFingerprint fp) {
        try {
            Class<?> wifiInfo = Class.forName("android.net.wifi.WifiInfo");
            for (final Method m : wifiInfo.getDeclaredMethods()) {
                if (!"getMacAddress".equals(m.getName())
                        || !String.class.equals(m.getReturnType())) {
                    continue;
                }
                RuntimeHook.hook(m, new Before() {
                    @Override
                    void before(c.d param) {
                        param.a(fp.mac);
                    }
                });
            }
        } catch (Throwable t) {
            Bootstrap.log("envMock wifi failed: " + t);
        }
    }

    // ---- WifiInfo SSID/BSSID ----

    private static void installWifiSsid(final DeviceFingerprint fp) {
        try {
            Class<?> wifiInfo = Class.forName("android.net.wifi.WifiInfo");
            for (final Method m : wifiInfo.getDeclaredMethods()) {
                if (!String.class.equals(m.getReturnType())) {
                    continue;
                }
                if ("getSSID".equals(m.getName())) {
                    RuntimeHook.hook(m, new Before() {
                        @Override
                        void before(c.d param) {
                            param.a("\"" + fp.ssid + "\"");
                        }
                    });
                } else if ("getBSSID".equals(m.getName())) {
                    RuntimeHook.hook(m, new Before() {
                        @Override
                        void before(c.d param) {
                            param.a(fp.bssid);
                        }
                    });
                }
            }
        } catch (Throwable t) {
            Bootstrap.log("envMock wifi ssid failed: " + t);
        }
    }

    // ---- 定位伪装：LocationManager.getLastKnownLocation / getLastLocation ----

    private static void installLocation(final DeviceFingerprint fp) {
        try {
            Class<?> lm = Class.forName("android.location.LocationManager");
            for (final Method m : lm.getDeclaredMethods()) {
                String n = m.getName();
                if (!"getLastKnownLocation".equals(n) && !"getLastLocation".equals(n)) {
                    continue;
                }
                if (!"android.location.Location".equals(m.getReturnType().getName())) {
                    continue;
                }
                RuntimeHook.hook(m, new Before() {
                    @Override
                    void before(c.d param) {
                        try {
                            String provider = "gps";
                            Object[] args = param.c;
                            if (args != null && args.length > 0 && args[0] instanceof String) {
                                provider = (String) args[0];
                            }
                            android.location.Location loc = new android.location.Location(provider);
                            loc.setLatitude(fp.latitude);
                            loc.setLongitude(fp.longitude);
                            loc.setAccuracy(10f);
                            loc.setTime(System.currentTimeMillis());
                            param.a(loc);
                        } catch (Throwable ignored) {
                            // 构造失败则走原方法
                        }
                    }
                });
            }
        } catch (Throwable t) {
            Bootstrap.log("envMock location failed: " + t);
        }
    }

    // ---- MediaDrm deviceUniqueId ----

    private static void installMediaDrm(final DeviceFingerprint fp) {
        try {
            Class<?> md = Class.forName("android.media.MediaDrm");
            for (final Method m : md.getDeclaredMethods()) {
                if (!"getPropertyByteArray".equals(m.getName()) || m.getParameterCount() != 1) {
                    continue;
                }
                RuntimeHook.hook(m, new Before() {
                    @Override
                    void before(c.d param) {
                        Object[] args = param.c;
                        if (args != null && args.length == 1 && "deviceUniqueId".equals(args[0])) {
                            param.a(hexToBytes(fp.mediaDrmDeviceId));
                        }
                    }
                });
            }
        } catch (Throwable t) {
            Bootstrap.log("envMock mediaDrm failed: " + t);
        }
    }

    private static byte[] hexToBytes(String hex) {
        if (hex == null) {
            return new byte[32];
        }
        int n = hex.length() / 2;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    // ---- binder 代理层（隐藏 API 类：直接调用系统服务的路径也覆盖） ----

    private static void installBinderProxies(final DeviceFingerprint fp) {
        hookProxy("com.android.internal.telephony.IPhoneSubInfo$Stub$Proxy", fp);
        hookProxy("android.os.IDeviceIdentifiersPolicyService$Stub$Proxy", fp);
        hookProxy("com.android.internal.telephony.ITelephony$Stub$Proxy", fp);
    }

    private static void hookProxy(String className, final DeviceFingerprint fp) {
        try {
            Class<?> clazz = Class.forName(className);
            for (final Method m : clazz.getDeclaredMethods()) {
                if (!String.class.equals(m.getReturnType())) {
                    continue;
                }
                final String name = m.getName();
                if (proxyValue(name, fp) == null) {
                    continue;
                }
                RuntimeHook.hook(m, new Before() {
                    @Override
                    void before(c.d param) {
                        String v = proxyValue(name, fp);
                        if (v != null) {
                            param.a(v);
                        }
                    }
                });
            }
        } catch (Throwable t) {
            Bootstrap.log("envMock binder proxy skip " + className + ": " + t);
        }
    }

    private static String proxyValue(String name, DeviceFingerprint fp) {
        if ("getImeiForSubscriber".equals(name) || "getDeviceId".equals(name)
                || "getDeviceIdForSubscriber".equals(name)) {
            return fp.imei;
        }
        if ("getMeidForSubscriber".equals(name) || "getMeid".equals(name)) {
            return fp.meid;
        }
        if ("getSubscriberId".equals(name) || "getSubscriberIdForSubscriber".equals(name)) {
            return fp.subscriberId;
        }
        if ("getIccSerialNumber".equals(name) || "getIccSerialNumberForSubscriber".equals(name)) {
            return fp.iccid;
        }
        if ("getLine1Number".equals(name) || "getLine1NumberForSubscriber".equals(name)) {
            return fp.line1Number;
        }
        if ("getSerial".equals(name)) {
            return fp.serial;
        }
        return null;
    }

    /** 文件 mtime 伪装（TimeFake）：apk 与 lib 目录 mtime 加每用户偏移（对齐 1.x fakeLibDir/fakeSourceDir）。 */
    private static void installFileTime(String apkPath, DeviceFingerprint fp) {
        try {
            if (apkPath != null) {
                long real = new java.io.File(apkPath).lastModified();
                Bootstrap.log("envMock: apk mtime path=" + apkPath + " real=" + real
                        + " offset=" + fp.installTimeOffset);
                if (real > 0) {
                    Natives.nativeSetFakeMtime(apkPath, real + fp.installTimeOffset);
                }
            }
            for (String lib : new String[]{
                    "/data/data/" + sPkg + "/lib",
                    "/data/user/0/" + sPkg + "/lib"}) {
                long real = new java.io.File(lib).lastModified();
                if (real > 0) {
                    Natives.nativeSetFakeMtime(lib, real + fp.installTimeOffset);
                }
            }
        } catch (Throwable t) {
            Bootstrap.log("envMock filetime failed: " + t);
        }
    }

    // ---- SystemClock.elapsedRealtime / elapsedRealtimeNanos 抖动（1.x TimeFake 核心） ----

    private static void installClock(final DeviceFingerprint fp) {
        try {
            Class<?> clock = Class.forName("android.os.SystemClock");
            for (final Method m : clock.getDeclaredMethods()) {
                if (!java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                if (!"long".equals(m.getReturnType().getName())) {
                    continue;
                }
                if ("elapsedRealtime".equals(m.getName())) {
                    RuntimeHook.hook(m, new After() {
                        @Override
                        void after(c.d param) {
                            long v = (Long) param.d;
                            param.a(v + fp.elapsedRealtimeDiff);
                        }
                    });
                } else if ("elapsedRealtimeNanos".equals(m.getName())) {
                    RuntimeHook.hook(m, new After() {
                        @Override
                        void after(c.d param) {
                            long v = (Long) param.d;
                            param.a(v + fp.elapsedRealtimeDiff * 1000000L);
                        }
                    });
                }
            }
        } catch (Throwable t) {
            Bootstrap.log("envMock clock failed: " + t);
        }
    }

    /**
     * 安装时间伪装（对齐 1.x TimeFake.fakeInstallTime）：由 SignatureProxy 的 getPackageInfo
     * 拦截调用，只改本 app 的 PackageInfo.firstInstallTime/lastUpdateTime。
     */
    static void patchPackageInfo(Object packageInfo) {
        if (sFp == null || sPkg == null || packageInfo == null) {
            return;
        }
        try {
            Class<?> c = packageInfo.getClass();
            Object pkg = c.getField("packageName").get(packageInfo);
            if (!sPkg.equals(pkg)) {
                return;
            }
            java.lang.reflect.Field fi = c.getField("firstInstallTime");
            java.lang.reflect.Field lu = c.getField("lastUpdateTime");
            long first = fi.getLong(packageInfo);
            long last = lu.getLong(packageInfo);
            long fake = first + sFp.installTimeOffset;
            fi.setLong(packageInfo, fake);
            if (first == last) {
                lu.setLong(packageInfo, fake);
            } else {
                lu.setLong(packageInfo, last + (fake - first));
            }
        } catch (Throwable ignored) {
        }
    }
}
