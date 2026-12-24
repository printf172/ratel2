package com.ratel.manager;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;

import java.util.ArrayList;
import java.util.List;

/**
 * ratel manager（轻量版）：扫描带 com.ratel.managed meta-data 的受管应用；
 * 点击进入 AppDetailActivity（状态/环境模型/多用户/证书/热发/定时任务/守护/杀进程）。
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

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        Button refresh = new Button(this);
        refresh.setText("刷新");
        refresh.setOnClickListener(v -> reload());
        top.addView(refresh, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button acc = new Button(this);
        acc.setText("无障碍服务");
        acc.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        top.addView(acc, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(top);

        listView = new ListView(this);
        root.addView(listView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        listView.setOnItemClickListener((parent, view, position, id) -> {
            ApplicationInfo ai = apps.get(position);
            Intent i = new Intent(this, AppDetailActivity.class);
            i.putExtra(AppDetailActivity.EXTRA_PKG, ai.packageName);
            i.putExtra(AppDetailActivity.EXTRA_LABEL,
                    String.valueOf(ai.loadLabel(getPackageManager())));
            startActivity(i);
        });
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
}
