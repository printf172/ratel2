package de.robv.android.xposed;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * Xposed 兼容层：XposedHelpers 常用子集（反射辅助）。
 */
public final class XposedHelpers {

    private XposedHelpers() {
    }

    public static Class<?> findClass(String className, ClassLoader classLoader) {
        try {
            return Class.forName(className, false, classLoader);
        } catch (ClassNotFoundException e) {
            throw new NoClassDefFoundError(className);
        }
    }

    public static Class<?> findClassIfExists(String className, ClassLoader classLoader) {
        try {
            return Class.forName(className, false, classLoader);
        } catch (ClassNotFoundException e) {
            return null;
        }
    }

    // ---- 方法查找 ----

    public static Method findMethodExact(Class<?> clazz, String methodName, Object... parameterTypes) {
        Method m = findMethodExactOrNull(clazz, methodName, parameterTypes);
        if (m == null) {
            throw new NoSuchMethodError(clazz.getName() + "#" + methodName);
        }
        m.setAccessible(true);
        return m;
    }

    public static Method findMethodExact(String className, ClassLoader classLoader,
                                         String methodName, Object... parameterTypes) {
        return findMethodExact(findClass(className, classLoader), methodName, parameterTypes);
    }

    public static Method findMethodExactIfExists(Class<?> clazz, String methodName, Object... parameterTypes) {
        return findMethodExactOrNull(clazz, methodName, parameterTypes);
    }

    public static Constructor<?> findConstructorExact(Class<?> clazz, Object... parameterTypes) {
        Constructor<?> c = findConstructorExactOrNull(clazz, parameterTypes);
        if (c == null) {
            throw new NoSuchMethodError(clazz.getName() + ".<init>");
        }
        return c;
    }

    private static Constructor<?> findConstructorExactOrNull(Class<?> clazz, Object... parameterTypes) {
        for (Constructor<?> c : clazz.getDeclaredConstructors()) {
            if (matches(c.getParameterTypes(), parameterTypes)) {
                c.setAccessible(true);
                return c;
            }
        }
        return null;
    }

    private static Method findMethodExactOrNull(Class<?> clazz, String methodName, Object... parameterTypes) {
        for (Class<?> c = clazz; c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(methodName)) {
                    continue;
                }
                if (!matches(m.getParameterTypes(), parameterTypes)) {
                    continue;
                }
                m.setAccessible(true);
                return m;
            }
        }
        return null;
    }

    // ---- hook ----

    public static XC_MethodHook.Unhook findAndHookMethod(Class<?> clazz, String methodName,
                                                         Object... parameterTypesAndCallback) {
        XC_MethodHook callback = callbackOf(parameterTypesAndCallback);
        Object[] types = typesOf(parameterTypesAndCallback);
        return XposedBridge.hookMethod(findMethodExact(clazz, methodName, types), callback);
    }

    public static XC_MethodHook.Unhook findAndHookMethod(String className, ClassLoader classLoader,
                                                         String methodName,
                                                         Object... parameterTypesAndCallback) {
        return findAndHookMethod(findClass(className, classLoader), methodName, parameterTypesAndCallback);
    }

    public static XC_MethodHook.Unhook findAndHookMethodIfExists(Class<?> clazz, String methodName,
                                                                 Object... parameterTypesAndCallback) {
        XC_MethodHook callback = callbackOf(parameterTypesAndCallback);
        Method m = findMethodExactOrNull(clazz, methodName, typesOf(parameterTypesAndCallback));
        if (m == null) {
            XposedBridge.log("findAndHookMethodIfExists: 方法不存在 " + clazz.getName() + "#" + methodName);
            return null;
        }
        return XposedBridge.hookMethod(m, callback);
    }

    /** 构造器 hook（Xposed API）。 */
    public static XC_MethodHook.Unhook findAndHookConstructor(Class<?> clazz,
                                                              Object... parameterTypesAndCallback) {
        XC_MethodHook callback = callbackOf(parameterTypesAndCallback);
        Object[] types = typesOf(parameterTypesAndCallback);
        return XposedBridge.hookMethod(findConstructorExact(clazz, types), callback);
    }

    private static XC_MethodHook callbackOf(Object[] parameterTypesAndCallback) {
        if (parameterTypesAndCallback == null || parameterTypesAndCallback.length == 0
                || !(parameterTypesAndCallback[parameterTypesAndCallback.length - 1] instanceof XC_MethodHook)) {
            throw new IllegalArgumentException("最后一个参数必须是 XC_MethodHook 回调");
        }
        return (XC_MethodHook) parameterTypesAndCallback[parameterTypesAndCallback.length - 1];
    }

    private static Object[] typesOf(Object[] parameterTypesAndCallback) {
        Object[] types = new Object[parameterTypesAndCallback.length - 1];
        System.arraycopy(parameterTypesAndCallback, 0, types, 0, types.length);
        return types;
    }

    // ---- 字段 ----

    public static Field findField(Class<?> clazz, String fieldName) {
        for (Class<?> c = clazz; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(fieldName);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldError(clazz.getName() + "#" + fieldName);
    }

    public static Object getObjectField(Object obj, String fieldName) {
        try {
            return findField(obj.getClass(), fieldName).get(obj);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static void setObjectField(Object obj, String fieldName, Object value) {
        try {
            findField(obj.getClass(), fieldName).set(obj, value);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static int getIntField(Object obj, String fieldName) {
        try {
            return findField(obj.getClass(), fieldName).getInt(obj);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static void setIntField(Object obj, String fieldName, int value) {
        try {
            findField(obj.getClass(), fieldName).setInt(obj, value);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static boolean getBooleanField(Object obj, String fieldName) {
        try {
            return findField(obj.getClass(), fieldName).getBoolean(obj);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static void setBooleanField(Object obj, String fieldName, boolean value) {
        try {
            findField(obj.getClass(), fieldName).setBoolean(obj, value);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static Object getStaticObjectField(Class<?> clazz, String fieldName) {
        try {
            return findField(clazz, fieldName).get(null);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static void setStaticObjectField(Class<?> clazz, String fieldName, Object value) {
        try {
            findField(clazz, fieldName).set(null, value);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    // ---- 反射调用 ----

    public static Object callMethod(Object obj, String methodName, Object... args) {
        try {
            Method m = findMethodByArgs(obj.getClass(), methodName, args);
            return m.invoke(obj, args);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static Object callStaticMethod(Class<?> clazz, String methodName, Object... args) {
        try {
            Method m = findMethodByArgs(clazz, methodName, args);
            return m.invoke(null, args);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static Method findMethodByArgs(Class<?> clazz, String methodName, Object[] args) {
        for (Class<?> c = clazz; c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(methodName) || m.getParameterTypes().length != args.length) {
                    continue;
                }
                m.setAccessible(true);
                return m;
            }
        }
        throw new NoSuchMethodError(clazz.getName() + "#" + methodName + "/" + args.length + "参");
    }

    public static <T> T newInstance(Class<T> clazz, Object... args) {
        try {
            Class<?>[] types = new Class<?>[args.length];
            for (int i = 0; i < args.length; i++) {
                types[i] = args[i] == null ? Object.class : args[i].getClass();
            }
            Constructor<T> ctor = clazz.getDeclaredConstructor(types);
            ctor.setAccessible(true);
            return ctor.newInstance(args);
        } catch (NoSuchMethodException e) {
            throw new RuntimeException("newInstance: 无匹配构造 " + clazz.getName(), e);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    // ---- 类型匹配 ----

    private static boolean matches(Class<?>[] declared, Object[] expected) {
        if (declared.length != expected.length) {
            return false;
        }
        for (int i = 0; i < declared.length; i++) {
            Object e = expected[i];
            if (e instanceof Class) {
                if (!declared[i].equals(e)) {
                    return false;
                }
            } else {
                Class<?> tc = primitiveOf(String.valueOf(e));
                if (tc != null) {
                    if (!declared[i].equals(tc)) {
                        return false;
                    }
                } else if (!declared[i].getName().equals(String.valueOf(e))) {
                    return false;
                }
            }
        }
        return true;
    }

    private static Class<?> primitiveOf(String name) {
        switch (name) {
            case "boolean":
                return boolean.class;
            case "byte":
                return byte.class;
            case "char":
                return char.class;
            case "short":
                return short.class;
            case "int":
                return int.class;
            case "long":
                return long.class;
            case "float":
                return float.class;
            case "double":
                return double.class;
            default:
                return null;
        }
    }
}
