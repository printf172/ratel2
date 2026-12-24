package com.virjar.ratel.api.rposed.callbacks;

import android.os.Bundle;

import java.io.Serializable;
import java.util.HashMap;
import java.util.Map;

/**
 * Rposed 兼容层：回调基类（优先级 + Param）。
 */
public abstract class RCallback implements Comparable<RCallback> {

    public static final int PRIORITY_DEFAULT = 50;
    public static final int PRIORITY_LOWEST = -10000;
    public static final int PRIORITY_HIGHEST = 10000;

    public final int priority;

    public RCallback() {
        this.priority = PRIORITY_DEFAULT;
    }

    public RCallback(int priority) {
        this.priority = priority;
    }

    /** 回调参数基类（extra 兼容 Bundle，另提供任意对象存储）。 */
    public static abstract class Param {
        public Object[] callbacks;
        public Bundle extra;
        private Map<String, Object> objects;

        protected Param() {
        }

        public synchronized Bundle getExtra() {
            if (extra == null) {
                extra = new Bundle();
            }
            return extra;
        }

        public synchronized Object getObjectExtra(String key) {
            if (objects != null && objects.containsKey(key)) {
                return objects.get(key);
            }
            if (extra == null) {
                return null;
            }
            Serializable value = extra.getSerializable(key);
            return value instanceof Serializable ? value : null;
        }

        public synchronized void setObjectExtra(String key, Object value) {
            if (objects == null) {
                objects = new HashMap<>();
            }
            objects.put(key, value);
        }
    }

    @Override
    public int compareTo(RCallback other) {
        if (other.priority != this.priority) {
            return other.priority - this.priority;
        }
        return Integer.compare(System.identityHashCode(this), System.identityHashCode(other));
    }
}
