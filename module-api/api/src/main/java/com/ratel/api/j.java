package com.ratel.api;

import java.util.Set;

/**
 * 虚拟环境能力（runtime 实现并经 h 桥注入）。语义：VirtualEnv。
 *
 * <p>方法：a=nowUser / b=availableUserSet / c=switchEnv / d=removeUser /
 * e=addUser / f=virtualEnvModel。</p>
 */
public interface j {

    /** 语义：nowUser()——当前用户 id，仅 MULTI 模式有效，否则 null。 */
    String a();

    /** 语义：availableUserSet()——可用用户集合，仅 MULTI 模式有效。 */
    Set<String> b();

    /** 语义：switchEnv(userId)——切换用户（重启进程生效）；成功返回 true。 */
    boolean c(String userId);

    /** 语义：removeUser(userId)——删除用户（不能删当前用户）。 */
    boolean d(String userId);

    /** 语义：addUser(userId)——登记用户。 */
    boolean e(String userId);

    /** 语义：getVirtualEnvModel()——DISABLE / START_UP / INSTALL / MULTI。 */
    String f();

    /** 语义：resetEnv()——一键新机：清空当前用户数据并重置设备环境（重启进程生效）。 */
    boolean g();
}
