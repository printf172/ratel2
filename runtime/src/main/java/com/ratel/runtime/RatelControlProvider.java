package com.ratel.runtime;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.ByteArrayOutputStream;

/**
 * 群控 / 一机多号控制通道（1.x managerbridge 远程控制 AIDL 的 2.0 等价）：
 * 通过 {@code content://<pkg>.ratel.control} 的 call() 暴露控制接口
 * （manifest 由 toolchain 的 InjectControlProvider 注入，exported）。
 *
 * <p>方法（--method）：getClientInfo / getStatus / multiUserStatus / switchEnv /
 * addUser / removeUser / updateMultiEnvAPISwitchStatus / switchEnvModel /
 * getHotmoduleStatus / updateHotmoduleStatus / killMe / executeCmd / updateHookStatus。
 * 参数走 --arg，返回值在 Bundle 的 {@code result} 字符串里。</p>
 */
public final class RatelControlProvider extends ContentProvider {

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Bundle out = new Bundle();
        try {
            out.putString("result", dispatch(method, arg));
        } catch (Throwable t) {
            out.putString("result", "error: " + t);
        }
        return out;
    }

    private String dispatch(String method, String arg) throws Exception {
        if (method == null) {
            return "error: method null";
        }
        switch (method) {
            case "getClientInfo":
                return clientInfo().toString();
            case "getStatus":
                return status().toString();
            case "multiUserStatus":
                return multiUserStatus().toString();
            case "switchEnv":
                return String.valueOf(VirtualEnvRuntime.switchUser(arg, false));
            case "addUser":
                return String.valueOf(VirtualEnvRuntime.addUser(arg));
            case "removeUser":
                return String.valueOf(VirtualEnvRuntime.removeUser(arg));
            case "updateMultiEnvAPISwitchStatus":
                VirtualEnvRuntime.setDisableApiSwitch("true".equalsIgnoreCase(arg));
                return "true";
            case "switchEnvModel":
                return String.valueOf(VirtualEnvRuntime.setModelOverride(arg));
            case "getHotmoduleStatus":
                return String.valueOf(HotModuleManager.isEnabled());
            case "updateHotmoduleStatus":
                VirtualEnvRuntime.setState("hotModuleEnabled", String.valueOf("true".equalsIgnoreCase(arg)));
                return "true";
            case "killMe":
                VirtualEnvRuntime.killSelfNow();
                return "true";
            case "executeCmd":
                return exec(arg);
            case "updateHookStatus":
                return "true";
            case "scheduleTask":
                return String.valueOf(TaskScheduler.submit(arg));
            case "getScheduledTasks":
                return VirtualEnvRuntime.getState("scheduledTasks", "[]");
            case "cancelScheduledTasks":
                VirtualEnvRuntime.setState("scheduledTasks", "[]");
                return "true";
            case "setSignatureOverride":
                VirtualEnvRuntime.setState("signatureOverride", arg == null ? "" : arg);
                SignatureProxy.setOverride(arg);
                return "true";
            case "clearSignatureOverride":
                VirtualEnvRuntime.setState("signatureOverride", "");
                SignatureProxy.setOverride(null);
                return "true";
            case "getSignatureOverride":
                return VirtualEnvRuntime.getState("signatureOverride", "");
            case "getAppSignatureSha256":
                return appSignatureSha256();
            case "resetEnv":
                return String.valueOf(VirtualEnvRuntime.resetCurrentEnv());
            default:
                return "error: unknown method " + method;
        }
    }

    private JSONObject clientInfo() throws Exception {
        JSONObject o = new JSONObject();
        o.put("packageName", getContext().getPackageName());
        o.put("processName", processName());
        o.put("pid", android.os.Process.myPid());
        return o;
    }

    private JSONObject multiUserStatus() throws Exception {
        JSONObject o = new JSONObject();
        o.put("nowUser", VirtualEnvRuntime.currentUser() == null ? "" : VirtualEnvRuntime.currentUser());
        JSONArray users = new JSONArray();
        for (String u : VirtualEnvRuntime.availableUsers()) {
            users.put(u);
        }
        o.put("availableUserSet", users);
        o.put("isMultiVirtualEnv", VirtualEnvRuntime.MODEL_MULTI.equals(VirtualEnvRuntime.model()));
        o.put("disableMultiUserAPISwitch", VirtualEnvRuntime.isDisableApiSwitch());
        return o;
    }

    private JSONObject status() throws Exception {
        JSONObject o = clientInfo();
        o.put("virtualEnvModel", VirtualEnvRuntime.model());
        o.put("nowUser", VirtualEnvRuntime.currentUser() == null ? "" : VirtualEnvRuntime.currentUser());
        o.put("hotModuleEnabled", HotModuleManager.isEnabled());
        RuntimeConfig rc = Bootstrap.runtimeConfig;
        o.put("originCertCount", rc == null ? 0 : rc.certCount());
        String sha = rc == null ? null : rc.certSha256();
        if (sha != null) {
            o.put("originCertSha256", sha);
        }
        try {
            o.put("appSignatureSha256", appSignatureSha256());
        } catch (Throwable ignored) {
        }
        o.put("signatureOverrideSet",
                !VirtualEnvRuntime.getState("signatureOverride", "").isEmpty());
        return o;
    }

    /** app 可见签名（经签名代理改写后）的 SHA-256。 */
    private String appSignatureSha256() throws Exception {
        android.content.Context ctx = getContext();
        android.content.pm.PackageInfo pi = ctx.getPackageManager().getPackageInfo(
                ctx.getPackageName(), android.content.pm.PackageManager.GET_SIGNATURES);
        android.content.pm.Signature[] sigs = pi.signatures;
        if (sigs == null || sigs.length == 0) {
            return "";
        }
        byte[] d = java.security.MessageDigest.getInstance("SHA-256")
                .digest(sigs[0].toByteArray());
        StringBuilder sb = new StringBuilder();
        for (byte x : d) {
            sb.append(String.format("%02x", x));
        }
        return sb.toString();
    }

    private static String processName() {
        try {
            Object v = Class.forName("android.app.Application")
                    .getMethod("getProcessName").invoke(null);
            if (v instanceof String) {
                return (String) v;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String exec(String cmd) throws Exception {
        if (cmd == null) {
            return "error: cmd null";
        }
        Process p = new ProcessBuilder("/system/bin/sh", "-c", cmd)
                .redirectErrorStream(true).start();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (InputStream in = p.getInputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
        }
        p.waitFor();
        return new String(bos.toByteArray(), "UTF-8");
    }

    // ---- ContentProvider 必需方法（本 provider 只走 call） ----

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
