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

    private EnvMock() {
    }

    static void init(String pkg) {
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
            installTelephony(fp);
            installSettings(fp);
            installBuild(fp);
            installSystemProperties(fp);
            installWifi(fp);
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
}
