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
    private static final java.util.Set<Object> sInstallSources = java.util.Collections
            .newSetFromMap(new java.util.IdentityHashMap<Object, Boolean>());

    private EnvMock() {
    }

    static void init(String pkg, String apkPath) {
        if (installed) {
            return;
        }
        String model = VirtualEnvRuntime.model();
        boolean multi = VirtualEnvRuntime.MODEL_MULTI.equals(model);
        boolean install = VirtualEnvRuntime.MODEL_INSTALL.equals(model);
        if (!multi && !VirtualEnvRuntime.MODEL_START_UP.equals(model) && !install) {
            return;
        }
        installed = true;
        try {
            File dir;
            boolean persistFp = multi || install;
            if (multi) {
                dir = new File("/data/data/" + pkg + "/files/ratel/users/"
                        + VirtualEnvRuntime.currentUser() + "/fake");
            } else if (install) {
                dir = new File("/data/data/" + pkg + "/files/ratel/fake/install");
            } else {
                dir = new File("/data/data/" + pkg + "/files/ratel/fake/startup");
            }
            DeviceFingerprint fp = DeviceFingerprint.loadOrCreate(
                    new File(dir, "fingerprint.properties"), persistFp);
            sPkg = pkg;
            sFp = fp;
            Bootstrap.log("envMock: fingerprint user="
                    + (multi ? VirtualEnvRuntime.currentUser() : (install ? "install" : "-"))
                    + " installOffset=" + fp.installTimeOffset
                    + " elapsedDiff=" + fp.elapsedRealtimeDiff
                    + " path=" + dir);
            installTelephony(fp);
            installSettings(fp);
            installBuild(fp, dir);
            installSystemProperties(fp);
            installWifi(fp);
            installWifiSsid(fp);
            installLocation(fp);
            installLocationBinder(fp);
            installMediaDrm(fp);
            installBinderProxies(fp);
            installSubscriptionInfo(fp);
            installClock(fp);
            installFileTime(apkPath, fp);
            installNetwork(fp);
            installLinuxFiles(pkg, dir, fp);
            installSdcard(pkg, dir);
            installSize(fp);
            installOaidSdks(fp);
            installMoreSpoofs(fp);
            try {
                // 裸 svc 守护与宿主自带 SIGTRAP 信号栈（崩溃/安全模式 SDK）可能冲突，
                // 由项目配置显式开启；默认关闭，不影响 envMock/MULTI 文件重定向。
                boolean guardOn = Bootstrap.runtimeConfig != null
                        && Bootstrap.runtimeConfig.getBoolean("syscallGuard", false);
                if (guardOn) {
                    boolean ok = Natives.nativeEnableSyscallGuard();
                    Bootstrap.log("envMock: syscall guard " + (ok ? "enabled" : "unsupported"));
                } else {
                    Bootstrap.log("envMock: syscall guard off (syscallGuard=false)");
                }
            } catch (Throwable t) {
                Bootstrap.log("envMock: syscall guard failed: " + t);
            }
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
                        || "getLine1Number".equals(name) || "getIccSerialNumber".equals(name)
                        || "getNetworkOperator".equals(name) || "getSimOperator".equals(name)
                        || "getNetworkOperatorName".equals(name)
                        || "getSimOperatorName".equals(name)
                        || "getSimCountryIso".equals(name) || "getNetworkCountryIso".equals(name))) {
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
                        } else if ("getNetworkOperator".equals(name)
                                || "getSimOperator".equals(name)) {
                            v = fp.mccMnc;
                        } else if ("getNetworkOperatorName".equals(name)
                                || "getSimOperatorName".equals(name)) {
                            v = fp.carrierName;
                        } else if ("getSimCountryIso".equals(name)
                                || "getNetworkCountryIso".equals(name)) {
                            v = "cn";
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
                            String v = settingsValue(args[1], fp);
                            if (v != null) {
                                param.a(v);
                            }
                        }
                    }
                });
            }
        } catch (Throwable t) {
            Bootstrap.log("envMock settings failed: " + t);
        }
        // 1.x SettingsFake：Settings$NameValueCache.getStringForUser（Settings.Secure/System/Global
        // 的 Java 读取都经此），覆盖 direct getString 之外的所有调用方
        try {
            Class<?> nvc = Class.forName("android.provider.Settings$NameValueCache");
            for (final Method m : nvc.getDeclaredMethods()) {
                if (!"getStringForUser".equals(m.getName())) {
                    continue;
                }
                RuntimeHook.hook(m, new Before() {
                    @Override
                    void before(c.d param) {
                        Object[] args = param.c;
                        if (args != null) {
                            for (Object a : args) {
                                if (a instanceof String) {
                                    String v = settingsValue(a, fp);
                                    if (v != null) {
                                        param.a(v);
                                        return;
                                    }
                                }
                            }
                        }
                    }
                });
            }
        } catch (Throwable t) {
            Bootstrap.log("envMock settings cache failed: " + t);
        }
    }

    private static String settingsValue(Object key, DeviceFingerprint fp) {
        if (!(key instanceof String)) {
            return null;
        }
        switch ((String) key) {
            case "android_id":
                return fp.androidId;
            case "bluetooth_address":
                return fp.mac;
            case "advertising_id":
                return fp.advertisingId;
            case "oaid":
            case "pps_oaid":
                return fp.oaid;
            case "adb_enabled":
                return "0";
            default:
                return null;
        }
    }

    // ---- Build 机型字段 + Build.getSerial + build.prop 文件（增强：整机画像一致） ----

    private static void installBuild(final DeviceFingerprint fp, File fakeDir) {
        try {
            Class<?> build = Class.forName("android.os.Build");
            String[] p = fp.profile();
            setStaticField(build, "BRAND", p[0]);
            setStaticField(build, "MANUFACTURER", p[1]);
            setStaticField(build, "MODEL", p[2]);
            setStaticField(build, "DEVICE", p[3]);
            setStaticField(build, "PRODUCT", p[4]);
            setStaticField(build, "BOARD", p[5]);
            setStaticField(build, "HARDWARE", p[6]);
            setStaticField(build, "ID", p[7]);
            setStaticField(build, "DISPLAY", p[8]);
            setStaticField(build, "BOOTLOADER", p[9]);
            setStaticField(build, "FINGERPRINT", profileFingerprint(fp));
            setStaticField(build, "SERIAL", fp.serial);
            // fingerprint 的 type/tags 与 Build 字段一致；隐藏 debug/emulator 标记
            setStaticField(build, "TAGS", "release-keys");
            setStaticField(build, "TYPE", "user");
            setStaticField(build, "USER", "android-build");
            setStaticField(build, "HOST", "abfarm-" + Integer.toHexString(fp.androidId.hashCode()));
            setStaticField(build, "RADIO", "unknown");
            setStaticBoolean(build, "IS_DEBUGGABLE", false);
            setStaticBoolean(build, "IS_EMULATOR", false);
            setStaticBoolean(build, "IS_USER", true);
            setStaticBoolean(build, "IS_USERDEBUG", false);
            setStaticBoolean(build, "IS_ENG", false);
            Method m = build.getMethod("getSerial");
            RuntimeHook.hook(m, new Before() {
                @Override
                void before(c.d param) {
                    param.a(fp.serial);
                }
            });
            installBuildProp(fp, fakeDir);
        } catch (Throwable t) {
            Bootstrap.log("envMock build failed: " + t);
        }
    }

    private static void setStaticField(Class<?> c, String name, String value) {
        try {
            java.lang.reflect.Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            f.set(null, value);
        } catch (Throwable t) {
            Bootstrap.log("envMock build field " + name + " failed: " + t);
        }
    }

    private static void setStaticBoolean(Class<?> c, String name, boolean value) {
        try {
            java.lang.reflect.Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            f.setBoolean(null, value);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 机型画像的 fingerprint，释放号对齐真实 Build.VERSION.RELEASE（避免
     * "fingerprint 写 13 / Build.VERSION.RELEASE 是 12" 这种可被风控直接对出来的矛盾）。
     */
    private static String profileFingerprint(DeviceFingerprint fp) {
        String[] p = fp.profile();
        String f = p[10];
        String rel = android.os.Build.VERSION.RELEASE;
        int c1 = f.indexOf(':');
        if (c1 > 0 && rel != null && !rel.isEmpty()) {
            int c2 = f.indexOf('/', c1 + 1);
            if (c2 > c1) {
                return f.substring(0, c1 + 1) + rel + f.substring(c2);
            }
        }
        return f;
    }

    private static void installBuildProp(DeviceFingerprint fp, File fakeDir) {
        try {
            File fake = new File(fakeDir, "build.prop");
            java.util.Map<String, String> map = propertyMap(fp);
            StringBuilder sb = new StringBuilder();
            java.util.Set<String> used = new java.util.HashSet<>();
            File orig = new File("/system/build.prop");
            boolean readOk = false;
            if (orig.isFile() && orig.canRead()) {
                try (java.io.BufferedReader br = new java.io.BufferedReader(
                        new java.io.InputStreamReader(new java.io.FileInputStream(orig), "UTF-8"))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        String t = line.trim();
                        if (t.isEmpty() || t.startsWith("#")) {
                            sb.append(line).append('\n');
                            continue;
                        }
                        int eq = t.indexOf('=');
                        if (eq > 0) {
                            String k = t.substring(0, eq).trim();
                            String v = map.get(k);
                            if (v != null) {
                                sb.append(k).append('=').append(v).append('\n');
                                used.add(k);
                                continue;
                            }
                        }
                        sb.append(line).append('\n');
                    }
                    readOk = true;
                }
            }
            for (java.util.Map.Entry<String, String> e : map.entrySet()) {
                if (!used.contains(e.getKey())) {
                    sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
                }
            }
            if (!readOk) {
                sb.append("# ratel fake build.prop\n");
            }
            try (java.io.FileOutputStream fo = new java.io.FileOutputStream(fake)) {
                fo.write(sb.toString().getBytes("UTF-8"));
            }
            Natives.nativeRedirectFile("/system/build.prop", fake.getAbsolutePath());
            Bootstrap.log("envMock: build.prop redirected -> " + fake);
        } catch (Throwable t) {
            Bootstrap.log("envMock build.prop failed: " + t);
        }
    }

    // ---- SystemProperties（ro.serialno / 机型属性 / 调试状态）+ native __system_property_get ----

    private static void installSystemProperties(final DeviceFingerprint fp) {
        final java.util.Map<String, String> fake = propertyMap(fp);
        for (java.util.Map.Entry<String, String> e : fake.entrySet()) {
            try {
                Natives.nativeSetFakeProperty(e.getKey(), e.getValue());
            } catch (Throwable t) {
                Bootstrap.log("envMock native property " + e.getKey() + " failed: " + t);
            }
        }
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            for (final Method m : sp.getDeclaredMethods()) {
                final String mn = m.getName();
                final boolean isGet = "get".equals(mn) && String.class.equals(m.getReturnType());
                final boolean isInt = "getInt".equals(mn) && int.class.equals(m.getReturnType());
                final boolean isBool = "getBoolean".equals(mn)
                        && boolean.class.equals(m.getReturnType());
                final boolean isLong = "getLong".equals(mn) && long.class.equals(m.getReturnType());
                if (!isGet && !isInt && !isBool && !isLong) {
                    continue;
                }
                RuntimeHook.hook(m, new Before() {
                    @Override
                    void before(c.d param) {
                        Object[] args = param.c;
                        if (args == null || args.length == 0 || !(args[0] instanceof String)) {
                            return;
                        }
                        String v = fake.get(args[0]);
                        if (v == null) {
                            return;
                        }
                        if (isGet) {
                            param.a(v);
                        } else if (isInt) {
                            try {
                                param.a(Integer.parseInt(v));
                            } catch (Throwable ignored) {
                            }
                        } else if (isBool) {
                            param.a(Boolean.parseBoolean(v) || "1".equals(v));
                        } else if (isLong) {
                            try {
                                param.a(Long.parseLong(v));
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                });
            }
        } catch (Throwable t) {
            Bootstrap.log("envMock system properties failed: " + t);
        }
    }

    private static java.util.Map<String, String> propertyMap(DeviceFingerprint fp) {
        java.util.Map<String, String> map = new java.util.HashMap<>();
        String[] p = fp.profile();
        map.put("ro.product.brand", p[0]);
        map.put("ro.product.manufacturer", p[1]);
        map.put("ro.product.model", p[2]);
        map.put("ro.product.device", p[3]);
        map.put("ro.product.product", p[4]);
        map.put("ro.product.board", p[5]);
        map.put("ro.hardware", p[6]);
        map.put("ro.build.id", p[7]);
        map.put("ro.build.display.id", p[8]);
        map.put("ro.boot.bootloader", p[9]);
        map.put("ro.build.fingerprint", profileFingerprint(fp));
        map.put("ro.serialno", fp.serial);
        map.put("ro.boot.serialno", fp.serial);
        map.put("ro.build.serial", fp.serial);
        // 1.x SystemPropertiesFake：隐藏调试/USB 状态
        map.put("ro.debuggable", "0");
        map.put("persist.sys.usb.config", "none");
        map.put("sys.usb.config", "mtp");
        map.put("sys.usb.state", "mtp");
        map.put("adb_enabled", "0");
        // 1.x SystemPropertiesFake：baseband 尾段按用户改写（保持格式与长度）
        try {
            String baseband = (String) Class.forName("android.os.SystemProperties")
                    .getMethod("get", String.class).invoke(null, "gsm.version.baseband");
            if (baseband != null && !baseband.trim().isEmpty()
                    && !"unknown".equalsIgnoreCase(baseband)) {
                map.put("gsm.version.baseband", mutateTail(baseband, fp));
            }
        } catch (Throwable ignored) {
        }
        return map;
    }

    /** 保持长度，把尾段 4 个字符替换成每用户稳定的十六进制（baseband 假值）。 */
    private static String mutateTail(String s, DeviceFingerprint fp) {
        if (s.length() <= 4) {
            return s;
        }
        String h = Integer.toHexString(fp.androidId.hashCode());
        while (h.length() < 4) {
            h = "0" + h;
        }
        return s.substring(0, s.length() - 4) + h.substring(h.length() - 4).toUpperCase();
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

    // ---- 网络特征伪装（1.x NetworkMockController）：隐藏 VPN 痕迹、过滤虚拟网卡 ----

    private static void installNetwork(final DeviceFingerprint fp) {
        final int TRANSPORT_VPN = 4;
        final int NET_CAPABILITY_NOT_VPN = 15;
        try {
            Class<?> nc = Class.forName("android.net.NetworkCapabilities");
            for (final Method m : nc.getDeclaredMethods()) {
                if (m.getParameterCount() != 1 || m.getParameterTypes()[0] != int.class) {
                    continue;
                }
                if ("hasTransport".equals(m.getName())) {
                    RuntimeHook.hook(m, new Before() {
                        @Override
                        void before(c.d param) {
                            if (param.c != null && param.c.length == 1
                                    && Integer.valueOf(TRANSPORT_VPN).equals(param.c[0])) {
                                param.a(Boolean.FALSE);
                            }
                        }
                    });
                } else if ("hasCapability".equals(m.getName())) {
                    RuntimeHook.hook(m, new Before() {
                        @Override
                        void before(c.d param) {
                            if (param.c != null && param.c.length == 1
                                    && Integer.valueOf(NET_CAPABILITY_NOT_VPN).equals(param.c[0])) {
                                param.a(Boolean.TRUE);
                            }
                        }
                    });
                }
            }
        } catch (Throwable t) {
            Bootstrap.log("envMock network caps failed: " + t);
        }
        try {
            Class<?> proxy = Class.forName("android.net.IConnectivityManager$Stub$Proxy");
            for (final Method m : proxy.getDeclaredMethods()) {
                if (!"getNetworkCapabilities".equals(m.getName())) {
                    continue;
                }
                RuntimeHook.hook(m, new After() {
                    @Override
                    void after(c.d param) {
                        Object caps = param.d;
                        if (caps == null) {
                            return;
                        }
                        try {
                            Method has = caps.getClass().getMethod("hasTransport", int.class);
                            if (Boolean.TRUE.equals(has.invoke(caps, TRANSPORT_VPN))) {
                                Method remove = caps.getClass().getMethod("removeTransportType", int.class);
                                remove.invoke(caps, TRANSPORT_VPN);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
        } catch (Throwable t) {
            Bootstrap.log("envMock connectivity proxy failed: " + t);
        }
        try {
            Class<?> ni = Class.forName("java.net.NetworkInterface");
            for (final Method m : ni.getDeclaredMethods()) {
                if (!"getAll".equals(m.getName())) {
                    continue;
                }
                RuntimeHook.hook(m, new After() {
                    @Override
                    void after(c.d param) {
                        if (!(param.d instanceof Object[])) {
                            return;
                        }
                        Object[] arr = (Object[]) param.d;
                        java.util.List<Object> out = new java.util.ArrayList<>();
                        for (Object o : arr) {
                            if (o == null) {
                                continue;
                            }
                            String name = "";
                            try {
                                name = (String) o.getClass().getMethod("getName").invoke(o);
                            } catch (Throwable ignored) {
                            }
                            if (name != null && (name.contains("tun0")
                                    || name.contains("pptp0") || name.contains("other0"))) {
                                continue;
                            }
                            out.add(o);
                        }
                        if (out.size() != arr.length) {
                            param.a(out.toArray());
                        }
                    }
                });
            }
        } catch (Throwable t) {
            Bootstrap.log("envMock network interfaces failed: " + t);
        }
        // 1.x NetworkMockController：修改 IPv6 地址末 3 字节（每用户稳定），避免 IPv6 前缀泄露
        try {
            Class<?> holder6 = Class.forName("java.net.Inet6Address$Inet6AddressHolder");
            for (final Method m : holder6.getDeclaredMethods()) {
                if (!"init".equals(m.getName()) || m.getParameterCount() != 2) {
                    continue;
                }
                RuntimeHook.hook(m, new Before() {
                    @Override
                    void before(c.d param) {
                        Object[] args = param.c;
                        if (args != null && args.length == 2 && args[0] instanceof byte[]) {
                            byte[] a = (byte[]) args[0];
                            java.util.Random r = new java.util.Random(fp.androidId.hashCode() + 100);
                            for (int i = 1; i <= 3 && i <= a.length; i++) {
                                a[a.length - i] = (byte) (a[a.length - i] ^ r.nextInt(512));
                            }
                        }
                    }
                });
            }
        } catch (Throwable t) {
            Bootstrap.log("envMock ipv6 skip: " + t);
        }
    }

    // ---- 文件特征伪装（1.x LinuxFileFake 子集）：boot_id / 网卡地址 / soc 序列号 ----

    private static void installLinuxFiles(String pkg, File fakeDir, DeviceFingerprint fp) {
        try {
            File linuxDir = new File(fakeDir, "linux");
            linuxDir.mkdirs();
            // 先读真实 boot_id（重定向安装后读到的就是假文件了）
            String realBootId = "";
            try (java.io.FileInputStream in = new java.io.FileInputStream(
                    "/proc/sys/kernel/random/boot_id")) {
                byte[] b = new byte[128];
                int n = in.read(b);
                if (n > 0) {
                    realBootId = new String(b, 0, n, "UTF-8").trim();
                }
            } catch (Throwable ignored) {
            }
            redirectContent(new File(linuxDir, "boot_id"),
                    "/proc/sys/kernel/random/boot_id", fp.bootId);
            // 1.x LinuxFileFake：/dev/ashmem/<假 boot_id> → /dev/ashmem/<真 boot_id>
            if (!realBootId.isEmpty()) {
                try {
                    Natives.nativeRedirectFile("/dev/ashmem" + fp.bootId,
                            "/dev/ashmem" + realBootId);
                } catch (Throwable ignored) {
                }
            }
            String[] netPaths = {
                    "/sys/class/net/eth0/address", "/sys/class/net/eth1/address",
                    "/sys/class/net/eth2/address", "/sys/class/net/wlan0/address",
                    "/sys/class/net/wifi/address"
            };
            for (String path : netPaths) {
                String name = path.substring(path.indexOf("/net/") + 5).replace('/', '_');
                redirectContent(new File(linuxDir, name), path, fp.bssid + "\n");
            }
            redirectContent(new File(linuxDir, "soc0_serial_number"),
                    "/sys/devices/soc0/serial_number", fp.serial);
            Bootstrap.log("envMock: linux files redirected (" + linuxDir + ")");
        } catch (Throwable t) {
            Bootstrap.log("envMock linux files failed: " + t);
        }
    }

    private static void redirectContent(File fake, String originalPath, String content) {
        try {
            if (!fake.isFile() || fake.length() == 0) {
                java.io.FileOutputStream fo = new java.io.FileOutputStream(fake);
                try {
                    fo.write(content.getBytes("UTF-8"));
                } finally {
                    fo.close();
                }
            }
            Natives.nativeRedirectFile(originalPath, fake.getAbsolutePath());
        } catch (Throwable t) {
            Bootstrap.log("envMock redirect " + originalPath + " failed: " + t);
        }
    }

    // ---- SdcardFake（1.x）：/sdcard、/storage/emulated/0、/mnt/sdcard 重定向到每用户目录 ----

    private static void installSdcard(String pkg, File fakeDir) {
        try {
            File card = new File(fakeDir, "sdcard");
            card.mkdirs();
            String to = card.getAbsolutePath();
            for (String from : new String[]{"/sdcard/", "/storage/emulated/0/", "/mnt/sdcard/"}) {
                Natives.nativeRedirectDir(from, to);
            }
            // 常见目录预建（app 写这些路径时映射进来）
            new File(card, "Android/data/" + pkg).mkdirs();
            Bootstrap.log("envMock: sdcard redirect -> " + to);
        } catch (Throwable t) {
            Bootstrap.log("envMock sdcard failed: " + t);
        }
    }

    // ---- SizeFake（1.x）：内存总量 / statvfs 块数 每用户偏移 ----

    private static void installSize(final DeviceFingerprint fp) {
        try {
            Class<?> am = Class.forName("android.app.ActivityManager");
            for (final Method m : am.getDeclaredMethods()) {
                if (!"getMemoryInfo".equals(m.getName()) || m.getParameterCount() != 1) {
                    continue;
                }
                if (!"android.app.ActivityManager$MemoryInfo".equals(
                        m.getParameterTypes()[0].getName())) {
                    continue;
                }
                RuntimeHook.hook(m, new After() {
                    @Override
                    void after(c.d param) {
                        Object[] args = param.c;
                        if (args != null && args.length == 1 && args[0] != null) {
                            applyMemoryDiff(args[0], fp.memoryDiff);
                        }
                    }
                });
            }
        } catch (Throwable t) {
            Bootstrap.log("envMock memory hook failed: " + t);
        }
        try {
            Class<?> proxy = Class.forName("android.app.IActivityManager$Stub$Proxy");
            for (final Method m : proxy.getDeclaredMethods()) {
                if (!"getMemoryInfo".equals(m.getName())) {
                    continue;
                }
                RuntimeHook.hook(m, new After() {
                    @Override
                    void after(c.d param) {
                        if (param.d != null) {
                            applyMemoryDiff(param.d, fp.memoryDiff);
                        }
                    }
                });
            }
        } catch (Throwable t) {
            Bootstrap.log("envMock memory proxy failed: " + t);
        }
        try {
            Class<?> os = Class.forName("android.system.Os");
            for (final Method m : os.getDeclaredMethods()) {
                if (!"statvfs".equals(m.getName())) {
                    continue;
                }
                RuntimeHook.hook(m, new After() {
                    @Override
                    void after(c.d param) {
                        Object r = param.d;
                        if (r == null) {
                            return;
                        }
                        try {
                            java.lang.reflect.Field f = r.getClass().getField("f_blocks");
                            f.setAccessible(true);
                            long blocks = f.getLong(r);
                            f.setLong(r, blocks + fp.blockDiff);
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
        } catch (Throwable t) {
            Bootstrap.log("envMock statvfs hook failed: " + t);
        }
        // Android 17+ 对 StructStatVfs 字段反射写入不可靠：直接在 StatFs 的 Java 方法上加减 delta
        try {
            Class<?> statFs = Class.forName("android.os.StatFs");
            for (final Method m : statFs.getDeclaredMethods()) {
                final String n = m.getName();
                final boolean blockCount = "getBlockCount".equals(n)
                        || "getAvailableBlocks".equals(n) || "getFreeBlocks".equals(n)
                        || "getBlockCountLong".equals(n) || "getAvailableBlocksLong".equals(n)
                        || "getFreeBlocksLong".equals(n);
                final boolean bytes = "getTotalBytes".equals(n)
                        || "getAvailableBytes".equals(n) || "getFreeBytes".equals(n);
                if (!(blockCount || bytes) || m.getParameterCount() != 0) {
                    continue;
                }
                if (!"long".equals(m.getReturnType().getName())
                        && !"int".equals(m.getReturnType().getName())) {
                    continue;
                }
                RuntimeHook.hook(m, new After() {
                    @Override
                    void after(c.d param) {
                        try {
                            long v = ((Number) param.d).longValue();
                            long nv;
                            if (blockCount) {
                                nv = v + fp.blockDiff;
                            } else {
                                long bs = 4096L;
                                try {
                                    java.lang.reflect.Method bsM = param.b.getClass()
                                            .getMethod("getBlockSizeLong");
                                    bs = ((Number) bsM.invoke(param.b)).longValue();
                                } catch (Throwable ignored) {
                                }
                                nv = v + fp.blockDiff * bs;
                            }
                            if ("int".equals(m.getReturnType().getName())) {
                                param.a((int) nv);
                            } else {
                                param.a(nv);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
        } catch (Throwable t) {
            Bootstrap.log("envMock statfs hook skip: " + t);
        }
    }

    private static void applyMemoryDiff(Object memoryInfo, long diff) {
        try {
            java.lang.reflect.Field f = memoryInfo.getClass().getField("totalMem");
            f.setAccessible(true);
            long total = f.getLong(memoryInfo);
            f.setLong(memoryInfo, total + diff);
        } catch (Throwable ignored) {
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

    // ---- 旧版 LocationFake / TelephonyManagerFake / ISUB：binder 定位、基站信息、SIM 订阅列表 ----

    private static void installLocationBinder(final DeviceFingerprint fp) {
        try {
            Class<?> ilm = Class.forName("android.location.ILocationManager$Stub$Proxy");
            for (final Method m : ilm.getDeclaredMethods()) {
                if (!"android.location.Location".equals(m.getReturnType().getName())) {
                    continue;
                }
                RuntimeHook.hook(m, new Before() {
                    @Override
                    void before(c.d param) {
                        try {
                            android.location.Location loc = new android.location.Location("gps");
                            loc.setLatitude(fp.latitude);
                            loc.setLongitude(fp.longitude);
                            loc.setAccuracy(10f);
                            loc.setTime(System.currentTimeMillis());
                            param.a(loc);
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
        } catch (Throwable t) {
            Bootstrap.log("envMock location binder skip: " + t);
        }
        try {
            Class<?> tp = Class.forName("com.android.internal.telephony.ITelephony$Stub$Proxy");
            for (final Method m : tp.getDeclaredMethods()) {
                String n = m.getName();
                if ("getAllCellInfo".equals(n)) {
                    RuntimeHook.hook(m, new After() {
                        @Override
                        void after(c.d param) {
                            Object r = param.d;
                            if (r instanceof java.util.List) {
                                for (Object ci : (java.util.List<?>) r) {
                                    patchCellInfo(ci, fp);
                                }
                            }
                        }
                    });
                } else if ("getCellLocation".equals(n)) {
                    RuntimeHook.hook(m, new After() {
                        @Override
                        void after(c.d param) {
                            patchCellLocation(param.d, fp);
                        }
                    });
                }
            }
        } catch (Throwable t) {
            Bootstrap.log("envMock cell info skip: " + t);
        }
    }

    private static void patchCellInfo(Object cellInfo, DeviceFingerprint fp) {
        if (cellInfo == null) {
            return;
        }
        try {
            Object identity = null;
            try {
                identity = cellInfo.getClass().getMethod("getCellIdentity").invoke(cellInfo);
            } catch (Throwable ignored) {
            }
            if (identity == null) {
                for (String fname : new String[]{"mCellIdentityGsm", "mCellIdentityLte",
                        "mCellIdentityWcdma", "mCellIdentityCdma", "mCellIdentityNr"}) {
                    try {
                        java.lang.reflect.Field f = cellInfo.getClass().getField(fname);
                        f.setAccessible(true);
                        Object v = f.get(cellInfo);
                        if (v != null) {
                            identity = v;
                            break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (identity == null) {
                return;
            }
            setIntField(identity, "mCid", fp.cid);
            setIntField(identity, "mLac", fp.lac);
            setIntField(identity, "mCi", fp.cid);
            setIntField(identity, "mTac", fp.lac);
        } catch (Throwable ignored) {
        }
    }

    private static void patchCellLocation(Object result, DeviceFingerprint fp) {
        if (result == null) {
            return;
        }
        try {
            if (result instanceof android.os.Bundle) {
                android.os.Bundle b = (android.os.Bundle) result;
                if (b.containsKey("cid")) {
                    b.putInt("cid", fp.cid);
                    b.putInt("lac", fp.lac);
                }
                return;
            }
            setIntField(result, "mCid", fp.cid);
            setIntField(result, "mLac", fp.lac);
        } catch (Throwable ignored) {
        }
    }

    private static void setIntField(Object target, String name, int value) {
        try {
            java.lang.reflect.Field f = target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            f.setInt(target, value);
        } catch (Throwable ignored) {
        }
    }

    private static void setStringField(Object target, String name, String value) {
        try {
            java.lang.reflect.Field f = target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, value);
        } catch (Throwable ignored) {
        }
    }

    private static void installSubscriptionInfo(final DeviceFingerprint fp) {
        try {
            Class<?> isub = Class.forName("com.android.internal.telephony.ISub$Stub$Proxy");
            for (final Method m : isub.getDeclaredMethods()) {
                String n = m.getName();
                if (!("getActiveSubscriptionInfoList".equals(n)
                        || "getActiveSubscriptionInfoForSimSlotIndex".equals(n)
                        || "getActiveSubscriptionInfo".equals(n))) {
                    continue;
                }
                RuntimeHook.hook(m, new After() {
                    @Override
                    void after(c.d param) {
                        Object r = param.d;
                        if (r instanceof java.util.List) {
                            for (Object o : (java.util.List<?>) r) {
                                patchSubscriptionInfo(o, fp);
                            }
                        } else if (r != null) {
                            patchSubscriptionInfo(r, fp);
                        }
                    }
                });
            }
        } catch (Throwable t) {
            Bootstrap.log("envMock subscription info skip: " + t);
        }
    }

    private static void patchSubscriptionInfo(Object info, DeviceFingerprint fp) {
        if (info == null || !"android.telephony.SubscriptionInfo".equals(info.getClass().getName())) {
            return;
        }
        setStringField(info, "mIccId", fp.iccid);
        setStringField(info, "mNumber", fp.line1Number);
        setStringField(info, "mSubscriberId", fp.subscriberId);
        setStringField(info, "mImsi", fp.subscriberId);
    }

    // ---- 旧版 MSAFake / OpenID：OAID、广告 ID（厂商 SDK 入口） ----

    private static void installOaidSdks(final DeviceFingerprint fp) {
        hookStaticReturn("com.vivo.deviceidentifiers.IdentifierManager", "getOAID", fp.oaid);
        hookStaticReturn("com.heytap.openid.sdk.OpenIDSDK", "getOaid", fp.oaid);
        hookStaticReturn("com.bun.miitmdid.core.MdidSdk", "getOaid", fp.oaid);
        try {
            Class<?> c = Class.forName("com.huawei.hms.ads.identifier.AdvertisingIdClient");
            for (final Method m : c.getDeclaredMethods()) {
                if (!"getAdvertisingIdInfo".equals(m.getName())) {
                    continue;
                }
                RuntimeHook.hook(m, new After() {
                    @Override
                    void after(c.d param) {
                        Object info = param.d;
                        if (info == null) {
                            return;
                        }
                        setStringField(info, "advertisingId", fp.advertisingId);
                    }
                });
            }
        } catch (Throwable ignored) {
        }
        Bootstrap.log("envMock: oaid/adid sdk hooks attempted");
    }

    private static void hookStaticReturn(String className, String methodName, final String value) {
        try {
            Class<?> c = Class.forName(className);
            for (final Method m : c.getDeclaredMethods()) {
                if (!methodName.equals(m.getName()) || !String.class.equals(m.getReturnType())) {
                    continue;
                }
                RuntimeHook.hook(m, new Before() {
                    @Override
                    void before(c.d param) {
                        param.a(value);
                    }
                });
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 参考开源 LSPosed 设备伪装模块（DeviceSpoofLab-Hooks / AndroidFaker）补齐的表面：
     * 蓝牙 MAC/名称、NetworkInterface.getHardwareAddress、Wi-Fi 扫描结果、安装来源。
     */
    private static void installMoreSpoofs(final DeviceFingerprint fp) {
        try {
            Class<?> ba = Class.forName("android.bluetooth.BluetoothAdapter");
            for (final Method m : ba.getDeclaredMethods()) {
                if ("getAddress".equals(m.getName()) && String.class.equals(m.getReturnType())) {
                    RuntimeHook.hook(m, new Before() {
                        @Override
                        void before(c.d param) {
                            param.a(fp.mac);
                        }
                    });
                } else if ("getName".equals(m.getName())
                        && String.class.equals(m.getReturnType())) {
                    RuntimeHook.hook(m, new Before() {
                        @Override
                        void before(c.d param) {
                            param.a(fp.profile()[2]);
                        }
                    });
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> ni = Class.forName("java.net.NetworkInterface");
            Method m = ni.getMethod("getHardwareAddress");
            // before 直接给结果：部分 ROM/模拟器上原方法会因读不到 /sys 抛异常（我们拿不到 after）
            RuntimeHook.hook(m, new Before() {
                @Override
                void before(c.d param) {
                    Object self = param.b;
                    String name = "";
                    try {
                        name = (String) self.getClass().getMethod("getName").invoke(self);
                    } catch (Throwable ignored) {
                    }
                    if (name == null || "lo".equals(name)) {
                        param.a(null);
                        return;
                    }
                    if (name.startsWith("wlan") || name.startsWith("wifi")
                            || name.startsWith("bt") || name.startsWith("bnep")) {
                        param.a(macBytes(fp.mac));
                    } else {
                        param.a(new byte[]{0, 0, 0, 0, 0, 0});
                    }
                }
            });
        } catch (Throwable ignored) {
        }
        try {
            Class<?> wm = Class.forName("android.net.wifi.WifiManager");
            for (final Method m : wm.getDeclaredMethods()) {
                if (!"getScanResults".equals(m.getName())) {
                    continue;
                }
                // before 短路：避免无定位权限时原方法先抛 SecurityException
                RuntimeHook.hook(m, new Before() {
                    @Override
                    void before(c.d param) {
                        param.a(java.util.Collections.emptyList());
                    }
                });
            }
        } catch (Throwable ignored) {
        }
        // 安装来源伪装成 Play 商店（仅本 app）
        try {
            Class<?> apm = Class.forName("android.app.ApplicationPackageManager");
            for (final Method m : apm.getDeclaredMethods()) {
                if ("getInstallerPackageName".equals(m.getName()) && m.getParameterCount() == 1
                        && String.class.equals(m.getParameterTypes()[0])) {
                    RuntimeHook.hook(m, new Before() {
                        @Override
                        void before(c.d param) {
                            if (param.c != null && param.c.length == 1
                                    && sPkg.equals(param.c[0])) {
                                param.a("com.android.vending");
                            }
                        }
                    });
                } else if ("getInstallSourceInfo".equals(m.getName())
                        && m.getParameterCount() == 1
                        && String.class.equals(m.getParameterTypes()[0])) {
                    RuntimeHook.hook(m, new After() {
                        @Override
                        void after(c.d param) {
                            if (param.d != null && param.c != null
                                    && sPkg.equals(param.c[0])) {
                                sInstallSources.add(param.d);
                            }
                        }
                    });
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> info = Class.forName("android.content.pm.InstallSourceInfo");
            for (final Method m : info.getDeclaredMethods()) {
                final String n = m.getName();
                if (("getInstallingPackageName".equals(n)
                        || "getUpdateOwnerPackageName".equals(n))
                        && String.class.equals(m.getReturnType())) {
                    RuntimeHook.hook(m, new Before() {
                        @Override
                        void before(c.d param) {
                            if (sInstallSources.contains(param.b)) {
                                param.a("com.android.vending");
                            }
                        }
                    });
                } else if ("getPackageSource".equals(n)
                        && int.class.equals(m.getReturnType())) {
                    RuntimeHook.hook(m, new Before() {
                        @Override
                        void before(c.d param) {
                            if (sInstallSources.contains(param.b)) {
                                param.a(1);
                            }
                        }
                    });
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static byte[] macBytes(String mac) {
        try {
            String[] p = mac.split(":");
            byte[] out = new byte[p.length];
            for (int i = 0; i < p.length; i++) {
                out[i] = (byte) Integer.parseInt(p[i], 16);
            }
            return out;
        } catch (Throwable t) {
            return new byte[]{2, 0, 0, 0, 0, 1};
        }
    }
}
