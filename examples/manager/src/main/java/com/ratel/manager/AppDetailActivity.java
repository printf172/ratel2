package com.ratel.manager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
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
 * 受管应用详情（hacker 终端风，1.x RatelAppDetailActivity 轻量重建）：
 * 状态、环境模型、一机多号、证书/假签名、热发、定时任务、守护、杀死进程。
 */
public class AppDetailActivity extends Activity {

    private static final String TAG = "RatelManager";
    public static final String EXTRA_PKG = "pkg";
    public static final String EXTRA_LABEL = "label";

    private String pkg;
    private String label;

    private TextView statusView;
    private LinearLayout modelRow;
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
        scroll.setBackgroundColor(Ui.BG);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 14);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout head = Ui.card(this, true);
        head.addView(Ui.tv(this, "\u25B8 " + label, Ui.ACCENT, 18, true));
        head.addView(Ui.tv(this, pkg, Ui.DIM, 11, false));
        root.addView(head);

        root.addView(Ui.section(this, "STATUS"));
        LinearLayout statusCard = Ui.card(this, false);
        statusView = Ui.tv(this, "$ loading ...", Ui.TEXT, 12, false);
        statusView.setTextIsSelectable(true);
        statusCard.addView(statusView);
        statusCard.addView(Ui.btn(this, "> REFRESH STATUS", true, v -> refresh()));
        root.addView(statusCard);

        root.addView(Ui.section(this, "ENV MODEL (restart app to take effect)"));
        LinearLayout modelCard = Ui.card(this, false);
        modelRow = new LinearLayout(this);
        modelRow.setOrientation(LinearLayout.HORIZONTAL);
        modelCard.addView(modelRow);
        root.addView(modelCard);

        root.addView(Ui.section(this, "MULTI-USER"));
        LinearLayout usersCard = Ui.card(this, false);
        usersBox = new LinearLayout(this);
        usersBox.setOrientation(LinearLayout.VERTICAL);
        usersCard.addView(usersBox);
        root.addView(usersCard);

        root.addView(Ui.section(this, "NEW DEVICE"));
        LinearLayout newDevCard = Ui.card(this, false);
        newDevCard.addView(Ui.tv(this,
                "$ clear current user data + regenerate device fingerprints", Ui.DIM, 11, false));
        newDevCard.addView(Ui.btn(this, "> NEW DEVICE (\u4e00\u952e\u65b0\u673a)", true,
                v -> confirmNewDevice()));
        root.addView(newDevCard);

        root.addView(Ui.section(this, "CERT / FAKE SIGNATURE (restart app to take effect)"));
        LinearLayout certCard = Ui.card(this, false);
        certView = Ui.tv(this, "$ loading ...", Ui.TEXT, 11, false);
        certView.setTextIsSelectable(true);
        certCard.addView(certView);
        LinearLayout certBtns = new LinearLayout(this);
        certBtns.setOrientation(LinearLayout.HORIZONTAL);
        certBtns.addView(Ui.smallBtn(this, "SET FAKE", v ->
                        prompt("SET FAKE SIGNATURE (base64 DER)", "base64", "",
                                "setSignatureOverride")),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        certBtns.addView(Ui.smallBtn(this, "CLEAR FAKE", v ->
                        callToast("clearSignatureOverride", null)),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        certCard.addView(certBtns);
        root.addView(certCard);

        root.addView(Ui.section(this, "HOT / WATCHDOG"));
        LinearLayout hotCard = Ui.card(this, false);
        hotSwitch = Ui.sw(this, "hot module");
        hotSwitch.setOnCheckedChangeListener((btn, checked) -> {
            if (!rendering) {
                callToast("updateHotmoduleStatus", String.valueOf(checked));
            }
        });
        hotCard.addView(hotSwitch);
        watchSwitch = Ui.sw(this, "watchdog (revive on death)");
        watchSwitch.setOnCheckedChangeListener((btn, checked) -> {
            if (!rendering) {
                setWatch(checked);
            }
        });
        hotCard.addView(watchSwitch);
        root.addView(hotCard);

        root.addView(Ui.section(this, "SCHEDULED TASKS"));
        LinearLayout taskCard = Ui.card(this, false);
        tasksView = Ui.tv(this, "$ loading ...", Ui.DIM, 11, false);
        tasksView.setTextIsSelectable(true);
        taskCard.addView(tasksView);
        LinearLayout taskBtns = new LinearLayout(this);
        taskBtns.setOrientation(LinearLayout.HORIZONTAL);
        taskBtns.addView(Ui.smallBtn(this, "ADD TASK", v ->
                        prompt("TASK SPEC (action=…,arg=…,delayMs=…)",
                                "action=switchEnv,arg=user_1,delayMs=5000",
                                "action=switchEnv,arg=user_1,delayMs=5000",
                                "scheduleTask")),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        taskBtns.addView(Ui.smallBtn(this, "CLEAR TASKS", v ->
                        callToast("cancelScheduledTasks", null)),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        taskCard.addView(taskBtns);
        root.addView(taskCard);

        root.addView(Ui.section(this, "MISC"));
        LinearLayout miscCard = Ui.card(this, false);
        LinearLayout miscRow = new LinearLayout(this);
        miscRow.setOrientation(LinearLayout.HORIZONTAL);
        miscRow.addView(Ui.smallBtn(this, "KILL APP", v -> callToast("killMe", null)),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        miscRow.addView(Ui.smallBtn(this, "ACCESSIBILITY", v ->
                        startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        miscCard.addView(miscRow);
        root.addView(miscCard);

        root.addView(Ui.tv(this, "// provider: content://" + pkg + ".ratel.control",
                Ui.DIM, 10, false));

        setContentView(scroll);
        refresh();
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
        String originSha = "";
        String appSha = "";
        boolean overridden = false;
        try {
            JSONObject st = new JSONObject(status);
            model = st.optString("virtualEnvModel", "");
            nowUser = st.optString("nowUser", "");
            originSha = st.optString("originCertSha256", "");
            appSha = st.optString("appSignatureSha256", "");
            overridden = st.optBoolean("signatureOverrideSet", false);
            StringBuilder sb = new StringBuilder();
            sb.append("$ model   : ").append(model).append('\n');
            sb.append("$ user    : ").append(nowUser.isEmpty() ? "-" : nowUser).append('\n');
            sb.append("$ process : ").append(st.optString("processName", "")).append('\n');
            sb.append("$ pid     : ").append(st.optInt("pid", -1)).append('\n');
            sb.append("$ hot     : ").append(st.optBoolean("hotModuleEnabled", false) ? "ON" : "off").append('\n');
            sb.append("$ certs   : ").append(st.optInt("originCertCount", 0)).append('\n');
            sb.append("$ origin  : ").append(originSha).append('\n');
            sb.append("$ appSig  : ").append(appSha).append('\n');
            sb.append("$ fakeSig : ").append(overridden ? "ON" : "off");
            statusView.setText(sb.toString());
            certView.setText("$ origin : " + originSha + "\n$ appSig : " + appSha
                    + "\n$ fakeSig: " + (overridden ? "ON" : "off"));
        } catch (Throwable t) {
            statusView.setText("$ parse error: " + t + "\n" + status);
            certView.setText("$ parse error: " + t);
        }

        // 环境模型按钮（当前项高亮）
        modelRow.removeAllViews();
        for (String m : new String[]{"DISABLE", "START_UP", "INSTALL", "MULTI"}) {
            boolean cur = m.equals(model);
            modelRow.addView(Ui.btn(this, cur ? "[" + m + "]" : m, cur, v -> callToast("switchEnvModel", m)),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }

        // 一机多号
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
        usersBox.addView(Ui.tv(this, "$ model: " + model + "   user: "
                + (currentUser.isEmpty() ? "-" : currentUser), Ui.DIM, 11, false));
        for (int i = 0; i < users.length(); i++) {
            final String u = users.optString(i, "");
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            TextView name = Ui.tv(this, u + (u.equals(currentUser) ? "  (current)" : ""),
                    u.equals(currentUser) ? Ui.ACCENT : Ui.TEXT, 12, true);
            row.addView(name, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (!u.equals(currentUser)) {
                row.addView(Ui.smallBtn(this, "SWITCH", v -> callToast("switchEnv", u)));
            }
            row.addView(Ui.smallBtn(this, "DEL", v -> confirm(() -> callToast("removeUser", u))));
            usersBox.addView(row);
        }
        if ("MULTI".equals(model)) {
            usersBox.addView(Ui.smallBtn(this, "+ ADD USER",
                    v -> prompt("ADD USER", "userId", "user_2", "addUser")));
            apiSwitch = Ui.sw(this, "disable API switch");
            apiSwitch.setChecked("true".equals(disableApi));
            apiSwitch.setOnCheckedChangeListener((btn, checked) -> {
                if (!rendering) {
                    callToast("updateMultiEnvAPISwitchStatus", String.valueOf(checked));
                }
            });
            usersBox.addView(apiSwitch);
        }

        // 热发 / 守护 / 任务
        hotSwitch.setChecked("true".equalsIgnoreCase(hot));
        watchSwitch.setChecked(watched);
        tasksView.setText("$ pending: " + tasks);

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
        EditText input = Ui.input(this);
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

    private void confirmNewDevice() {
        new AlertDialog.Builder(this)
                .setTitle("一键新机")
                .setMessage("将清空当前用户数据并重置设备环境（指纹重新生成），进程会重启。确定？")
                .setPositiveButton("确定", (d, w) -> callToast("resetEnv", null))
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
