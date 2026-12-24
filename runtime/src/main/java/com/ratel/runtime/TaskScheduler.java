package com.ratel.runtime;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Timer;
import java.util.TimerTask;

/**
 * 群控定时任务（1.x manager scheduler + app 侧 SchedulerTaskLoader 的轻量重建）：
 * 通过控制通道 submit 登记任务，主进程 Timer 到点执行。
 *
 * <p>任务描述：逗号分隔的 key=value，例
 * {@code action=switchEnv,arg=user_1,delayMs=30000}。
 * 支持的 action：switchEnv / addUser / removeUser / switchEnvModel / killMe / executeCmd。</p>
 *
 * <p>任务持久化在 VirtualEnvRuntime 状态（scheduledTasks JSON）；执行前先移除，
 * 避免 switchEnv、killMe 杀进程后任务在下次启动被重复调度。</p>
 */
final class TaskScheduler {

    private static Timer sTimer;
    private static boolean sStarted;

    private TaskScheduler() {
    }

    /** 主进程启动时加载未到期任务并调度。 */
    static void start(String processName, String pkg) {
        if (sStarted) {
            return;
        }
        if (processName != null && !processName.equals(pkg)) {
            return;
        }
        sStarted = true;
        try {
            String json = VirtualEnvRuntime.getState("scheduledTasks", "");
            if (json == null || json.isEmpty()) {
                return;
            }
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject t = arr.optJSONObject(i);
                if (t != null) {
                    schedule(t);
                }
            }
            Bootstrap.log("scheduler: loaded tasks=" + arr.length());
        } catch (Throwable t) {
            Bootstrap.log("scheduler: load failed: " + t);
        }
    }

    /** 控制通道登记任务（spec: action=...,arg=...,delayMs=...）。 */
    static boolean submit(String spec) {
        if (spec == null || spec.isEmpty()) {
            return false;
        }
        try {
            JSONObject t = new JSONObject();
            for (String kv : spec.split(",")) {
                int eq = kv.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String k = kv.substring(0, eq).trim();
                String v = kv.substring(eq + 1).trim();
                if ("delayMs".equals(k)) {
                    t.put(k, Long.parseLong(v));
                } else {
                    t.put(k, v);
                }
            }
            if (t.optString("action", "").isEmpty()) {
                return false;
            }
            t.put("id", System.currentTimeMillis());
            JSONArray arr = new JSONArray(VirtualEnvRuntime.getState("scheduledTasks", "[]"));
            arr.put(t);
            VirtualEnvRuntime.setState("scheduledTasks", arr.toString());
            if (sStarted) {
                schedule(t);
            } else {
                start(null, null);
            }
            return true;
        } catch (Throwable e) {
            Bootstrap.log("scheduler: submit failed: " + e);
            return false;
        }
    }

    private static void schedule(final JSONObject t) {
        long delay = t.optLong("delayMs", 0);
        if (delay < 0) {
            delay = 0;
        }
        if (sTimer == null) {
            sTimer = new Timer("ratel-task-scheduler", true);
        }
        sTimer.schedule(new TimerTask() {
            @Override
            public void run() {
                remove(t.optLong("id", -1));
                try {
                    execute(t);
                } catch (Throwable e) {
                    Bootstrap.log("scheduler: task failed: " + e);
                }
            }
        }, delay);
    }

    private static void remove(long id) {
        try {
            JSONArray arr = new JSONArray(VirtualEnvRuntime.getState("scheduledTasks", "[]"));
            JSONArray out = new JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && o.optLong("id", -1) != id) {
                    out.put(o);
                }
            }
            VirtualEnvRuntime.setState("scheduledTasks", out.toString());
        } catch (Throwable ignored) {
        }
    }

    private static void execute(JSONObject t) throws Exception {
        String action = t.optString("action", "");
        String arg = t.optString("arg", "");
        Bootstrap.log("scheduler: execute " + action + " " + arg);
        switch (action) {
            case "switchEnv":
                VirtualEnvRuntime.switchUser(arg, false);
                break;
            case "addUser":
                VirtualEnvRuntime.addUser(arg);
                break;
            case "removeUser":
                VirtualEnvRuntime.removeUser(arg);
                break;
            case "switchEnvModel":
                VirtualEnvRuntime.setModelOverride(arg);
                break;
            case "killMe":
                VirtualEnvRuntime.killSelfNow();
                break;
            case "executeCmd":
                java.lang.Process p = new ProcessBuilder("/system/bin/sh", "-c", arg)
                        .redirectErrorStream(true).start();
                p.waitFor();
                break;
            default:
                Bootstrap.log("scheduler: unknown action " + action);
                break;
        }
    }
}
