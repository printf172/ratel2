package com.ratel.api;

import java.lang.reflect.Method;

/**
 * bridge 门面（sdk 内部操作，插件侧不可见的底层细节止于此）。
 * 语义：bridge——plugin-base 经本类转发到底层能力；底层桥持有类不出 sdk jar
 * （运行时由宿主 runtime dex 提供），本类对它的引用仅存在于字节码常量池，
 * 插件 javac 编译期无感知。
 */
public class i {

    private i() {
    }

    /** 语义：hookMethod(target, handler)——转发到底层能力接口。 */
    public static c.e a(Method target, c handler) {
        return h.a.a(target, handler);
    }

    /** 语义：nowUser()——当前虚拟环境用户。 */
    public static String b() {
        return h.b.a();
    }

    /** 语义：availableUserSet()——可用用户集合。 */
    public static java.util.Set<String> c() {
        return h.b.b();
    }

    /** 语义：switchEnv(userId)——切换用户（重启进程生效）。 */
    public static boolean d(String userId) {
        return h.b.c(userId);
    }

    /** 语义：removeUser(userId)——删除用户。 */
    public static boolean e(String userId) {
        return h.b.d(userId);
    }

    /** 语义：addUser(userId)——登记用户。 */
    public static boolean f(String userId) {
        return h.b.e(userId);
    }

    /** 语义：getVirtualEnvModel()——DISABLE / START_UP / INSTALL / MULTI。 */
    public static String g() {
        return h.b.f();
    }

    /** 语义：unhookMethod(target)——解绑方法上的 hook（Xposed 兼容层用）。 */
    public static boolean h(Method target) {
        return com.ratel.api.h.a.b(target);
    }

    /** 语义：invokeOriginalMethod(target, thisObject, args)——绕过 hook 调原方法。 */
    public static Object j(Method target, Object thisObject, Object[] args) throws Throwable {
        return com.ratel.api.h.a.d(target, thisObject, args);
    }

    /** 语义：hookConstructor(target, handler)。 */
    public static c.e k(java.lang.reflect.Constructor<?> target, c handler) {
        return com.ratel.api.h.a.e(target, handler);
    }

    /** 语义：unhookConstructor(target)。 */
    public static boolean l(java.lang.reflect.Constructor<?> target) {
        return com.ratel.api.h.a.f(target);
    }

    /** 语义：resetEnv()——一键新机。 */
    public static boolean m() {
        return h.b.g();
    }
}
