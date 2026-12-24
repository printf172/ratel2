package com.ratel.runtime;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Properties;
import java.util.Random;

/**
 * 设备指纹（1.x FingerPrintModel 的精简实现）：每用户一套稳定的假设备号。
 *
 * <p>生成规则：随机生成符合格式的值（IMEI 通过 Luhn 校验、android_id 16 位 hex、
 * MAC 02:xx:xx:xx:xx:xx、IMSI/ICCID/手机号按常见格式）。MULTI 模式按用户持久化到
 * {@code <userDir>/fake/fingerprint.properties}；START_UP 每次启动重新生成（不持久化）。</p>
 */
final class DeviceFingerprint {

    String imei;
    String imei2;
    String meid;
    String meid2;
    String serial;
    String androidId;
    String mac;
    String subscriberId;
    String iccid;
    String line1Number;
    String ssid;
    String bssid;
    double latitude;
    double longitude;
    String mediaDrmDeviceId;
    long elapsedRealtimeDiff;
    long installTimeOffset;
    String bootId;
    long memoryDiff;
    long blockDiff;
    int buildProfile;
    String advertisingId;
    String oaid;
    int cid;
    int lac;
    String mccMnc;
    String carrierName;

    /** 运营商画像表（mccmnc, 名称），每用户随机选一套。 */
    static final String[][] CARRIERS = {
            {"46000", "CHINA MOBILE"}, {"46001", "CHINA UNICOM"},
            {"46003", "CHINA TELECOM"}, {"46004", "CHINA MOBILE"},
            {"46005", "CHINA TELECOM"}, {"46006", "CHINA UNICOM"},
            {"46002", "CHINA MOBILE"}, {"46007", "CHINA MOBILE"},
            {"46008", "CHINA MOBILE"}, {"46009", "CHINA UNICOM"},
            {"46011", "CHINA TELECOM"},
    };

    /**
     * 机型画像表（每列：brand, manufacturer, model, device, product, board, hardware,
     * buildId, display, bootloader, fingerprint）。Build 静态字段、ro.* 系统属性、
     * /system/build.prop 文件三处共用同一份，保证进制一致、设备画像自洽。
     */
    static final String[][] BUILD_PROFILES = {
            {"google", "Google", "Pixel 6", "oriole", "oriole", "oriole", "oriole",
                    "SD1A.210817.036", "SD1A.210817.036", "oriole-0.1-5937458",
                    "google/oriole/oriole:12/SD1A.210817.036/7805805:user/release-keys"},
            {"google", "Google", "Pixel 7", "panther", "panther", "panther", "panther",
                    "TQ3A.230805.001", "TQ3A.230805.001", "panther-1.0-9123456",
                    "google/panther/panther:13/TQ3A.230805.001/10316531:user/release-keys"},
            {"samsung", "samsung", "SM-S908B", "b0s", "b0sxxx", "b0s", "exynos2200",
                    "TP1A.220624.014", "TP1A.220624.014", "b0s-0.1-1234567",
                    "samsung/b0sxxx/b0s:12/TP1A.220624.014/S908BXXU2AVF2:user/release-keys"},
            {"Xiaomi", "Xiaomi", "2201123C", "cupid", "cupid", "cupid", "qcom",
                    "SKQ1.220106.001", "SKQ1.220106.001", "cupid-1.0-1234567",
                    "Xiaomi/cupid/cupid:12/SKQ1.220106.001/V13.0.12.0.SLCCNXM:user/release-keys"},
            {"HUAWEI", "HUAWEI", "NOH-AN00", "NOH-AN00", "NOH-AN00", "NOH-AN00", "kirin9000",
                    "HUAWEINOH-AN00", "10.0.0.185(C00E185R4P4)", "unknown",
                    "HUAWEI/NOH-AN00/NOH-AN00:10/HUAWEINOH-AN00/10.0.0.185C00:user/release-keys"},
            {"OPPO", "OPPO", "PDEM30", "OP49A1", "PDEM30", "OP49A1", "qcom",
                    "SP1A.210812.016", "SP1A.210812.016", "unknown",
                    "OPPO/PDEM30/OP49A1:12/SP1A.210812.016/1660000000:user/release-keys"},
            {"vivo", "vivo", "V2148A", "V2148A", "V2148A", "vivo", "qcom",
                    "SP1A.210812.016", "SP1A.210812.016", "unknown",
                    "vivo/V2148A/V2148A:12/SP1A.210812.016/1660000000:user/release-keys"},
            {"OnePlus", "OnePlus", "LE2120", "OnePlus9Pro", "OnePlus9Pro", "kona", "qcom",
                    "RKQ1.211119.001", "RKQ1.211119.001", "unknown",
                    "OnePlus/OnePlus9Pro/OnePlus9Pro:12/RKQ1.211119.001/1660000000:user/release-keys"},
    };

    /** 当前画像：brand, manufacturer, model, device, product, board, hardware, buildId, display, bootloader, fingerprint。 */
    String[] profile() {
        return BUILD_PROFILES[Math.abs(buildProfile) % BUILD_PROFILES.length];
    }

    private DeviceFingerprint() {
    }

    /** 读取已持久化的指纹；不存在则生成（persist=true 时写盘）。 */
    static DeviceFingerprint loadOrCreate(File file, boolean persist) {
        if (persist && file != null && file.isFile()) {
            DeviceFingerprint fp = load(file);
            if (fp != null) {
                // 老版本持久化文件缺新字段时，回填并落盘（避免每次启动抖动值变化）
                save(file, fp);
                return fp;
            }
        }
        DeviceFingerprint fp = generate();
        if (persist && file != null) {
            save(file, fp);
        }
        return fp;
    }

    private static DeviceFingerprint load(File file) {
        Properties p = new Properties();
        try (FileInputStream in = new FileInputStream(file)) {
            p.load(in);
        } catch (Throwable t) {
            return null;
        }
        DeviceFingerprint fp = new DeviceFingerprint();
        fp.imei = p.getProperty("imei");
        fp.imei2 = p.getProperty("imei2");
        fp.meid = p.getProperty("meid");
        fp.meid2 = p.getProperty("meid2");
        fp.serial = p.getProperty("serial");
        fp.androidId = p.getProperty("androidId");
        fp.mac = p.getProperty("mac");
        fp.subscriberId = p.getProperty("subscriberId");
        fp.iccid = p.getProperty("iccid");
        fp.line1Number = p.getProperty("line1Number");
        fp.ssid = p.getProperty("ssid");
        fp.bssid = p.getProperty("bssid");
        fp.latitude = parseDouble(p.getProperty("latitude"));
        fp.longitude = parseDouble(p.getProperty("longitude"));
        fp.mediaDrmDeviceId = p.getProperty("mediaDrmDeviceId");
        // 兼容老持久化文件（缺字段时用 androidId 派生稳定回退值）
        String elapsedStr = p.getProperty("elapsedRealtimeDiff");
        fp.elapsedRealtimeDiff = elapsedStr == null
                ? Math.abs(fp.androidId.hashCode() / 7) % 60000 : parseLong(elapsedStr);
        String installStr = p.getProperty("installTimeOffset");
        fp.installTimeOffset = installStr == null
                ? Math.abs(fp.androidId.hashCode()) % 120000 : parseLong(installStr);
        fp.bootId = p.getProperty("bootId");
        if (fp.bootId == null) {
            fp.bootId = java.util.UUID.randomUUID().toString();
        }
        String memStr = p.getProperty("memoryDiff");
        fp.memoryDiff = memStr == null
                ? (Math.abs(fp.androidId.hashCode()) % 500_000_000L) - 250_000_000L : parseLong(memStr);
        String blkStr = p.getProperty("blockDiff");
        fp.blockDiff = blkStr == null
                ? (Math.abs(fp.androidId.hashCode() / 11) % 2048) - 1024 : parseLong(blkStr);
        String profStr = p.getProperty("buildProfile");
        fp.buildProfile = profStr == null
                ? Math.abs(fp.androidId.hashCode()) % BUILD_PROFILES.length : (int) parseLong(profStr);
        fp.advertisingId = p.getProperty("advertisingId");
        if (fp.advertisingId == null) {
            fp.advertisingId = java.util.UUID.nameUUIDFromBytes(
                    ("adid:" + fp.androidId).getBytes()).toString();
        }
        fp.oaid = p.getProperty("oaid");
        if (fp.oaid == null) {
            fp.oaid = java.util.UUID.nameUUIDFromBytes(
                    ("oaid:" + fp.androidId).getBytes()).toString();
        }
        String cidStr = p.getProperty("cid");
        fp.cid = cidStr == null
                ? 10000 + Math.abs(fp.androidId.hashCode()) % 50000 : (int) parseLong(cidStr);
        String lacStr = p.getProperty("lac");
        fp.lac = lacStr == null
                ? 1 + Math.abs(fp.androidId.hashCode() / 13) % 60000 : (int) parseLong(lacStr);
        String carrier = p.getProperty("mccMnc");
        if (carrier == null || carrier.trim().isEmpty()) {
            int idx = Math.abs(fp.androidId.hashCode()) % CARRIERS.length;
            fp.mccMnc = CARRIERS[idx][0];
            fp.carrierName = CARRIERS[idx][1];
        } else {
            fp.mccMnc = carrier;
            fp.carrierName = p.getProperty("carrierName", "CHINA MOBILE");
        }
        if (fp.imei == null || fp.serial == null || fp.androidId == null) {
            return null;
        }
        return fp;
    }

    private static void save(File file, DeviceFingerprint fp) {
        try {
            File dir = file.getParentFile();
            if (dir != null && !dir.isDirectory()) {
                dir.mkdirs();
            }
            Properties p = new Properties();
            p.setProperty("imei", fp.imei);
            p.setProperty("imei2", fp.imei2);
            p.setProperty("meid", fp.meid);
            p.setProperty("meid2", fp.meid2);
            p.setProperty("serial", fp.serial);
            p.setProperty("androidId", fp.androidId);
            p.setProperty("mac", fp.mac);
            p.setProperty("subscriberId", fp.subscriberId);
            p.setProperty("iccid", fp.iccid);
            p.setProperty("line1Number", fp.line1Number);
            p.setProperty("ssid", fp.ssid);
            p.setProperty("bssid", fp.bssid);
            p.setProperty("latitude", String.valueOf(fp.latitude));
            p.setProperty("longitude", String.valueOf(fp.longitude));
            p.setProperty("mediaDrmDeviceId", fp.mediaDrmDeviceId);
            p.setProperty("elapsedRealtimeDiff", String.valueOf(fp.elapsedRealtimeDiff));
            p.setProperty("installTimeOffset", String.valueOf(fp.installTimeOffset));
            p.setProperty("bootId", fp.bootId);
            p.setProperty("memoryDiff", String.valueOf(fp.memoryDiff));
            p.setProperty("blockDiff", String.valueOf(fp.blockDiff));
            p.setProperty("buildProfile", String.valueOf(fp.buildProfile));
            p.setProperty("advertisingId", fp.advertisingId);
            p.setProperty("oaid", fp.oaid);
            p.setProperty("cid", String.valueOf(fp.cid));
            p.setProperty("lac", String.valueOf(fp.lac));
            p.setProperty("mccMnc", fp.mccMnc);
            p.setProperty("carrierName", fp.carrierName);
            try (FileOutputStream out = new FileOutputStream(file)) {
                p.store(out, "ratel device fingerprint");
            }
        } catch (Throwable t) {
            Bootstrap.log("fingerprint save failed: " + t);
        }
    }

    private static DeviceFingerprint generate() {
        Random r = new Random();
        DeviceFingerprint fp = new DeviceFingerprint();
        fp.imei = imei(r);
        fp.imei2 = imei(r);
        fp.meid = hex(r, 14);
        fp.meid2 = hex(r, 14);
        fp.serial = alnum(r, 12);
        fp.androidId = hex(r, 16).toLowerCase();
        fp.mac = mac(r);
        fp.subscriberId = "460" + digits(r, 12);
        fp.iccid = "8986" + digits(r, 16);
        fp.line1Number = "1" + digits(r, 10);
        fp.ssid = "AndroidAP_" + alnum(r, 6).toUpperCase();
        fp.bssid = mac(r);
        fp.latitude = 22.0 + r.nextDouble() * 10.0;
        fp.longitude = 108.0 + r.nextDouble() * 12.0;
        fp.mediaDrmDeviceId = hex(r, 64).toLowerCase();
        // SystemClock.elapsedRealtime 抖动（0~60s），对齐 1.x TimeFake
        fp.elapsedRealtimeDiff = r.nextInt(60000);
        // 安装时间偏移（0~120s），对齐 1.x TimeFake.fakeInstallTime
        fp.installTimeOffset = r.nextInt(120000);
        fp.bootId = java.util.UUID.randomUUID().toString();
        fp.memoryDiff = (long) (r.nextInt(500_000_000) - 250_000_000);
        fp.blockDiff = r.nextInt(2048) - 1024;
        fp.buildProfile = r.nextInt(BUILD_PROFILES.length);
        fp.advertisingId = java.util.UUID.randomUUID().toString();
        fp.oaid = java.util.UUID.randomUUID().toString();
        fp.cid = 10000 + r.nextInt(50000);
        fp.lac = 1 + r.nextInt(60000);
        int ci = r.nextInt(CARRIERS.length);
        fp.mccMnc = CARRIERS[ci][0];
        fp.carrierName = CARRIERS[ci][1];
        return fp;
    }

    private static long parseLong(String s) {
        try {
            return s == null ? 0 : Long.parseLong(s);
        } catch (Throwable t) {
            return 0;
        }
    }

    private static double parseDouble(String s) {
        try {
            return s == null ? 0 : Double.parseDouble(s);
        } catch (Throwable t) {
            return 0;
        }
    }

    // ---- 生成器 ----

    private static String imei(Random r) {
        // TAC(8) + serial(6) + Luhn 校验位(1) = 15 位
        String prefix = "35" + digits(r, 6) + digits(r, 6);
        return prefix + luhn(prefix);
    }

    private static char luhn(String digits) {
        int sum = 0;
        for (int i = 0; i < digits.length(); i++) {
            int d = digits.charAt(i) - '0';
            if (i % 2 == 1) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
        }
        return (char) ('0' + ((10 - (sum % 10)) % 10));
    }

    private static String digits(Random r, int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) {
            sb.append((char) ('0' + r.nextInt(10)));
        }
        return sb.toString();
    }

    private static String hex(Random r, int n) {
        String hexChars = "0123456789ABCDEF";
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) {
            sb.append(hexChars.charAt(r.nextInt(16)));
        }
        return sb.toString();
    }

    private static String alnum(Random r, int n) {
        String chars = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) {
            sb.append(chars.charAt(r.nextInt(chars.length())));
        }
        return sb.toString();
    }

    private static String mac(Random r) {
        StringBuilder sb = new StringBuilder("02");
        for (int i = 1; i < 6; i++) {
            sb.append(':').append(hex(r, 2).toLowerCase());
        }
        return sb.toString();
    }
}
