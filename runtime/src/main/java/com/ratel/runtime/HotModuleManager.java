package com.ratel.runtime;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 云端热发（1.x HotModuleManager 的 2.0 版）：从配置地址拉取模块清单，
 * 把 APK 下载到 {@code files/ratel/hot/modules/}，下次启动由 {@link ModuleLoader} 加载。
 *
 * <p>配置（project.yaml hotModule.url → ratel-config.json hotModuleUrl）为空即关闭。
 * 配置格式沿用 1.x：{@code {"status":0,"data":[{"fileHash","ossUrl","enable",...}]}}；
 * {@code enable=false} 的条目跳过，已存在同名文件不重复下载。</p>
 *
 * <p>刷新在主进程启动时异步执行（下一次启动生效——避免运行中换 dex 导致的类身份问题）。</p>
 */
final class HotModuleManager {

    private static String sPkg;
    private static String sUrl;
    private static boolean sRefreshStarted = false;

    private HotModuleManager() {
    }

    static void init(String pkg, RuntimeConfig cfg, String processName) {
        sPkg = pkg;
        sUrl = cfg.getString("hotModuleUrl", "");
        if (sUrl == null || sUrl.trim().isEmpty()) {
            return;
        }
        if (!Boolean.parseBoolean(VirtualEnvRuntime.getState("hotModuleEnabled", "true"))) {
            Bootstrap.log("hotModule: disabled by state");
            return;
        }
        Bootstrap.log("hotModule: url=" + sUrl);
        boolean mainProcess = processName == null || processName.equals(pkg);
        if (mainProcess) {
            startRefresh();
        }
    }

    /** 热发是否启用（配置了 url 且未被开关关闭）。 */
    static boolean isEnabled() {
        return sUrl != null && !sUrl.trim().isEmpty()
                && Boolean.parseBoolean(VirtualEnvRuntime.getState("hotModuleEnabled", "true"));
    }

    /** 本机已落盘的热发模块（供 ModuleLoader 加载，按文件名排序）。 */
    static List<File> localModules(String pkg) {
        File dir = new File(moduleDir(pkg));
        File[] files = dir.listFiles();
        List<File> out = new ArrayList<>();
        if (files != null) {
            for (File f : files) {
                if (f.isFile() && f.getName().endsWith(".apk")) {
                    out.add(f);
                }
            }
        }
        Collections.sort(out, new java.util.Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());
            }
        });
        return out;
    }

    private static String moduleDir(String pkg) {
        return "/data/data/" + pkg + "/files/ratel/hot/modules";
    }

    private static void startRefresh() {
        if (sRefreshStarted) {
            return;
        }
        sRefreshStarted = true;
        // 启动即刷新一次，之后每 10 分钟刷新（对齐 1.x HotModuleManager 定时器）
        java.util.Timer timer = new java.util.Timer("ratel-hot-module", true);
        timer.scheduleAtFixedRate(new java.util.TimerTask() {
            @Override
            public void run() {
                try {
                    refresh(sPkg, sUrl);
                } catch (Throwable t) {
                    Bootstrap.log("hotModule: refresh failed: " + t);
                }
            }
        }, 0, 10 * 60 * 1000L);
    }

    static void refresh(String pkg, String url) {
        try {
            String text = new String(httpGetBytes(url), "UTF-8");
            JSONObject root = new JSONObject(text);
            if (root.optInt("status", 0) != 0) {
                Bootstrap.log("hotModule: bad config status");
                return;
            }
            JSONArray data = root.optJSONArray("data");
            if (data == null) {
                return;
            }
            File dir = new File(moduleDir(pkg));
            if (!dir.isDirectory() && !dir.mkdirs()) {
                Bootstrap.log("hotModule: cannot create dir " + dir);
                return;
            }
            for (int i = 0; i < data.length(); i++) {
                JSONObject item = data.optJSONObject(i);
                if (item == null || !item.optBoolean("enable", true)) {
                    continue;
                }
                String apkUrl = item.optString("ossUrl", "");
                if (apkUrl.isEmpty()) {
                    continue;
                }
                String name = fileName(item, apkUrl, i);
                File dest = new File(dir, name);
                if (dest.isFile() && dest.length() > 0) {
                    continue;
                }
                try {
                    byte[] apk = httpGetBytes(apkUrl);
                    File tmp = new File(dir, name + ".tmp");
                    try (FileOutputStream fo = new FileOutputStream(tmp)) {
                        fo.write(apk);
                    }
                    if (!tmp.renameTo(dest)) {
                        //noinspection ResultOfMethodCallIgnored
                        dest.delete();
                        tmp.renameTo(dest);
                    }
                    if (!validate(dest)) {
                        //noinspection ResultOfMethodCallIgnored
                        dest.delete();
                        Bootstrap.log("hotModule: invalid module " + name);
                        continue;
                    }
                    // Android 10+ 拒载可写 dex/apk
                    dest.setReadOnly();
                    Bootstrap.log("hotModule: downloaded " + name + " (" + apk.length + "B)");
                } catch (Throwable t) {
                    Bootstrap.log("hotModule: download failed " + apkUrl + " -> " + t);
                }
            }
        } catch (Throwable t) {
            Bootstrap.log("hotModule: refresh error: " + t);
        }
    }

    private static String fileName(JSONObject item, String url, int index) {
        String base = url;
        int q = base.indexOf('?');
        if (q >= 0) {
            base = base.substring(0, q);
        }
        int slash = base.lastIndexOf('/');
        if (slash >= 0) {
            base = base.substring(slash + 1);
        }
        if (base.endsWith(".apk") && base.length() > 4) {
            return base;
        }
        String hash = item.optString("fileHash", "");
        if (!hash.isEmpty()) {
            return hash + ".apk";
        }
        return "hot_" + index + ".apk";
    }

    private static boolean validate(File f) {
        try (ZipFile zip = RatelZip.open(f)) {
            return zip.getEntry("assets/xposed_init") != null
                    || zip.getEntry("assets/native_init") != null;
        } catch (Throwable t) {
            return false;
        }
    }

    private static byte[] httpGetBytes(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(20000);
        c.setRequestMethod("GET");
        try {
            int code = c.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new java.io.IOException("HTTP " + code);
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                }
            }
            return bos.toByteArray();
        } finally {
            c.disconnect();
        }
    }
}
