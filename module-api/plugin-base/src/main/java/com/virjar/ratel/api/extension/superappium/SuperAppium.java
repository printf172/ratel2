package com.virjar.ratel.api.extension.superappium;


public class SuperAppium {
    public static final String className = "className";
    public static final String baseClassName = "baseClassName";
    public static final String hint = "hint";
    public static final String mUri = "mUri";
    public static final String text = "text";
    public static final String clickable = "clickable";
    public static final String contentDescription = "contentDescription";
    public static final String enable = "enable";
    public static final String focusable = "focusable";
    public static final String id = "id";
    public static final String longClickable = "longClickable";
    public static final String packageName = "packageName";
    public static final String selected = "selected";
    public static final String index = "index";
    public static final String hash = "hash";
    public static final String visible = "visible";
    public static final String shown = "shown";

    public static String TAG = "SuperAppium";

    /** 宿主 Context（模块可显式赋值；未赋值时从 ActivityThread 懒加载）。 */
    public static android.content.Context sContext;

    /** 获取宿主 Context（懒加载，先看 sContext）。 */
    public static android.content.Context context() {
        if (sContext != null) {
            return sContext;
        }
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = at.getMethod("currentActivityThread").invoke(null);
            Object app = at.getMethod("getApplication").invoke(thread);
            if (app instanceof android.content.Context) {
                sContext = (android.content.Context) app;
            }
        } catch (Throwable ignored) {
        }
        return sContext;
    }
}
