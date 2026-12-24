package com.ratel.runtime;

import com.ratel.api.j;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Properties;
import java.util.Set;

/**
 * 虚拟环境 / 一机多号（ratel 1.x 能力在 2.0 上的重建）。
 *
 * <p>模型（对齐 1.x VirtualEnv.VirtualEnvModel）：</p>
 * <ul>
 *   <li>DISABLE：关闭</li>
 *   <li>START_UP：每次启动清空 app 数据（未登录数据抓取场景）</li>
 *   <li>MULTI：一机多号——按 userId 隔离数据目录，切换用户后重启进程生效</li>
 *   <li>INSTALL：暂按 DISABLE 处理（设备指纹切换属 envmock 阶段）</li>
 * </ul>
 *
 * <p>MULTI 的数据隔离做法：libc 层把
 * /data/user/0/&lt;pkg&gt;/、/data/data/&lt;pkg&gt;/、/data/user_de/0/&lt;pkg&gt;/
 * 前缀重定向到 /data/data/&lt;pkg&gt;/files/ratel/users/&lt;userId&gt;/{data,de}/；
 * Java 侧路径不变。/data/data/&lt;pkg&gt;/files/ratel/ 与 lib/ 为白名单，不重定向
 * （runtime 自身产物 + 模块加载不受影响）。</p>
 *
 * <p>可变状态存 /data/data/&lt;pkg&gt;/files/ratel/state.properties（白名单内）：
 * virtualEnvModel（可选覆盖构建期默认）/ currentUser / users / disableApiSwitch。</p>
 */
final class VirtualEnvRuntime implements j {

    static final String MODEL_DISABLE = "DISABLE";
    static final String MODEL_START_UP = "START_UP";
    static final String MODEL_INSTALL = "INSTALL";
    static final String MODEL_MULTI = "MULTI";

    private static final String KEY_MODEL = "virtualEnvModel";
    private static final String KEY_CURRENT = "currentUser";
    private static final String KEY_USERS = "users";
    private static final String KEY_DISABLE_API_SWITCH = "disableApiSwitch";
    private static final String DEFAULT_USER = "default_0";

    private static String pkg;
    private static String model = MODEL_DISABLE;
    private static String currentUser;
    private static final Set<String> users = new LinkedHashSet<>();
    private static File stateFile;
    /** 完整状态（含 manager/控制通道写入的扩展键，如 hotModuleEnabled）。 */
    private static Properties sState = new Properties();
    private static boolean modelExplicit = false;
    private static boolean disableApiSwitch = false;
    private static boolean started = false;

    VirtualEnvRuntime() {
    }

    /**
     * 运行时入口（Bootstrap 调用，早于任何 app 代码）。
     *
     * @param processName 当前进程名（START_UP 仅在主进程清数据）
     */
    static void init(String packageName, RuntimeConfig cfg, String processName, String apkPath) {
        pkg = packageName;
        File ratelDir = new File("/data/data/" + pkg + "/files/ratel");
        ratelDir.mkdirs();
        stateFile = new File(ratelDir, "state.properties");

        Properties state = loadState();
        sState = state;
        String stateModel = state.getProperty(KEY_MODEL);
        modelExplicit = stateModel != null && !stateModel.trim().isEmpty();
        model = normalizeModel(modelExplicit ? stateModel : cfg.getString(KEY_MODEL, MODEL_DISABLE));
        disableApiSwitch = Boolean.parseBoolean(state.getProperty(KEY_DISABLE_API_SWITCH, "false"));

        users.clear();
        users.addAll(parseUsers(state.getProperty(KEY_USERS)));

        if (MODEL_MULTI.equals(model)) {
            String u = sanitize(state.getProperty(KEY_CURRENT));
            if (u.isEmpty()) {
                u = DEFAULT_USER;
            }
            currentUser = u;
            users.add(u);
            saveState();
            installMultiRedirects();
        } else if (MODEL_START_UP.equals(model)) {
            boolean mainProcess = processName == null || processName.equals(packageName);
            if (mainProcess) {
                clearDataExceptRatel();
            }
        } else if (MODEL_INSTALL.equals(model)) {
            // INSTALL：设备指纹跨启动稳定，检测到重装（apk mtime 变化）时清数据 + 重置指纹
            boolean mainProcess = processName == null || processName.equals(packageName);
            if (mainProcess && apkPath != null) {
                long apkTime = new File(apkPath).lastModified();
                String prev = state.getProperty("installId");
                if (prev == null) {
                    state.setProperty("installId", String.valueOf(apkTime));
                    saveState();
                } else if (!prev.equals(String.valueOf(apkTime))) {
                    state.setProperty("installId", String.valueOf(apkTime));
                    saveState();
                    clearDataExceptRatel();
                    deleteRecursively(new File("/data/data/" + pkg + "/files/ratel/fake/install"));
                    Bootstrap.log("virtualEnv: INSTALL 检测到重装，已清数据并重置指纹");
                }
            }
        }

        started = true;
        Bootstrap.log("virtualEnv: model=" + model
                + (currentUser != null ? " user=" + currentUser : ""));
    }

    // ---- 配置归一化 ----

    private static String normalizeModel(String raw) {
        if (raw == null) {
            return MODEL_DISABLE;
        }
        String v = raw.trim().toUpperCase();
        if (MODEL_START_UP.equals(v) || MODEL_MULTI.equals(v) || MODEL_INSTALL.equals(v)) {
            return v;
        }
        return MODEL_DISABLE;
    }

    private static String sanitize(String userId) {
        if (userId == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (char c : userId.toCharArray()) {
            if (Character.isJavaIdentifierPart(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    // ---- 状态读写 ----

    private static Properties loadState() {
        Properties p = new Properties();
        if (stateFile != null && stateFile.isFile()) {
            try (FileInputStream in = new FileInputStream(stateFile)) {
                p.load(in);
            } catch (Throwable t) {
                Bootstrap.log("state load failed: " + t);
            }
        }
        return p;
    }

    private static synchronized void saveState() {
        if (stateFile == null) {
            return;
        }
        Properties p = sState;
        if (modelExplicit) {
            p.setProperty(KEY_MODEL, model);
        } else {
            p.remove(KEY_MODEL);
        }
        if (currentUser != null) {
            p.setProperty(KEY_CURRENT, currentUser);
        } else {
            p.remove(KEY_CURRENT);
        }
        p.setProperty(KEY_USERS, join(users));
        p.setProperty(KEY_DISABLE_API_SWITCH, String.valueOf(disableApiSwitch));
        try (FileOutputStream out = new FileOutputStream(stateFile)) {
            p.store(out, "ratel virtual env state");
        } catch (Throwable t) {
            Bootstrap.log("state save failed: " + t);
        }
    }

    // ---- 扩展状态（manager / 控制通道使用） ----

    static String getState(String key, String def) {
        String v = sState.getProperty(key);
        return v == null ? def : v;
    }

    static void setState(String key, String value) {
        if (value == null) {
            sState.remove(key);
        } else {
            sState.setProperty(key, value);
        }
        saveState();
    }

    static boolean isDisableApiSwitch() {
        return disableApiSwitch;
    }

    static void setDisableApiSwitch(boolean disable) {
        disableApiSwitch = disable;
        saveState();
    }

    /** manager/控制通道切换模型（写 state，重启后生效）。 */
    static boolean setModelOverride(String raw) {
        if (raw == null) {
            return false;
        }
        String v = raw.trim().toUpperCase();
        if (!MODEL_DISABLE.equals(v) && !MODEL_START_UP.equals(v)
                && !MODEL_INSTALL.equals(v) && !MODEL_MULTI.equals(v)) {
            return false;
        }
        modelExplicit = true;
        model = v;
        saveState();
        return true;
    }

    /** manager/控制通道：杀当前进程（重启后生效的操作配合使用）。 */
    static void killSelfNow() {
        killSelf();
    }

    private static Set<String> parseUsers(String s) {
        Set<String> set = new LinkedHashSet<>();
        if (s == null || s.isEmpty()) {
            return set;
        }
        for (String item : s.split(",")) {
            String u = sanitize(item.trim());
            if (!u.isEmpty()) {
                set.add(u);
            }
        }
        return set;
    }

    private static String join(Set<String> set) {
        StringBuilder sb = new StringBuilder();
        for (String u : set) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(u);
        }
        return sb.toString();
    }

    // ---- MULTI：数据隔离 ----

    private static void installMultiRedirects() {
        File userBase = new File("/data/data/" + pkg + "/files/ratel/users/" + currentUser);
        File dataDir = new File(userBase, "data");
        File deDir = new File(userBase, "de");
        dataDir.mkdirs();
        deDir.mkdirs();

        // 白名单必须先于重定向注册：runtime 自身读 files/ratel 下的产物不能被重定向，
        // lib/ 保留原位（与 1.x 白名单一致）
        String[] whitelist = {
                "/data/data/" + pkg + "/files/ratel/",
                "/data/user/0/" + pkg + "/files/ratel/",
                "/data/data/" + pkg + "/lib/",
                "/data/user/0/" + pkg + "/lib/"
        };
        for (String w : whitelist) {
            Natives.nativeWhitelistDir(w);
        }

        String data = dataDir.getAbsolutePath();
        String de = deDir.getAbsolutePath();
        Natives.nativeRedirectDir("/data/data/" + pkg + "/", data);
        Natives.nativeRedirectDir("/data/user/0/" + pkg + "/", data);
        Natives.nativeRedirectDir("/data/user_de/0/" + pkg + "/", de);
        Bootstrap.log("virtualEnv: redirect " + pkg + " -> " + data);
    }

    // ---- START_UP：清空 app 数据（保留 ratel 自身目录与 lib） ----

    private static void clearDataExceptRatel() {
        File root = new File("/data/data/" + pkg);
        File[] children = root.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            String name = child.getName();
            if ("lib".equals(name)) {
                continue;
            }
            if ("files".equals(name)) {
                File[] inner = child.listFiles();
                if (inner != null) {
                    for (File f : inner) {
                        if (!"ratel".equals(f.getName())) {
                            deleteRecursively(f);
                        }
                    }
                }
            } else {
                deleteRecursively(child);
            }
        }
    }

    /**
     * 一键新机：清空当前用户数据并重置设备环境（删除该用户 fake 指纹目录 → 下次启动重新生成），
     * 并杀进程重启生效。MULTI 下保留用户身份与用户列表；非 MULTI 模式清数据 + 删 fake 目录。
     */
    static boolean resetCurrentEnv() {
        if (MODEL_DISABLE.equals(model)) {
            return false;
        }
        try {
            String base = "/data/data/" + pkg + "/files/ratel";
            File fakeDir;
            if (MODEL_MULTI.equals(model)) {
                String u = currentUser == null ? DEFAULT_USER : currentUser;
                File userDir = new File(base + "/users/" + u);
                fakeDir = new File(userDir, "fake");
                deleteRecursively(new File(userDir, "data"));
                deleteRecursively(new File(userDir, "de"));
                deleteRecursively(fakeDir);
            } else if (MODEL_INSTALL.equals(model)) {
                fakeDir = new File(base, "fake/install");
                deleteRecursively(fakeDir);
            } else {
                fakeDir = new File(base, "fake/startup");
                deleteRecursively(fakeDir);
            }
            Bootstrap.log("virtualEnv: resetEnv model=" + model
                    + " user=" + (currentUser == null ? "-" : currentUser)
                    + " fakeExistsAfterDelete=" + fakeDir.exists());
            clearDataExceptRatel();
            Bootstrap.log("virtualEnv: resetEnv (new device) user="
                    + (currentUser == null ? "-" : currentUser));
            if (started) {
                killSelf();
            }
            return true;
        } catch (Throwable t) {
            Bootstrap.log("resetEnv failed: " + t);
            return false;
        }
    }

    private static void deleteRecursively(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    // ---- 用户操作 ----

    static String model() {
        return model;
    }

    static String currentUser() {
        return MODEL_MULTI.equals(model) ? currentUser : null;
    }

    static Set<String> availableUsers() {
        if (!MODEL_MULTI.equals(model)) {
            return Collections.emptySet();
        }
        return Collections.unmodifiableSet(new LinkedHashSet<>(users));
    }

    static boolean addUser(String userId) {
        if (!MODEL_MULTI.equals(model)) {
            return false;
        }
        String u = sanitize(userId);
        if (u.isEmpty()) {
            return false;
        }
        if (users.add(u)) {
            saveState();
        }
        return true;
    }

    static boolean removeUser(String userId) {
        if (!MODEL_MULTI.equals(model)) {
            return false;
        }
        String u = sanitize(userId);
        if (u.isEmpty() || u.equals(currentUser)) {
            return false;
        }
        if (!users.remove(u)) {
            return false;
        }
        saveState();
        deleteRecursively(new File("/data/data/" + pkg + "/files/ratel/users/" + u));
        return true;
    }

    /**
     * 切换用户：写状态 + 杀进程。重启后新进程按新 currentUser 建重定向。
     *
     * @param fromApi true 时遵循 disableApiSwitch（模块 API 调用）
     */
    static boolean switchUser(String userId, boolean fromApi) {
        if (!MODEL_MULTI.equals(model)) {
            return false;
        }
        if (fromApi && disableApiSwitch) {
            return false;
        }
        String u = sanitize(userId);
        if (u.isEmpty()) {
            u = DEFAULT_USER;
        }
        users.add(u);
        currentUser = u;
        saveState();
        Bootstrap.log("virtualEnv: switch -> " + u);
        if (started) {
            killSelf();
        }
        return true;
    }

    private static void killSelf() {
        // 旧版 ProcessUtil.doKill：先杀本应用（同 uid）的其它进程，再杀自己。
        // 多进程 app（:remote / :push 等）不一起退出的话，内存里还是旧指纹，还可能回写数据。
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = at.getMethod("currentActivityThread").invoke(null);
            Object ctx = null;
            try {
                java.lang.reflect.Method m = at.getDeclaredMethod("getSystemContext");
                m.setAccessible(true);
                ctx = m.invoke(thread);
            } catch (Throwable ignored) {
            }
            if (ctx == null) {
                ctx = at.getMethod("getApplication").invoke(thread);
            }
            if (ctx instanceof android.content.Context) {
                android.app.ActivityManager am = (android.app.ActivityManager)
                        ((android.content.Context) ctx).getSystemService(
                                android.content.Context.ACTIVITY_SERVICE);
                if (am != null) {
                    java.util.List<android.app.ActivityManager.RunningAppProcessInfo> procs =
                            am.getRunningAppProcesses();
                    if (procs != null) {
                        int myUid = android.os.Process.myUid();
                        int myPid = android.os.Process.myPid();
                        for (android.app.ActivityManager.RunningAppProcessInfo p : procs) {
                            if (p.pid != myPid && p.uid == myUid) {
                                try {
                                    android.os.Process.killProcess(p.pid);
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            Bootstrap.log("kill siblings failed: " + t);
        }
        try {
            android.os.Process.killProcess(android.os.Process.myPid());
        } catch (Throwable ignored) {
        }
        System.exit(0);
    }

    // ---- API（com.ratel.api.j）：单字符方法转发 ----

    @Override
    public String a() {
        return currentUser();
    }

    @Override
    public Set<String> b() {
        return availableUsers();
    }

    @Override
    public boolean c(String userId) {
        return switchUser(userId, true);
    }

    @Override
    public boolean d(String userId) {
        return removeUser(userId);
    }

    @Override
    public boolean e(String userId) {
        return addUser(userId);
    }

    @Override
    public String f() {
        return model;
    }

    @Override
    public boolean g() {
        return resetCurrentEnv();
    }
}
