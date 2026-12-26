package com.ratel.runtime;

import java.lang.reflect.Method;

/**
 * native 方法宿主（libratel.so：LSPlant + Dobby）。
 * RegisterNatives 动态注册（RatelJNI 传本类运行时真实名——R8 混淆后依然可寻），
 * 方法名经注册表按名匹配故不可混淆（proguard keep native methods）。
 * 本类不进 api：插件可见层只有能力抽象（RatelHook/b 桥）。
 */
final class Natives {

    private Natives() {
    }

    static native boolean nativeInit();

    static native Object nativeHookMethod(Method target, Object hooker, Method callback);

    static native boolean nativeUnhook(Method target);

    /** 构造器 hook（LSPlant 支持 java.lang.reflect.Constructor）。 */
    static native Object nativeHookConstructor(java.lang.reflect.Constructor<?> target,
                                               Object hooker, Method callback);

    static native boolean nativeUnhookConstructor(java.lang.reflect.Constructor<?> target);

    static native boolean nativeDeoptimize(Method method);

    /** 调用模块 so 的 ratel_module_init 入口（传 native API 表；so 已由 System.load 加载）。 */
    static native boolean nativeModuleInit(String soPath);

    /** 文件级重定向（crcBypass）：open(origPath) 实际打开 newPath。 */
    static native boolean nativeRedirectFile(String origPath, String newPath);

    /** 目录级重定向（一机多号）：fromDir 前缀下的访问映射到 toDir。 */
    static native boolean nativeRedirectDir(String fromDir, String toDir);

    /** 白名单前缀：命中路径不参与重定向（runtime 自身目录等）。 */
    static native boolean nativeWhitelistDir(String path);

    /** 系统属性伪装（__system_property_get）；value 传 null 表示清除。 */
    static native boolean nativeSetFakeProperty(String name, String value);

    /** 文件 mtime 伪装（stat/lstat/fstatat 命中 path 时返回 mtime）。 */
    static native boolean nativeSetFakeMtime(String path, long mtime);

    /** 重定向豁免（runtime 内部读 patched apk 时挂起重定向）。 */
    /** 内联 svc 裸 syscall 守护（svc→brk + SIGTRAP handler，arm64；拦截路径类系统调用）。 */
    static native boolean nativeEnableSyscallGuard();

    static native boolean nativeRedirectSuspend();

    static native boolean nativeRedirectResume();

    /** MULTI：把当前用户数据目录的顶层项映射为 /data/data/<pkg>/ 下的软链，供 app_process 子进程访问。 */
    static native boolean nativeSyncUserSymlinks(String pkg, String dataRoot);

    /** native 函数级 trace：hook lib!symbol，日志 tag RatelNativeTrace；返回 slot（-1 失败）。 */
    static native int nativeAddNativeTrace(String lib, String symbol);
}
