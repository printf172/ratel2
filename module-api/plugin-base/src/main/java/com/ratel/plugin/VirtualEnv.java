package com.ratel.plugin;

import com.ratel.api.i;

import java.util.Set;

/**
 * 虚拟环境 / 一机多号语义门面（1.x VirtualEnv 的 2.0 版本）。
 *
 * <p>模型走项目配置 project.yaml 的 virtualEnvModel（DISABLE / START_UP / INSTALL / MULTI），
 * MULTI 下可用本类查询与切换用户。切换用户会重启宿主进程。</p>
 */
public final class VirtualEnv {

    private VirtualEnv() {
    }

    /** 当前用户 id，仅 MULTI 模式有效，否则 null。 */
    public static String currentUser() {
        return i.b();
    }

    /** 可用用户集合，仅 MULTI 模式有效。 */
    public static Set<String> availableUsers() {
        return i.c();
    }

    /** 切换用户（重启进程生效）。 */
    public static boolean switchUser(String userId) {
        return i.d(userId);
    }

    /** 删除用户（不能删除当前用户）。 */
    public static boolean removeUser(String userId) {
        return i.e(userId);
    }

    /** 登记用户。 */
    public static boolean addUser(String userId) {
        return i.f(userId);
    }

    /** 当前模型：DISABLE / START_UP / INSTALL / MULTI。 */
    public static String model() {
        return i.g();
    }

    /** 一键新机：清空当前用户数据并重置设备环境（指纹重新生成，重启进程生效）。 */
    public static boolean resetEnv() {
        return i.m();
    }
}
