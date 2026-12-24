package com.ratel.manager;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * manager 控制通道（守护集合管理）。外部/控制端用 content call 驱动：
 * content://com.ratel.manager.control 方法 watch / unwatch / getWatched（arg 分包名）。
 */
public class ManagerControlProvider extends ContentProvider {

    private static final String PREFS = "ratel_manager";
    private static final String KEY_WATCHED = "watched";

    public static synchronized Set<String> watched(Context ctx) {
        Set<String> out = new LinkedHashSet<>();
        String s = ctx.getSharedPreferences(PREFS, 0).getString(KEY_WATCHED, "");
        if (s != null) {
            for (String p : s.split(",")) {
                p = p.trim();
                if (!p.isEmpty()) {
                    out.add(p);
                }
            }
        }
        return out;
    }

    public static synchronized void setWatched(Context ctx, Set<String> set) {
        StringBuilder sb = new StringBuilder();
        for (String p : set) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(p);
        }
        ctx.getSharedPreferences(PREFS, 0).edit().putString(KEY_WATCHED, sb.toString()).apply();
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Bundle out = new Bundle();
        try {
            Set<String> set = watched(getContext());
            if ("watch".equals(method) && arg != null) {
                set.add(arg.trim());
                setWatched(getContext(), set);
                out.putString("result", "true");
            } else if ("unwatch".equals(method) && arg != null) {
                set.remove(arg.trim());
                setWatched(getContext(), set);
                out.putString("result", "true");
            } else if ("getWatched".equals(method)) {
                out.putString("result", android.text.TextUtils.join(",", set));
            } else {
                out.putString("result", "error: unknown method " + method);
            }
        } catch (Throwable t) {
            out.putString("result", "error: " + t);
        }
        return out;
    }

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
