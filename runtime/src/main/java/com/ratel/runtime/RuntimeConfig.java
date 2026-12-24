package com.ratel.runtime;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 构建期运行时配置（assets/ratel/ratel-config.json，只读）。
 *
 * <p>字段：scheme / nativeHook / devPackage / originCerts / virtualEnvModel。
 * 运行时可变状态（一机多号当前用户等）不在这里，见 {@link VirtualEnvRuntime}。</p>
 */
final class RuntimeConfig {

    private final JSONObject json;

    private RuntimeConfig(JSONObject json) {
        this.json = json == null ? new JSONObject() : json;
    }

    static RuntimeConfig read(String apkPath) {
        String text = readConfigText(apkPath);
        if (text == null) {
            return new RuntimeConfig(null);
        }
        try {
            return new RuntimeConfig(new JSONObject(text));
        } catch (Throwable t) {
            Bootstrap.log("runtime config parse failed: " + t);
            return new RuntimeConfig(null);
        }
    }

    /** 从 apk 读配置原文（走 RatelZip：crcBypass 场景豁免重定向）。 */
    static String readConfigText(String apkPath) {
        try (ZipFile zip = RatelZip.open(apkPath)) {
            ZipEntry entry = zip.getEntry("assets/ratel/ratel-config.json");
            if (entry == null) {
                return null;
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (InputStream in = zip.getInputStream(entry)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                }
            }
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }

    String getString(String key, String def) {
        try {
            if (!json.has(key) || json.isNull(key)) {
                return def;
            }
            String v = json.optString(key, def);
            return v == null || v.isEmpty() ? def : v;
        } catch (Throwable t) {
            return def;
        }
    }

    boolean getBoolean(String key, boolean def) {
        try {
            if (!json.has(key) || json.isNull(key)) {
                return def;
            }
            return json.optBoolean(key, def);
        } catch (Throwable t) {
            return def;
        }
    }
}
