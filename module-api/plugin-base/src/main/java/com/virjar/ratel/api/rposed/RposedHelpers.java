package com.virjar.ratel.api.rposed;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Set;

import de.robv.android.xposed.XposedHelpers;

/**
 * Rposed 兼容层：RposedHelpers 常用子集（反射辅助委托 XposedHelpers 实现）。
 */
public final class RposedHelpers {

    private RposedHelpers() {
    }

    public static Class<?> findClass(String className, ClassLoader classLoader) {
        return XposedHelpers.findClass(className, classLoader);
    }

    public static Class<?> findClassIfExists(String className, ClassLoader classLoader) {
        return XposedHelpers.findClassIfExists(className, classLoader);
    }

    public static Method findMethodExact(Class<?> clazz, String methodName, Object... parameterTypes) {
        return XposedHelpers.findMethodExact(clazz, methodName, parameterTypes);
    }

    public static Method findMethodExact(String className, ClassLoader classLoader,
                                         String methodName, Object... parameterTypes) {
        return XposedHelpers.findMethodExact(className, classLoader, methodName, parameterTypes);
    }

    public static Method findMethodExactIfExists(Class<?> clazz, String methodName,
                                                 Object... parameterTypes) {
        return XposedHelpers.findMethodExactIfExists(clazz, methodName, parameterTypes);
    }

    public static java.lang.reflect.Constructor<?> findConstructorExact(Class<?> clazz,
                                                                        Object... parameterTypes) {
        return XposedHelpers.findConstructorExact(clazz, parameterTypes);
    }

    // ---- hook ----

    public static RC_MethodHook.Unhook findAndHookMethod(Class<?> clazz, String methodName,
                                                         Object... parameterTypesAndCallback) {
        RC_MethodHook callback = callbackOf(parameterTypesAndCallback);
        Object[] types = typesOf(parameterTypesAndCallback);
        return RposedBridge.hookMethod(XposedHelpers.findMethodExact(clazz, methodName, types), callback);
    }

    public static RC_MethodHook.Unhook findAndHookMethod(String className, ClassLoader classLoader,
                                                         String methodName,
                                                         Object... parameterTypesAndCallback) {
        return findAndHookMethod(findClass(className, classLoader), methodName, parameterTypesAndCallback);
    }

    public static RC_MethodHook.Unhook findAndHookMethodIfExists(Class<?> clazz, String methodName,
                                                                 Object... parameterTypesAndCallback) {
        RC_MethodHook callback = callbackOf(parameterTypesAndCallback);
        Method m = XposedHelpers.findMethodExactIfExists(clazz, methodName, typesOf(parameterTypesAndCallback));
        if (m == null) {
            RposedBridge.log("findAndHookMethodIfExists: 方法不存在 " + clazz.getName() + "#" + methodName);
            return null;
        }
        return RposedBridge.hookMethod(m, callback);
    }

    /** 构造器 hook（1.x API）。 */
    public static RC_MethodHook.Unhook findAndHookConstructor(Class<?> clazz,
                                                              Object... parameterTypesAndCallback) {
        RC_MethodHook callback = callbackOf(parameterTypesAndCallback);
        Object[] types = typesOf(parameterTypesAndCallback);
        return RposedBridge.hookMethod(
                XposedHelpers.findConstructorExact(clazz, types), callback);
    }

    public static Set<RC_MethodHook.Unhook> hookAllMethods(Class<?> clazz, String methodName,
                                                           RC_MethodHook callback) {
        return RposedBridge.hookAllMethods(clazz, methodName, callback);
    }

    public static Set<RC_MethodHook.Unhook> hookAllMethodsSafe(Class<?> clazz, String methodName,
                                                               RC_MethodHook callback) {
        return RposedBridge.hookAllMethodsSafe(clazz, methodName, callback);
    }

    public static Set<RC_MethodHook.Unhook> hookAllConstructors(Class<?> clazz, RC_MethodHook callback) {
        return RposedBridge.hookAllConstructors(clazz, callback);
    }

    private static RC_MethodHook callbackOf(Object[] parameterTypesAndCallback) {
        if (parameterTypesAndCallback == null || parameterTypesAndCallback.length == 0
                || !(parameterTypesAndCallback[parameterTypesAndCallback.length - 1] instanceof RC_MethodHook)) {
            throw new IllegalArgumentException("最后一个参数必须是 RC_MethodHook 回调");
        }
        return (RC_MethodHook) parameterTypesAndCallback[parameterTypesAndCallback.length - 1];
    }

    private static Object[] typesOf(Object[] parameterTypesAndCallback) {
        Object[] types = new Object[parameterTypesAndCallback.length - 1];
        System.arraycopy(parameterTypesAndCallback, 0, types, 0, types.length);
        return types;
    }

    // ---- 字段 ----

    public static Field findField(Class<?> clazz, String fieldName) {
        return XposedHelpers.findField(clazz, fieldName);
    }

    public static Object getObjectField(Object obj, String fieldName) {
        return XposedHelpers.getObjectField(obj, fieldName);
    }

    public static void setObjectField(Object obj, String fieldName, Object value) {
        XposedHelpers.setObjectField(obj, fieldName, value);
    }

    public static int getIntField(Object obj, String fieldName) {
        return XposedHelpers.getIntField(obj, fieldName);
    }

    public static void setIntField(Object obj, String fieldName, int value) {
        XposedHelpers.setIntField(obj, fieldName, value);
    }

    public static boolean getBooleanField(Object obj, String fieldName) {
        return XposedHelpers.getBooleanField(obj, fieldName);
    }

    public static void setBooleanField(Object obj, String fieldName, boolean value) {
        XposedHelpers.setBooleanField(obj, fieldName, value);
    }

    public static Object getStaticObjectField(Class<?> clazz, String fieldName) {
        return XposedHelpers.getStaticObjectField(clazz, fieldName);
    }

    public static void setStaticObjectField(Class<?> clazz, String fieldName, Object value) {
        XposedHelpers.setStaticObjectField(clazz, fieldName, value);
    }

    // ---- 反射调用 ----

    public static Object callMethod(Object obj, String methodName, Object... args) {
        return XposedHelpers.callMethod(obj, methodName, args);
    }

    public static Object callStaticMethod(Class<?> clazz, String methodName, Object... args) {
        return XposedHelpers.callStaticMethod(clazz, methodName, args);
    }

    public static <T> T newInstance(Class<T> clazz, Object... args) {
        return XposedHelpers.newInstance(clazz, args);
    }
}
