package com.ratel.manager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.util.Log;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * ratel manager（1.x ratelmanager 轻量版）：扫描受管应用（带 com.ratel.managed meta-data），
 * 经 <pkg>.ratel.control provider 控制一机多号/环境模型/热发开关。
 */
public class MainActivity extends Activity {

    private static final String TAG = "RatelManager";
    private static final String META_MANAGED = "com.ratel.managed";

    private final List<ApplicationInfo> apps = new ArrayList<>();
    private final List<String> labels = new ArrayList<>();
    private ListView listView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        Button refresh = new Button(this);
        refresh.setText("刷新");
        refresh.setOnClickListener(v -> reload());
        root.addView(refresh);
        listView = new ListView(this);
        root.addView(listView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        listView.setOnItemClickListener((parent, view, position, id) -> showActions(apps.get(position)));
        // 守护循环（只对 watched 集合里的 app 做 provider ping）
        startService(new Intent(this, WatchDogService.class));
        reload();
    }

    @Override
    protected void onResume() {
        super.onResume();
        reload();
    }

    private void reload() {
        apps.clear();
        labels.clear();
        PackageManager pm = getPackageManager();
        // GET_META_DATA：不传该 flag 时 ApplicationInfo.metaData 为 null（扫描需读 com.ratel.managed）
        List<ApplicationInfo> installed = pm.getInstalledApplications(
                PackageManager.GET_META_DATA);
        Log.i(TAG, "installed apps: " + installed.size());
        for (ApplicationInfo ai : installed) {
            if ("com.ratel.e2ehost".equals(ai.packageName)) {
                Log.i(TAG, "probe e2ehost metaData=" + ai.metaData
                        + (ai.metaData == null ? "" : " managedValue=" + ai.metaData.get(META_MANAGED)));
            }
            if (isManaged(ai)) {
                apps.add(ai);
                boolean watched = ManagerControlProvider.watched(this).contains(ai.packageName);
                labels.add(ai.loadLabel(pm) + "\n" + ai.packageName
                        + (watched ? "  [守护中]" : ""));
            }
        }
        Log.i(TAG, "managed apps: " + apps.size());
        for (ApplicationInfo ai : apps) {
            Log.i(TAG, "managed: " + ai.packageName);
        }
        listView.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, labels));
    }

    private static boolean isManaged(ApplicationInfo ai) {
        return ai.metaData != null && ai.metaData.getBoolean(META_MANAGED, false);
    }

    private void showActions(ApplicationInfo ai) {
        boolean watched = ManagerControlProvider.watched(this).contains(ai.packageName);
        String[] items = {"查看状态", "切换用户", "添加用户", "删除用户", "切换环境模型",
                "设置假签名（base64 DER）", "清除假签名",
                watched ? "关闭守护（当前守护中）" : "开启守护",
                "热发开关（开/关）", "定时任务…", "取消定时任务",
                "无障碍服务设置", "杀死进程"};
        new AlertDialog.Builder(this)
                .setTitle(ai.loadLabel(getPackageManager()) + " (" + ai.packageName + ")")
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0:
                            statusAsync(ai);
                            break;
                        case 1:
                            promptText(ai, "切换用户", "userId", "default_0", "switchEnv");
                            break;
                        case 2:
                            promptText(ai, "添加用户", "userId", "user_1", "addUser");
                            break;
                        case 3:
                            promptText(ai, "删除用户", "userId", "user_1", "removeUser");
                            break;
                        case 4:
                            chooseModel(ai);
                            break;
                        case 5:
                            promptText(ai, "设置假签名（base64 编码的证书 DER）", "base64", "",
                                    "setSignatureOverride");
                            break;
                        case 6:
                            callAsync(ai, "clearSignatureOverride", null);
                            break;
                        case 7:
                            toggleWatch(ai, watched);
                            break;
                        case 8:
                            toggleHot(ai);
                            break;
                        case 9:
                            promptText(ai, "定时任务（action=switchEnv,arg=user_1,delayMs=5000）",
                                    "spec", "action=switchEnv,arg=user_1,delayMs=5000",
                                    "scheduleTask");
                            break;
                        case 10:
                            callAsync(ai, "cancelScheduledTasks", null);
                            break;
                        case 11:
                            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                            break;
                        case 12:
                            callAsync(ai, "killMe", null);
                            break;
                        default:
                            break;
                    }
                })
                .show();
    }

    /** 守护集合（manager 自己的 provider）：watch/unwatch 落 SharedPreferences，WatchDogService 每 5s ping。 */
    private void toggleWatch(ApplicationInfo ai, boolean watched) {
        try {
            Bundle res = getContentResolver().call(
                    Uri.parse("content://com.ratel.manager.control"),
                    watched ? "unwatch" : "watch", ai.packageName, null);
            String r = res == null ? "null" : String.valueOf(res.getString("result"));
            Log.i(TAG, "watch " + ai.packageName + " watched=" + !watched + " -> " + r);
            Toast.makeText(this, (watched ? "关闭守护" : "开启守护") + ": " + r, Toast.LENGTH_SHORT).show();
            reload();
        } catch (Throwable t) {
            Toast.makeText(this, "watch 失败: " + t, Toast.LENGTH_SHORT).show();
        }
    }

    /** 热发开关：读当前状态再取反。 */
    private void toggleHot(ApplicationInfo ai) {
        new Thread(() -> {
            String cur = call(ai, "getHotmoduleStatus", null);
            boolean enabled = "true".equalsIgnoreCase(cur);
            String r = call(ai, "updateHotmoduleStatus", enabled ? "false" : "true");
            Log.i(TAG, "hot " + ai.packageName + " " + cur + " -> " + r);
            runOnUiThread(() -> new AlertDialog.Builder(this)
                    .setTitle("热发开关")
                    .setMessage("当前=" + cur + "\n切换结果=" + r)
                    .setPositiveButton("关闭", null)
                    .show());
        }, "ratel-manager-hot").start();
    }

    private void promptText(ApplicationInfo ai, String title, String hint, String def, String method) {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setHint(hint);
        input.setText(def);
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(input)
                .setPositiveButton("确定", (d, w) -> callAsync(ai, method, input.getText().toString().trim()))
                .setNegativeButton("取消", null)
                .show();
    }

    private void chooseModel(ApplicationInfo ai) {
        String[] models = {"DISABLE", "START_UP", "INSTALL", "MULTI"};
        new AlertDialog.Builder(this)
                .setTitle("切换环境模型（重启 app 后生效）")
                .setItems(models, (d, which) -> callAsync(ai, "switchEnvModel", models[which]))
                .show();
    }

    private void callAsync(ApplicationInfo ai, String method, String arg) {
        new Thread(() -> {
            String result = call(ai, method, arg);
            Log.i(TAG, "call " + ai.packageName + "#" + method + "(" + arg + ") -> " + result);
            runOnUiThread(() -> Toast.makeText(this,
                    method + ": " + result, Toast.LENGTH_SHORT).show());
        }, "ratel-manager-call").start();
    }

    /** 查看状态（含环境模型/当前用户/证书指纹等，getStatus JSON）以对话框展示。 */
    private void statusAsync(ApplicationInfo ai) {
        new Thread(() -> {
            String result = call(ai, "getStatus", null);
            Log.i(TAG, "status " + ai.packageName + " -> " + result);
            runOnUiThread(() -> new AlertDialog.Builder(this)
                    .setTitle("状态 - " + ai.packageName)
                    .setMessage(result)
                    .setPositiveButton("关闭", null)
                    .show());
        }, "ratel-manager-status").start();
    }

    private String call(ApplicationInfo ai, String method, String arg) {
        try {
            ContentResolver cr = getContentResolver();
            Bundle res = cr.call(Uri.parse("content://" + ai.packageName + ".ratel.control"),
                    method, arg, null);
            return res == null ? "null" : String.valueOf(res.getString("result"));
        } catch (Throwable t) {
            return "error: " + t;
        }
    }
}
