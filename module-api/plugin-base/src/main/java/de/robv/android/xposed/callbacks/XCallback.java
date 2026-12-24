package de.robv.android.xposed.callbacks;

/**
 * Xposed 兼容层：回调优先级常量（Xposed API 最小兼容）。
 */
public abstract class XCallback {

    public static final int PRIORITY_LOWEST = -10000;
    public static final int PRIORITY_LOW = -1000;
    public static final int PRIORITY_DEFAULT = 50;
    public static final int PRIORITY_HIGH = 1000;
    public static final int PRIORITY_HIGHEST = 10000;

    public final int priority;

    public XCallback() {
        this.priority = PRIORITY_DEFAULT;
    }

    public XCallback(int priority) {
        this.priority = priority;
    }
}
