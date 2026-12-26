package com.ratel.runtime;

import com.ratel.api.c;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

/**
 * MULTI 虚拟环境下，父进程的 Java 路径会由 libc hook 重定向到用户目录；但通过
 * ProcessBuilder / Runtime.exec 拉起的子进程（如小红书 `app_process32 ... daemon`）
 * 没有 ratel 的 libc 重定向，只拿到父进程传入的**逻辑路径**，于是找不到被重定向到
 * `files/ratel/users/<user>/data/...` 的文件（实测小红书 9.60 daemon ClassNotFoundException）。
 *
 * <p>这里在 ProcessBuilder.start() 之前把命令行/环境变量/工作目录中的逻辑路径翻译成当前
 * 用户实际路径。只处理 MULTI；白名单目录（files/ratel、lib）不翻译。</p>
 */
final class ChildProcessRedirect {

    private static volatile boolean installed;

    private ChildProcessRedirect() {
    }

    static void install(String pkg) {
        if (installed || pkg == null || pkg.isEmpty()) {
            return;
        }
        if (!VirtualEnvRuntime.MODEL_MULTI.equals(VirtualEnvRuntime.model())) {
            return;
        }
        final String user = VirtualEnvRuntime.currentUser();
        if (user == null || user.isEmpty()) {
            return;
        }
        final String dataRoot = "/data/data/" + pkg + "/files/ratel/users/" + user + "/data";
        final String deRoot = "/data/data/" + pkg + "/files/ratel/users/" + user + "/de";
        final String[] logicalData = {
                "/data/data/" + pkg + "/",
                "/data/user/0/" + pkg + "/",
        };
        final String[] logicalDe = {
                "/data/user_de/0/" + pkg + "/",
        };
        try {
            Method start = ProcessBuilder.class.getDeclaredMethod("start");
            c.e h = new HookProviderImpl().a(start, new c() {
                @Override
                public void a(c.d param) {
                    try {
                        Object pb = param.b;
                        if (pb == null) {
                            return;
                        }
                        Class<?> cls = pb.getClass();
                        Field fc = cls.getDeclaredField("command");
                        fc.setAccessible(true);
                        Object cmd = fc.get(pb);
                        if (cmd instanceof List) {
                            @SuppressWarnings("unchecked")
                            List<String> list = (List<String>) cmd;
                            for (int i = 0; i < list.size(); i++) {
                                list.set(i, translate(list.get(i), pkg, dataRoot, deRoot,
                                        logicalData, logicalDe));
                            }
                        }
                        Field fd = cls.getDeclaredField("directory");
                        fd.setAccessible(true);
                        Object dir = fd.get(pb);
                        if (dir instanceof File) {
                            String p = ((File) dir).getPath();
                            String t = translate(p, pkg, dataRoot, deRoot, logicalData, logicalDe);
                            if (!p.equals(t)) {
                                fd.set(pb, new File(t));
                            }
                        }
                        Field fe = cls.getDeclaredField("environment");
                        fe.setAccessible(true);
                        Object env = fe.get(pb);
                        if (env instanceof Map) {
                            @SuppressWarnings("unchecked")
                            Map<String, String> map = (Map<String, String>) env;
                            for (Map.Entry<String, String> e : map.entrySet()) {
                                String v = e.getValue();
                                if (v != null) {
                                    // CLASSPATH 等可能是冒号分隔的多个路径
                                    String[] parts = v.split(":", -1);
                                    StringBuilder sb = new StringBuilder();
                                    for (int i = 0; i < parts.length; i++) {
                                        if (i > 0) sb.append(':');
                                        sb.append(translate(parts[i], pkg, dataRoot, deRoot,
                                                logicalData, logicalDe));
                                    }
                                    String nv = sb.toString();
                                    if (!nv.equals(v)) {
                                        e.setValue(nv);
                                    }
                                }
                            }
                        }
                    } catch (Throwable t) {
                        // 不阻断进程启动
                    }
                }
            });
            if (h != null) {
                installed = true;
                Bootstrap.log("childProc: ProcessBuilder.start hook installed");
            } else {
                Bootstrap.log("childProc: ProcessBuilder.start hook failed");
            }
            // Android Runtime.exec 不一定走 ProcessBuilder.start（XHS daemon 用 Runtime.exec）
            int execHooks = 0;
            for (Method m : Runtime.class.getDeclaredMethods()) {
                if (!"exec".equals(m.getName()) || m.getParameterCount() == 0) {
                    continue;
                }
                try {
                    c.e eh = new HookProviderImpl().a(m, new c() {
                        @Override
                        public void a(c.d param) {
                            try {
                                rewriteCommand(param.c, pkg, dataRoot, deRoot, logicalData, logicalDe);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                    if (eh != null) {
                        execHooks++;
                    }
                } catch (Throwable t) {
                    // 单个重载 hook 失败不影响其它
                }
            }
            Bootstrap.log("childProc: Runtime.exec hooks=" + execHooks);
            // 子进程（app_process）没走 libc hook 时，靠 app_asserts 等逻辑路径软链兜底：
            // 由 app 进程自己创建软链，SELinux 上下文/MCS 分类与 app 数据一致；
            // 后台轮询同步（XHS 的 app_asserts 在启动后才解压出来）。
            Thread sync = new Thread(() -> {
                while (true) {
                    try {
                        Natives.nativeSyncUserSymlinks(pkg, dataRoot);
                    } catch (Throwable ignored) {
                    }
                    try {
                        Thread.sleep(200L);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }, "ratel-symlink-sync");
            sync.setDaemon(true);
            sync.start();
        } catch (Throwable t) {
            Bootstrap.log("childProc: install failed: " + t);
        }
    }

    private static void rewriteCommand(Object[] args, String pkg, String dataRoot, String deRoot,
                                       String[] logicalData, String[] logicalDe) {
        if (args == null) {
            return;
        }
        for (int i = 0; i < args.length; i++) {
            Object v = args[i];
            if (v instanceof String) {
                args[i] = translateEmbedded((String) v, pkg, dataRoot, deRoot, logicalData, logicalDe);
            } else if (v instanceof String[]) {
                String[] arr = (String[]) v;
                boolean envLike = false;
                if (i > 0 && args[i - 1] instanceof String[]) {
                    envLike = true; // exec(cmd, envp) / exec(cmd, envp, dir)
                }
                for (int j = 0; j < arr.length; j++) {
                    if (envLike && arr[j].indexOf('=') > 0) {
                        int eq = arr[j].indexOf('=');
                        String key = arr[j].substring(0, eq);
                        String val = arr[j].substring(eq + 1);
                        arr[j] = key + "=" + translateListLike(val, pkg, dataRoot, deRoot,
                                logicalData, logicalDe);
                    } else {
                        arr[j] = translate(arr[j], pkg, dataRoot, deRoot, logicalData, logicalDe);
                    }
                }
            } else if (v instanceof File) {
                String p = ((File) v).getPath();
                String t = translate(p, pkg, dataRoot, deRoot, logicalData, logicalDe);
                if (!p.equals(t)) {
                    args[i] = new File(t);
                }
            }
        }
    }

    private static String translateEmbedded(String s, String pkg, String dataRoot, String deRoot,
                                            String[] logicalData, String[] logicalDe) {
        if (s == null || s.isEmpty() || s.contains("/files/ratel/")) {
            return s;
        }
        String out = s;
        for (String p : logicalData) {
            out = out.replace(p, dataRoot + "/");
        }
        for (String p : logicalDe) {
            out = out.replace(p, deRoot + "/");
        }
        return out;
    }

    private static String translateListLike(String val, String pkg, String dataRoot, String deRoot,
                                            String[] logicalData, String[] logicalDe) {
        if (val == null || val.isEmpty()) {
            return val;
        }
        String[] parts = val.split(":", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append(':');
            sb.append(translate(parts[i], pkg, dataRoot, deRoot, logicalData, logicalDe));
        }
        return sb.toString();
    }

    private static String translate(String s, String pkg, String dataRoot, String deRoot,
                                    String[] logicalData, String[] logicalDe) {
        if (s == null || s.isEmpty()) {
            return s;
        }
        // runtime 白名单：files/ratel 与 lib 不重定向（父进程也不会重定向）
        if (s.contains("/files/ratel/") || s.contains("/data/data/" + pkg + "/lib/")
                || s.contains("/data/user/0/" + pkg + "/lib/")) {
            return s;
        }
        for (String p : logicalData) {
            if (s.startsWith(p)) {
                return dataRoot + "/" + s.substring(p.length());
            }
        }
        for (String p : logicalDe) {
            if (s.startsWith(p)) {
                return deRoot + "/" + s.substring(p.length());
            }
        }
        return s;
    }
}
