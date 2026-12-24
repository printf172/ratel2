package com.ratel.manager;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * ratel manager（hacker 终端风）：扫描带 com.ratel.managed meta-data 的受管应用；
 * 点击进入 AppDetailActivity（状态/环境模型/多用户/证书/热发/定时任务/守护/杀进程）。
 */
public class MainActivity extends Activity {

    private static final String TAG = "RatelManager";
    private static final String META_MANAGED = "com.ratel.managed";

    private final List<ApplicationInfo> apps = new ArrayList<>();
    private ListView listView;
    private TextView subtitle;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        int pad = Ui.dp(this, 14);
        root.setPadding(pad, pad, pad, pad);

        TextView title = Ui.tv(this, "RATEL://MANAGER", Ui.ACCENT, 20, true);
        root.addView(title);
        subtitle = Ui.tv(this, "> booting ...", Ui.DIM, 11, false);
        subtitle.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 10));
        root.addView(subtitle);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.addView(Ui.btn(this, "> REFRESH", true, v -> reload()),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        View spacer = new View(this);
        top.addView(spacer, new LinearLayout.LayoutParams(Ui.dp(this, 8), 1));
        top.addView(Ui.btn(this, "> ACCESSIBILITY", false,
                        v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(top);

        listView = new ListView(this);
        listView.setBackgroundColor(Ui.BG);
        listView.setDivider(new ColorDrawable(Ui.BG));
        listView.setDividerHeight(Ui.dp(this, 8));
        listView.setCacheColorHint(0);
        root.addView(listView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(Ui.tv(this,
                "// tap an app -> detail: env model / multi-user / cert / hot / tasks / watchdog / kill",
                Ui.DIM, 10, false),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);
        listView.setOnItemClickListener((parent, view, position, id) -> {
            ApplicationInfo ai = apps.get(position);
            Intent i = new Intent(this, AppDetailActivity.class);
            i.putExtra(AppDetailActivity.EXTRA_PKG, ai.packageName);
            i.putExtra(AppDetailActivity.EXTRA_LABEL,
                    String.valueOf(ai.loadLabel(getPackageManager())));
            startActivity(i);
        });
        listView.setAdapter(new RowAdapter());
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
            if (ai.metaData != null && ai.metaData.getBoolean(META_MANAGED, false)) {
                apps.add(ai);
            }
        }
        Log.i(TAG, "managed apps: " + apps.size());
        for (ApplicationInfo ai : apps) {
            Log.i(TAG, "managed: " + ai.packageName);
        }
        subtitle.setText("> managed apps: " + apps.size()
                + "  |  watch target: <pkg>.ratel.control");
        ((RowAdapter) listView.getAdapter()).notifyDataSetChanged();
        if (apps.isEmpty()) {
            Toast.makeText(this,
                    "no managed apps — build one with `ratel init` + `ratelBuild`",
                    Toast.LENGTH_SHORT).show();
        }
    }

    /** 终端风列表行：应用名 / 包名 / [守护中]。 */
    private final class RowAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return apps.size();
        }

        @Override
        public Object getItem(int position) {
            return apps.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            ApplicationInfo ai = apps.get(position);
            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setBackground(Ui.rounded(MainActivity.this, Ui.CARD, Ui.BORDER, 8));
            int p = Ui.dp(MainActivity.this, 12);
            row.setPadding(p, Ui.dp(MainActivity.this, 10), p, Ui.dp(MainActivity.this, 10));

            TextView name = Ui.tv(MainActivity.this,
                    "\u25B8 " + ai.loadLabel(getPackageManager()), Ui.TEXT, 15, true);
            row.addView(name);
            TextView pkg = Ui.tv(MainActivity.this, ai.packageName, Ui.DIM, 11, false);
            pkg.setPadding(0, Ui.dp(MainActivity.this, 2), 0, 0);
            row.addView(pkg);
            boolean watched = ManagerControlProvider.watched(MainActivity.this)
                    .contains(ai.packageName);
            if (watched) {
                TextView badge = Ui.tv(MainActivity.this, "[ \u5b88\u62a4\u4e2d ]",
                        Ui.WARN, 11, true);
                row.addView(badge);
            }
            return row;
        }
    }
}
