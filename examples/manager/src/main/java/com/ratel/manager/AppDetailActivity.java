package com.ratel.manager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 受管应用详情（1.x RatelAppDetailActivity 的轻量重建）：
 * 状态、环境模型、一机多号用户管理、证书/假签名、热发开关、定时任务、守护开关、杀死进程。
 * 全部经 &lt;pkg&gt;.ratel.control provider 调用。
 */
public class AppDetailActivity extends Activity {

    private static final String TAG = "RatelManager";
    public static final String EXTRA_PKG = "pkg";
    public static final String EXTRA_LABEL = "label";

    private String pkg;
    private String label;

    private TextView statusView;
    private LinearLayout usersBox;
    private TextView certView;
    private TextView tasksView;
    private Switch hotSwitch;
    private Switch watchSwitch;
    private Switch apiSwitch;
    private boolean rendering;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        pkg = getIntent().getStringExtra(EXTRA_PKG);
        label = getIntent().getStringExtra(EXTRA_LABEL);
        if (label == null) {
            label = pkg;
        }
        setTitle(label);

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(12);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView head = new TextView(this);
        head.setText(label + "\n" + pkg);
        head.setTextSize(18);
        root.addView(head);

        root.addView(sectionTitle("状态"));
        statusView = new TextView(this);
        root.addView(statusView);
        Button refresh = new Button(this);
        refresh.setText("刷新状态");
        refresh.setOnClickListener(v -> refresh());
        root.addView(refresh);

        root.addView(sectionTitle("环境模型（重启 app 生效）"));
        LinearLayout modelRow = new LinearLayout(this);
        modelRow.setOrientation(LinearLayout.HORIZONTAL);
        for (String m : new String[]{"DISABLE", "START_UP", "INSTALL", "MULTI"}) {
            Button b = new Button(this);
            b.setText(m);
            b.setOnClickListener(v -> callToast("switchEnvModel", m));
            modelRow.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        root.addView(modelRow);

        root.addView(sectionTitle("一机多号"));
        usersBox = new LinearLayout(this);
        usersBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(usersBox);

        root.addView(sectionTitle("证书 / 假签名（设置后重启 app 生效）"));
        certView = new TextView(this);
        root.addView(certView);
        Button setSig = new Button(this);
        setSig.setText("设置假签名（base64 DER）");
        setSig.setOnClickListener(v -> prompt("设置假签名（base64 编码的证书 DER）", "base64",
                "", "setSignatureOverride"));
        root.addView(setSig);
        Button clearSig = new Button(this);
        clearSig.setText("清除假签名");
        clearSig.setOnClickListener(v -> callToast("clearSignatureOverride", null));
        root.addView(clearSig);

        root.addView(sectionTitle("热发 / 守护"));
        hotSwitch = new Switch(this);
        hotSwitch.setText("热发模块");
        hotSwitch.setOnCheckedChangeListener((btn, checked) -> {
            if (!rendering) {
                callToast("updateHotmoduleStatus", String.valueOf(checked));
            }
        });
        root.addView(hotSwitch);
        watchSwitch = new Switch(this);
        watchSwitch.setText("守护（进程死亡后拉起）");
        watchSwitch.setOnCheckedChangeListener((btn, checked) -> {
            if (!rendering) {
                setWatch(checked);
            }
        });
        root.addView(watchSwitch);

        root.addView(sectionTitle("定时任务（action=…,arg=…,delayMs=…）"));
        tasksView = new TextView(this);
        root.addView(tasksView);
        Button addTask = new Button(this);
        addTask.setText("添加定时任务");
        addTask.setOnClickListener(v -> prompt("定时任务 spec", "action=switchEnv,arg=user_1,delayMs=5000",
                "action=switchEnv,arg=user_1,delayMs=5000", "scheduleTask"));
        root.addView(addTask);
        Button clearTask = new Button(this);
        clearTask.setText("取消定时任务");
        clearTask.setOnClickListener(v -> callToast("cancelScheduledTasks", null));
        root.addView(clearTask);

        root.addView(sectionTitle("其他"));
        Button kill = new Button(this);
        kill.setText("杀死进程");
        kill.setOnClickListener(v -> callToast("killMe", null));
        root.addView(kill);
        Button acc = new Button(this);
        acc.setText("无障碍服务设置");
        acc.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        root.addView(acc);

        setContentView(scroll);
        refresh();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private TextView sectionTitle(String t) {
        TextView tv = new TextView(this);
        tv.setText(t);
        tv.setTextSize(14);
        tv.setPadding(0, dp(12), 0, dp(4));
        return tv;
    }

    private void refresh() {
        new Thread(() -> {
            String status = call("getStatus", null);
            String mu = call("multiUserStatus", null);
            String hot = call("getHotmoduleStatus", null);
            String tasks = call("getScheduledTasks", null);
            final boolean watched = ManagerControlProvider.watched(this).contains(pkg);
            Log.i(TAG, "detail " + pkg + " status=" + status);
            runOnUiThread(() -> render(status, mu, hot, tasks, watched));
        }, "ratel-manager-detail").start();
    }

    private void render(String status, String mu, String hot, String tasks, boolean watched) {
        rendering = true;
        String model = "";
        String nowUser = "";
        String cert = "";
        try {
            JSONObject st = new JSONObject(status);
            model = st.optString("virtualEnvModel", "");
            nowUser = st.optString("nowUser", "");
            StringBuilder sb = new StringBuilder();
            sb.append("模型: ").append(model).append('\n');
            sb.append("当前用户: ").append(nowUser).append('\n');
            sb.append("进程: ").append(st.optString("processName", "")).append('\n');
            sb.append("pid: ").append(st.optInt("pid", -1)).append('\n');
            sb.append("热发: ").append(st.optBoolean("hotModuleEnabled", false) ? "开" : "关").append('\n');
            sb.append("原始证书: ").append(st.optInt("originCertCount", 0)).append(" 张\n");
            String originSha = st.optString("originCertSha256", "");
            String appSha = st.optString("appSignatureSha256", "");
            boolean overridden = st.optBoolean("signatureOverrideSet", false);
            sb.append("原始证书指纹: ").append(originSha).append('\n');
            sb.append("当前签名指纹: ").append(appSha).append('\n');
            sb.append("假签名覆盖: ").append(overridden ? "是" : "否");
            statusView.setText(sb.toString());
            certView.setText("原始证书指纹: " + originSha + "\n当前签名指纹: " + appSha
                    + "\n假签名覆盖: " + (overridden ? "是" : "否"));
        } catch (Throwable t) {
            statusView.setText("状态解析失败: " + t + "\n" + status);
            certView.setText("状态解析失败");
        }

        // 用户列表
        rendering = true;
        usersBox.removeAllViews();
        String currentUser = "";
        String disableApi = "false";
        JSONArray users = new JSONArray();
        try {
            JSONObject o = new JSONObject(mu);
            currentUser = o.optString("nowUser", "");
            disableApi = String.valueOf(o.optBoolean("disableMultiUserAPISwitch", false));
            JSONArray arr = o.optJSONArray("availableUserSet");
            if (arr != null) {
                users = arr;
            }
        } catch (Throwable ignored) {
        }
        TextView userInfo = new TextView(this);
        userInfo.setText("模式: " + model + "    当前用户: " + currentUser);
        usersBox.addView(userInfo);
        for (int i = 0; i < users.length(); i++) {
            final String u = users.optString(i, "");
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            TextView name = new TextView(this);
            name.setText(u + (u.equals(currentUser) ? "  (当前)" : ""));
            row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (!u.equals(currentUser)) {
                Button sw = new Button(this);
                sw.setText("切换");
                sw.setOnClickListener(v -> callToast("switchEnv", u));
                row.addView(sw);
            }
            Button rm = new Button(this);
            rm.setText("删除");
            rm.setOnClickListener(v -> confirm(() -> callToast("removeUser", u)));
            row.addView(rm);
            usersBox.addView(row);
        }
        if ("MULTI".equals(model)) {
            Button add = new Button(this);
            add.setText("添加用户");
            add.setOnClickListener(v -> prompt("添加用户", "userId", "user_2", "addUser"));
            usersBox.addView(add);
            apiSwitch = new Switch(this);
            apiSwitch.setText("禁用 API 切换（disableApiSwitch）");
            apiSwitch.setChecked("true".equals(disableApi));
            apiSwitch.setOnCheckedChangeListener((btn, checked) -> {
                if (!rendering) {
                    callToast("updateMultiEnvAPISwitchStatus", String.valueOf(checked));
                }
            });
            usersBox.addView(apiSwitch);
        }

        // 热发 / 守护 / 任务
        try {
            hotSwitch.setChecked("true".equalsIgnoreCase(hot));
        } catch (Throwable ignored) {
        }
        watchSwitch.setChecked(watched);
        tasksView.setText("待执行: " + tasks);

        rendering = false;
    }

    private void setWatch(boolean watch) {
        try {
            Bundle res = getContentResolver().call(
                    Uri.parse("content://com.ratel.manager.control"),
                    watch ? "watch" : "unwatch", pkg, null);
            String r = res == null ? "null" : String.valueOf(res.getString("result"));
            Toast.makeText(this, (watch ? "开启守护" : "关闭守护") + ": " + r, Toast.LENGTH_SHORT).show();
            Log.i(TAG, "watch " + pkg + "=" + watch + " -> " + r);
        } catch (Throwable t) {
            Toast.makeText(this, "watch 失败: " + t, Toast.LENGTH_SHORT).show();
        }
        refresh();
    }

    private void prompt(String title, String hint, String def, String method) {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setHint(hint);
        input.setText(def);
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(input)
                .setPositiveButton("确定", (d, w) -> callToast(method, input.getText().toString().trim()))
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirm(Runnable action) {
        new AlertDialog.Builder(this)
                .setTitle("确认")
                .setMessage("确定执行吗？")
                .setPositiveButton("确定", (d, w) -> action.run())
                .setNegativeButton("取消", null)
                .show();
    }

    /** provider 调用 + Toast 反馈（异步）。 */
    private void callToast(String method, String arg) {
        new Thread(() -> {
            String result = call(method, arg);
            Log.i(TAG, "call " + pkg + "#" + method + "(" + arg + ") -> " + result);
            runOnUiThread(() -> {
                Toast.makeText(this, method + ": " + result, Toast.LENGTH_SHORT).show();
                refresh();
            });
        }, "ratel-manager-call").start();
    }

    private String call(String method, String arg) {
        try {
            Bundle res = getContentResolver().call(
                    Uri.parse("content://" + pkg + ".ratel.control"), method, arg, null);
            return res == null ? "null" : String.valueOf(res.getString("result"));
        } catch (Throwable t) {
            return "error: " + t;
        }
    }
}
