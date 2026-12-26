package com.ratel.runtime;

import android.util.Log;

import com.ratel.api.c;

import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 内置方法级 trace（构建期 project.yaml 的 trace 配置驱动）。
 *
 * <p>走 ratel 已有 LSPlant hook（HookProviderImpl），对指定类的声明方法安装
 * before/after 回调，把参数/返回值/异常打到 logcat tag {@code RatelTrace}。
 * 仅 Java 方法；native 指令级 trace 仍用外部工具（unidbg/Frida Stalker）独立分析。</p>
 *
 * <p>配置字段来自 assets/ratel/ratel-config.json：
 * traceEnabled / traceClasses(逗号分隔) / traceMethods(逗号分隔，空=全部) / traceStack。</p>
 */
final class TraceRuntime {

    private static final String TAG = "RatelTrace";
    private static final ThreadLocal<Boolean> IN_TRACE = new ThreadLocal<>();
    private static volatile boolean installed;

    private TraceRuntime() {
    }

    static void init(RuntimeConfig cfg) {
        if (installed) {
            return;
        }
        if (cfg == null) {
            return;
        }
        // native 函数级 trace 可与 Java trace 独立启用
        String nativeSpec = cfg.getString("traceNative", "").trim();
        if (!nativeSpec.isEmpty()) {
            for (String item : nativeSpec.split("\\s*,\\s*")) {
                if (item.isEmpty()) continue;
                int bang = item.indexOf('!');
                String lib = bang >= 0 ? item.substring(0, bang).trim() : null;
                String sym = bang >= 0 ? item.substring(bang + 1).trim() : item.trim();
                try {
                    int slot = Natives.nativeAddNativeTrace(lib, sym);
                    Bootstrap.log("trace: native " + item + " slot=" + slot);
                } catch (Throwable t) {
                    Bootstrap.log("trace: native " + item + " failed: " + t);
                }
            }
        }
        if (!cfg.getBoolean("traceEnabled", false)) {
            return;
        }
        final String classesText = cfg.getString("traceClasses", "").trim();
        if (classesText.isEmpty()) {
            Bootstrap.log("trace: enabled 但 trace.classes 为空，跳过");
            return;
        }
        installed = true;
        final Set<String> methodNames = new LinkedHashSet<>();
        String mt = cfg.getString("traceMethods", "").trim();
        if (!mt.isEmpty()) {
            for (String s : mt.split("\\s*,\\s*")) {
                if (!s.isEmpty()) {
                    methodNames.add(s);
                }
            }
        }
        final boolean stack = cfg.getBoolean("traceStack", false);
        final Set<String> pending = new LinkedHashSet<>();
        for (String s : classesText.split("\\s*,\\s*")) {
            if (!s.isEmpty()) {
                pending.add(s);
            }
        }
        Bootstrap.log("trace: init classes=" + pending + " methods="
                + (methodNames.isEmpty() ? "(all)" : methodNames) + " stack=" + stack);

        Thread t = new Thread(() -> {
            ClassLoader cl = Bootstrap.class.getClassLoader();
            long deadline = System.currentTimeMillis() + 120_000L;
            while (!pending.isEmpty() && System.currentTimeMillis() < deadline) {
                java.util.Iterator<String> it = pending.iterator();
                while (it.hasNext()) {
                    String name = it.next();
                    try {
                        Class<?> clazz = Class.forName(name, false, cl);
                        int n = hookClass(clazz, methodNames, stack);
                        Bootstrap.log("trace: class " + name + " hooks=" + n);
                        it.remove();
                    } catch (ClassNotFoundException e) {
                        // 应用类可能稍后才加载，继续等
                    } catch (Throwable e) {
                        Bootstrap.log("trace: class " + name + " failed: " + e);
                        it.remove();
                    }
                }
                if (!pending.isEmpty()) {
                    try {
                        Thread.sleep(500L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
            if (!pending.isEmpty()) {
                Bootstrap.log("trace: timeout waiting classes " + pending);
            }
        }, "ratel-trace");
        t.setDaemon(true);
        t.start();
    }

    private static int hookClass(Class<?> clazz, Set<String> methodNames, boolean stack) {
        HookProviderImpl provider = new HookProviderImpl();
        int count = 0;
        for (Method m : clazz.getDeclaredMethods()) {
            if (m.isSynthetic() || m.isBridge()) {
                continue;
            }
            int mod = m.getModifiers();
            if (Modifier.isAbstract(mod) || Modifier.isNative(mod)) {
                continue;
            }
            if (!methodNames.isEmpty() && !methodNames.contains(m.getName())) {
                continue;
            }
            try {
                c.e h = provider.a(m, new c() {
                    @Override
                    public void a(c.d param) {
                        if (Boolean.TRUE.equals(IN_TRACE.get())) {
                            return;
                        }
                        IN_TRACE.set(Boolean.TRUE);
                        try {
                            Log.i(TAG, "-> " + sig(param.a) + " args=" + fmtArgs(param.c));
                            if (stack) {
                                logStack();
                            }
                        } catch (Throwable ignored) {
                        } finally {
                            IN_TRACE.remove();
                        }
                    }

                    @Override
                    public void b(c.d param) {
                        if (Boolean.TRUE.equals(IN_TRACE.get())) {
                            return;
                        }
                        IN_TRACE.set(Boolean.TRUE);
                        try {
                            if (param.e != null) {
                                Log.i(TAG, "<- " + sig(param.a) + " throw " + param.e);
                            } else {
                                Log.i(TAG, "<- " + sig(param.a) + " = " + fmt(param.d));
                            }
                        } catch (Throwable ignored) {
                        } finally {
                            IN_TRACE.remove();
                        }
                    }
                });
                if (h != null) {
                    count++;
                } else {
                    Bootstrap.log("trace: hook failed " + clazz.getName() + "#" + m.getName());
                }
            } catch (Throwable t) {
                Bootstrap.log("trace: hook error " + clazz.getName() + "#" + m.getName() + " -> " + t);
            }
        }
        return count;
    }

    private static String sig(Member m) {
        try {
            return m.getDeclaringClass().getName() + "#" + m.getName();
        } catch (Throwable t) {
            return String.valueOf(m);
        }
    }

    private static String fmtArgs(Object[] args) {
        if (args == null) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < args.length; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(fmt(args[i]));
        }
        return sb.append(']').toString();
    }

    private static String fmt(Object v) {
        if (v == null) {
            return "null";
        }
        try {
            if (v instanceof String) {
                return "\"" + clip((String) v, 300) + "\"";
            }
            if (v instanceof byte[]) {
                byte[] b = (byte[]) v;
                StringBuilder sb = new StringBuilder("byte[").append(b.length).append("]{");
                int n = Math.min(b.length, 32);
                for (int i = 0; i < n; i++) {
                    if (i > 0) {
                        sb.append(' ');
                    }
                    sb.append(String.format("%02x", b[i] & 0xff));
                }
                if (b.length > n) {
                    sb.append(" ...");
                }
                return sb.append('}').toString();
            }
            if (v instanceof char[]) {
                return "\"" + clip(new String((char[]) v), 300) + "\"";
            }
            if (v.getClass().isArray()) {
                int len = java.lang.reflect.Array.getLength(v);
                return v.getClass().getTypeName() + "[len=" + len + "]";
            }
            return clip(String.valueOf(v), 300);
        } catch (Throwable t) {
            return "<format-error " + t + ">";
        }
    }

    private static String clip(String s, int max) {
        if (s == null) {
            return "null";
        }
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }

    private static void logStack() {
        StackTraceElement[] st = Thread.currentThread().getStackTrace();
        int start = 0;
        for (int i = 0; i < st.length; i++) {
            if (TraceRuntime.class.getName().equals(st[i].getClassName())) {
                start = i + 1;
            }
        }
        int end = Math.min(st.length, start + 10);
        for (int i = start; i < end; i++) {
            Log.i(TAG, "    at " + st[i]);
        }
    }
}
