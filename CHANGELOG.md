# Changelog

本文件记录 `restore-1x` 分支的改动：在 ratel 2.0 上恢复 ratel 1.x 被砍能力。
设计、差距分析、剩余项见 [docs/restore-1x-features.md](docs/restore-1x-features.md)。

## [2026-12-26] 真机验证：HyperOS 无 SIM adb install 生效；Android 14 e2e；32 位运行时踩到 Dobby arm32 重定位坑

- **设备**：Redmi 22011211C（matisse），HyperOS OS1.0 / Android 14 / API 34，Magisk root，
  SIM 状态 ABSENT；LSPosed(zygisk_lsposed)、LSPatch 已装。`adb devices` 序列号
  `6T7D7PDITKNNBUPF`。
- **无 SIM adb install 实测通过**：`ratel fix-adb-install -s <serial>` 设置
  `persist.security.adbinstall=1`、`persist.security.adbinput=1`，并在
  `/data/data/com.miui.securitycenter/shared_prefs/remote_provider_preferences.xml` 中把
  `security_adb_install_enable` 置 true（OS1.0；HyperOS 4 的
  `permcenter_install_intercept_enabled=false` 也保留），原地改写保留 inode/属主；
  之后 `adb install -r` 成功。命令修复了三个问题：忘记 `shell` 子命令、复杂脚本需
  单参数+base64 传给远端 shell、需同时处理 `security_adb_install_enable` 与
  `permcenter_install_intercept_enabled`；prefs 在 CE 锁定期间读不到，需设备解锁后执行。
- **Android 14 真机 e2e**：`e2e`（bootstrap/lsplant/module/crcBypass/资源重建等）全过；
  `e2eVenv` 全链通过（签名代理新断言、跨用户设备指纹、apk mtime/安装时间、native syscall 重定向、
  内联 svc 重定向、一键新机等全部 PASS）。
- **32 位（armeabi-v7a）实测**：
  - 通过 `ratelBuild` 产物含 v7a `libratel.so`/`libnativemodule.so`；真机快手 14.11.30
    (32 位) DISABLE 模式可正常启动到 HomeActivity，LSPlant/模块 hook/签名代理/onResume 正常；
  - MULTI 模式启动崩溃 SIGSEGV（pc 在 ashmem 映射）：用独立 32 位程序复现，根因是
    **Dobby 在 arm32 上 hook bionic `faccessat` 后调用 orig 会崩溃**（`access`/`openat`
    hook 正常）；已做两处处理：DobbyHook 重定位失败时不再假装成功（ratel patch），
    以及 arm32 暂不 hook `faccessat`（保留 `access`；`libc access` 内部调用未 hook 的
    faccessat 可工作）。
  - **32 位 MULTI 真机复测通过**：快手 14.11.30 重打包版 MULTI 正常到 HomeActivity，
    envMock 安装成功，无崩溃；`multiUserStatus`/`addUser`/`switchEnv` 正常，default_0/user_1
    的 OAID 派生 serial 不同（J3qpDUeyBpFL vs r0W1WojlmAbf）；切换用户后重启进程能进入 user_1。
  - 已知问题：快手安全 SDK 持续打 `KSException: KWSecurity ... dont Init` / `apkmd5[...]`
    警告，偶发 `com.kwai.framework.security` 后台线程 NPE；说明其风控 SDK 未初始化/检测到
    重打包或 root，后续需要风控/反检测专项。32 位直调 `faccessat` 的路径重定向仍缺失。
- **UniXposed 真机验证**：新版 debug APK 装入真机；LSPosed 管理器（org.lsposed.manager）
  通过 root `pm install -r` 安装（MIUI 会对 adb install 报 USER_RESTRICTED；先跑
  `ratel fix-adb-install` 可解，必要时每次安装前重跑）。LSPosed 中启用模块 "milk" 并勾选
  Quark 作用域后，Quark 日志出现 `DOUYIN-HOOK: start hook: com.quark.browser`、
  `Application onCreate called`、`Saved classLoader to model`，说明新版模块可由 LSPosed 正常加载。
- **设备屏幕与连接**：已设置 `screen_off_timeout=2147483647`、
  `stay_on_while_plugged_in=15`、`mStayOn=true` 防黑屏；出现问题期间设备反复掉线并反复弹
  「允许 USB 调试吗？」，已把主机 adb 公钥加入 `/data/misc/adb/adb_keys` 并点允许。
- **快手兼容提示**：本机快手包 targetSdkVersion=30（原版也是），HyperOS/Android 14 对其弹
  「此应用与最新版安卓不兼容」；adb 启动仍能进 HomeActivity。要彻底消除需升 targetSdk 或换
  新版本，非 ratel 重打包独有。
- **UniXposed**（另一个仓库）：完成现代化并构建出 debug/release APK（Sekiro 坐标迁移、
  fastjson→Gson、androidx.multidex、AGP/Gradle/JDK17/compileSdk35/targetSdk35/NDK28/CMake3.22、
  双 ABI 32/64 位 libpmm、移除 loadLibrary0 反射等）；新版 debug APK 已装入真机并由 LSPosed
  加载成功（见上）。
- **trace 项目调研**：新增 [docs/trace-integration.md](docs/trace-integration.md)（unidbg/
  MikuTrace/GumTrace/jnitrace/stackplz 等能力对比）；按用户确认，unidbg/ratel2/UniXposed
  三个项目保持独立、不互相集成；本地 unidbg fork 为 `/Users/wangjie/IdeaProjects/printf172/unidbg`，
  需在 209 服务器运行。
- **fix-adb-install 加固**：OS1.0 的 prefs 原本没有 `permcenter_install_intercept_enabled`，
  之前只改 `security_adb_install_enable` 时手机管家重启后会再次拦截。现在缺失时自动在
  `</map>` 前补写 `<boolean name="permcenter_install_intercept_enabled" value="false" />`，
  并保留原地改写。真机验证：执行后启动手机管家（pid 存在），连续 `adb install -r` 均成功，
  不再需要每次安装前重跑。
- **快手 KWSecurity / NPE 调查**：把原版 `origin.apk` 装到同一台设备对照——原版也初始化失败
  （`native errno[70117] msg[[]] me[100111]`），重打包版为
  `KWSecurity sync initialize report:[1] me[100103]`，`apkmd5` 按各自 APK 不同；说明不是
  ratel 重打包引入。HyperOS 弹的「此应用与最新版 Android 不兼容」经抓 UI 确认是系统
  `android` 弹窗（title=快手），原版同样出现，因快手 targetSdk=30。后台
  `com.kwai.framework.security` NPE 只在重打包版观察到一次，疑为 KWSecurity 初始化失败的
  下游；未找到 ratel 侧可修项。
- **UniXposed 业务 hook 开启并真机验证（原版应用，LSPosed 注入）**：
  - 打开 `MainHookLoader` 里按包名分发的业务 hook：微信 `hookTopStoryWebView`/
    `hookBizHistoryScroll`/`hookArticlePageForPermanentUrl`/`hookKanKanDatabaseContent`；
    小红书 `WxHandler.hookXhsRegister`；抖音 `DouyinResponseCapture.hook`。
  - LSPosed 模块 "milk" 作用域加入 com.tencent.mm / com.ss.android.ugc.aweme /
    com.xingin.xhs；三个原版应用均能启动且无 FATAL。
  - 微信：TopStoryJS/BizScroll/WxPerm/WxKanKan hook 安装成功；`[BizReq]` 子 hook 报
    `ClassNotFoundException com.tencent.xweb.WebViewClient`（该版本类名变了，暂未修）。
  - 抖音：`DouyinResponseCapture` 实际抓到响应并落盘
    `/sdcard/Android/data/com.ss.android.ugc.aweme/files/DouyinCapture/*.txt`；有
    `RetrofitMetrics.getUrl` NoSuchMethod 警告。
  - 小红书：找到 `com.xingin.tiny.internal.t` 并 hook `a(int,Object[])`，日志已打印 URL/
    请求头/byte[]/x-mini-gid/x-mini-s1 等返回值；原版小红书 9.16.0。
  - 误加到 TrustMeAlready 的微信/抖音作用域已恢复（该模块保持原 XHS 作用域）。
- **trace 集成（ratel2 内置，未引入外部项目）**：新增 `TraceRuntime.java`，`project.yaml`
  新增 `trace.enabled/classes/methods/stack`，构建期写入 `ratel-config.json`，运行时在 LSPlant
  就绪后延迟解析宿主类并用 hook 安装 before/after 回调，logcat tag `RatelTrace` 打印参数
  （byte[] 前 32 字节 hex）/返回值/异常/可选调用栈；类不存在最多重试 120s，带递归保护。
  **真机验证通过**（e2e-venv 工程，MainActivity.onCreate）：
  `trace: init classes=[...] methods=[onCreate, onResume]`、`hooks=1`、
  `RatelTrace: -> ...#onCreate args=[null]`、`<- ...#onCreate = null`。
  unidbg/MikuTrace 等外部工具保持独立。
- **Dobby arm32 根因修复（真机验证通过）**：`InstructionRelocationARM.cc` 的 Thumb1 条件分支
  重定位基址写成 0xe000（无条件 b），正确基址是 0xd000，导致 `faccessat` 这类短函数重定位后
  执行流错乱 SIGSEGV。已修复并移除 arm32 跳过 faccessat 的临时规避（恢复直调重定向）。
  32 位独立测试 RC=0、`faccessat /system=0`；快手 32 位 MULTI 装后正常到 HomeActivity。
- **小红书 hiddenapibypass 冲突修复（真机验证通过）**：小红书 9.60 自带
  `org.lsposed.hiddenapibypass.HiddenApiBypass`，runtime 前置 dex 覆盖它导致启动崩溃
  `NoSuchMethodError: No static method a(ZZZ)V`。修复：去掉 proguard 对
  `org.lsposed.hiddenapibypass.**` 的 keep，让 R8 整体混淆/重打包 runtime 内嵌的库
  （AAR consumer rules 保留 Helper$* 成员名）；`runtime.dex` 中已无该原始类名；重打包小红书
  9.60 启动到 `IndexActivityV2`，MULTI 正常。
- **真机重打包测试（原版已卸载，用户确认数据可丢）**：
  - 微信 8.0.81（arm64，MULTI）：装后到 WelcomeActivity，default_0 serial `sUCBsLwlzMLy`；
    切 user_1 后 serial `6xeCFkvaccKl`。切换瞬间旧进程出现一次 `[GT]ColdPool#11` SIGSEGV
    （需后续复现确认是否 WeChat 自身/切换竞争）。
  - 抖音 41.7.0（arm64，MULTI，syscallGuard=false）：到 SplashActivity，default_0 serial
    `rWzZFSXLu0yC`，user_1 `XBzjnqMkSjz2`，无 SafeMode/ANR；有正常的插件 ClassNotFound 警告。
  - 小红书 9.60.0（只有 armeabi-v7a，MULTI）：修复 hiddenapibypass 后到 IndexActivityV2，
    default_0 serial `pOOwyLXRhFWx`，user_1 `hEKTjGihPwb8`，v7a runtime/模块 so 加载正常。
  - 三应用切换用户均 (DeadObjectException 为切用户主动杀进程的预期返回)。
  - 未做：微信/抖音/快手重打包包未用最新 hiddenapibypass 混淆修复重建（只重建了小红书）；
    UniXposed 的 LSPosed 作用域仍指向 com.tencent.mm/com.ss.android.ugc.aweme/com.xingin.xhs，
    原版已卸载、现为 ratel 重打包包，可能被 LSPosed 同时注入，验证前应移除这几个作用域。
- **设备反复离线**：16:05 后 Redmi 多次从 USB/adb 消失（ioreg 只剩 SanDisk），真机测试只能
  趁在线窗口执行；脚本 `scripts/verify-device-2026-12-26.sh` 仍可作为回归入口。
- **真机补充（设备重连后）**：
  - 用最新 runtime 重装微信/抖音/快手并启动验证：微信到 WelcomeActivity（user_1，serial
    6xeCFkvaccKl）、抖音到 SplashActivity（user_1，XBzjnqMkSjz2）、快手 32 位 MULTI 到
    HomeActivity；均无启动崩溃。
  - UniXposed 在 LSPosed 的 `milk` 作用域已移除 com.tencent.mm / com.ss.android.ugc.aweme /
    com.xingin.xhs（原版已卸载，避免同时注入 ratel 包）；当前作用域仅剩自身与 quark。
  - 小红书 ratel 9.60：主进程可到 IndexActivityV2；但辅助进程
    `/system/bin/app_process32 com.xingin.tiny.daemon.e` 反复
    `ClassNotFoundException: com.xingin.tiny.daemon.e` / abort（原版 9.60 同环境 12s 内未见）。
    另外旧测试数据下曾出现 libart `Class::SetStatus` SIGILL，清数据重装后消失（疑似旧数据/状态）。
    这两项待后续定位，不影响主界面启动。
  - 微信切换用户瞬间旧进程偶发 `[GT]ColdPool#11` SIGSEGV（未稳定复现）。
- **小米兼容弹窗 + 应用隐私同意弹窗**：旧 targetSdk 应用（如快手 14.x targetSdk30）每次重启
  会弹系统「此应用与最新版 Android 不兼容」，点确定后有些应用还会弹自己的隐私协议
  （小红书/微信/抖音/快手等「同意」按钮），不点同意进不去。已把两种弹窗的自动处理加进
  `scripts/verify-device-2026-12-26.sh` 的 `auto_consent`（`--consent-only` 可单独跑）；
  真机实测 `--consent-only` 点掉小红书隐私同意后进入首页（"附近没有新笔记啦/登录查看更多精彩内容"）。
  自动化不要把这些弹窗误判为卡死/崩溃。
- **小红书 daemon 修复尝试（待真机验证）**：
  - 查明 XHS daemon 通过 `app_process32 /system/bin com/xingin.tiny.daemon.e` 启动，
    `CLASSPATH=/data/user/0/com.xingin.xhs/app_asserts/fd2x1e4e2x3f1v2b1s.dex`；MULTI 下真实文件
    在 `/data/data/.../files/ratel/users/<user>/data/app_asserts/...`，子进程没有 libc
    重定向所以 ClassNotFound。
  - 新增 `ChildProcessRedirect.java`：hook `ProcessBuilder.start()` 与 `Runtime.exec` 重载，
    翻译 command/environment/directory 里的逻辑路径；另在 `ratel_native.cpp` 增加
    execve/execv/execvp/execvpe/posix_spawn/posix_spawnp hook，翻译 argv/envp 路径。
  - 已编译并重建小红书包；**设备随后离线，尚未验证最终效果**。
- **待解决的 6 项当前状态**：
  1. 小红书 daemon：已实现双层 exec 路径翻译，待真机验证；
  2. 微信切用户 SIGSEGV：未复现、未修；
  3. 小红书旧数据 SIGILL：清数据重装可恢复，根因未定位；
  4. 快手 KWSecurity：原版同样失败（root/旧版本环境方向），未解；
  5. native 指令级 trace：仍未集成（ratel 内置仅 Java 方法级 trace）；
  6. UniXposed 未提交：已本地提交 `c0ab058`，但 GitHub 推送 SSL timeout，尚未推送成功。
- **小红书 daemon 进展（2026-12-26 晚）**：
  - daemon 由 native `app_process32` 启动，CLASSPATH 逻辑路径 `/data/user/0/com.xingin.xhs/app_asserts/fd2x...dex`；
    libc execve/posix_spawn hook 实测没有被触发（XHS 原生层可能直调 syscall），Java
    ProcessBuilder/Runtime.exec hook 也没触发。改为 app 进程内创建 **app_data_file 同上下文软链**
    `/data/data/com.xingin.xhs/app_asserts -> files/ratel/users/default_0/data/app_asserts`
    （`Natives.nativeSyncUserSymlinks` + 200ms 后台同步线程）。修复后 daemon **能加载
    `com.xingin.tiny.daemon.e` 类**（ClassNotFound 消失），但随后在 daemon 自己的
    `com.xingin.tiny.daemon.l.a` SIGSEGV；原版 9.60 同机 daemon 不崩。
  - 原版 XHS 同机也打印 `Bad JNI version passed to GetEnv: 1879114240`（不是 ratel 引入）。
  - 推荐页没网：怀疑与 daemon 崩溃/重打包签名自检有关（daemon 用 PackageManager 取
    PackageInfo/Signature 回传主进程；原版签名可用，ratel 版会拿到 ratel 开发证书）；
    原版与 ratel 版目前都未登录，未做登录态下推荐接口对照，结论待定。
  - 当前设备上装的是 ratel 9.60（最新 symlink 修复版）；TrustMeAlready 对 XHS 的 LSPosed
    作用域已移除。
- **快手 crcBypass（未彻底解决，更正）**：ratel 快手安全 SDK 原先读到重打包后的
  apkmd5（`22d302...`），KWSecurity 初始化失败后后台线程 `sja.a.b` NPE 反复杀进程。
  开 `crcBypass: true` 后 apkmd5 变回原版 `b4f7cc...`，NPE 消失；**但随后发现仍不可靠**：
  MULTI/纯 DISABLE 下都可能停在快手启动页 logo，偶尔清数据后首次能进首页（用户曾看到视频），
  重启后又卡启动页；日志仍有 KWSecurity `dont Init`（errno 70014/me100103）与大量
  `PluginDownloadException ... kCreateFileCheckFileSizeFail /data/user/0/.../app_DvaPlugin`。
  原版快手同机可正常进首页播放视频。当前临时把快手工程改为
  `crcBypass: true` + `virtualEnvModel: DISABLE`（未修好，只是试验配置），
  后续需查启动页卡住的插件/安全初始化问题。XHS 也试过 crcBypass（354M）不能解决
  daemon SIGSEGV，已恢复 false。
- **快手卡启动页的新发现（待修）**：抓 `kill -3` Java 线程栈，主线程在 Looper 空闲，但
  多个 `rtf-api-2-x` 网络线程全部阻塞在 `com.kuaishou.security.xgs.logic.base.c.b` 的锁上：
  线程 122 持有该锁并阻塞在 `c.g()` 的 `ConditionVariable.block()`，其它线程等 `c.b()` 锁
  → 网络请求永远不完成 → 启动页不撤（HomeActivity 在底下但被覆盖）。KWSecurity 仍
  `dont Init`（errno 70014/me100103），怀疑 xgs 初始化失败后 ConditionVariable 永远不 open。
  尝试 xgs 模块 hook `c.g` 跳过等待（before 设置 false），但新进程未打印 hook 触发日志，
  且进程随后退出，尚未验证成功。当前仍不解决。
- **trace 集成补全（native 函数级，真机验证）**：`project.yaml` 新增 `trace.native`（逗号分隔
  `lib!symbol`，最多 8 个），`TraceRuntime` 经 `Natives.nativeAddNativeTrace` 调
  `ratel_native.cpp` 的 Dobby inline hook；logcat `RatelNativeTrace` 打印寄存器参数/返回值
  （arm32 4 参、arm64/x86_64 8 参；整数/指针，不解析浮点/结构体）。真机 e2e：
  `trace: native libc.so!getpid slot=0`，实际打印 `-> [0] libc.so!getpid args=...` /
  `<- ... ret=869`。注意：hook 高频 libc（试过 clock_gettime）会让 Bootstrap 卡住，已改测
  getpid 验证；文档已标注优先 hook app 自己的 so。Java 方法 trace 仍保留；**逐指令级** trace
  仍用独立 unidbg/Frida Stalker。代码/文档已提交。
- **快手 xgs 死锁绕过（待真机验证）**：在快手测试模块新增 hook `android.os.ConditionVariable.block`：
  若当前调用栈含 `com.kuaishou.security.xgs.logic.base.c`，直接 `setResult(null)` 跳过等待，试图
  解除网络线程锁死、让启动页撤掉。已重新构建快手包（`/tmp/ratel_tests/ks/out/...apk`），
  但设备在安装前掉线，**尚未验证**。另外之前的 `c.g` hook 在真机日志中未见触发，原因待查。
- **快手 xgs 死锁 hook 未生效（2026-12-26 晚，待查）**：实际安装验证：模块里对
  `com.kuaishou.security.xgs.logic.base.c.g`、`c.b`、`android.os.ConditionVariable.block`
  三个 hook 均无触发日志（模块加载/Activity.onResume hook 正常），但线程栈仍显示 xgs
  `c.b` 持锁 + `c.g -> ConditionVariable.block` 死锁；怀疑类被 Robust/子 ClassLoader 重复加载、
  方法内联或 LSPlant 对该类 hook 失败。下一步：hook ClassLoader.loadClass 抓实际加载的 c 类再 hook，
  或从 `c.b` 的 `xt.b` 参数/`KXGSResult` 入手。设备当前仍卡启动页。
- **修复 module.apk/原生模块同大小不更新（关键）**：`Bootstrap.extractAsset` / `ModuleLoader.extractZipEntry`
  原来只比较文件大小，重打包模块大小相同就复用 `/data/data/<pkg>/files/ratel/module.apk` 旧文件，
  导致新加的 hook 永远不生效（快手 xgs hook 实测踩坑）。改为大小 + ZIP CRC32 校验，内容变了就重写。
  已重编 runtime/toolchain。真机重装 ratel 快手后需删一次旧 module.apk 或依赖本修复自动刷新。
- **快手 xgs 绕过新进展**：删除设备旧 module.apk 后，新模块 hook 生效；hook
  `com.kuaishou.security.xgs.export.b.a` 返回伪造 `KXGSResult(INVOKE_OK, byte[0])` 可**去掉启动页卡死、
  进入首页**，但首页提示“签名验证失败”，说明伪造空签名只能过启动、过不了服务端签名校验。已改回
  去掉伪造 hook、保留 c.b/c.g/ConditionVariable 绕过的包（待真机重连验证实际 xgs 链路）。
- **XHS app_asserts 硬链接方案（离线实现，待真机验证）**：`ratel_sync_symlinks_in_dir` 对
  `app_asserts` 特殊处理：不再建软链，而由 app 进程创建**真实目录**并把用户数据目录里的文件
  硬链接进去，使子进程看到的路径 `/data/user/0/com.xingin.xhs/app_asserts/fd2x...dex` 不发生
  symlink 解析。假设 daemon `l.a` SIGSEGV 与其判断自身 dex/classpath 路径有关；已重编 runtime。
  真机验证时需先 root 删除旧软链 `/data/data/com.xingin.xhs/app_asserts` 再启动让 watcher 重建。
- **回滚**：`fix-adb-install` 回退命令；Dobby 补丁/arm32 faccessat 跳过按文件回退。

## [2026-12-25] 修复签名代理误伤其它包；svc 守护改为 opt-in + 自停用；小米无 SIM adb 安装

- **签名代理 bug（我们自己的 bug）**：`SignatureProxy` 对**所有包**的
  `getPackageInfo` 都替换成宿主证书，导致 WebViewFactory 校验 WebView 包签名失败
  （抖音实测 WebView 初始化失败 → 崩溃恢复/SafeMode）。现只对 `packageName == 宿主包`
  的 PackageInfo 替换签名与安装时间；其它包（WebView provider、插件、系统组件）原样返回。
- **svc 守护冲突（我们自己的设计兼容问题）**：抖音 41.7.0 重打包 MULTI 下，main 等
  `NanoStorage` class 锁、LegoHandler 在 `libsafemode/libnpth` 的 pthread mutex、另一线程
  在 `art::SignalChain::Handler` 里等 npth mutex → ANR。根因是抖音 safemode/npth 自带
  SIGTRAP 信号栈，而我们的 svc→brk 假 SIGTRAP 被其接管/重入。处理：
  1. 新增 `project.yaml` `syscallGuard`（默认 **false**），envmock/MULTI 不再自动启用；
  2. 守护记录所有 brk 站点；后台每 200ms 检查 `sigaction(SIGTRAP)` 是否仍是自己的 handler，
     被接管则全部还原为 svc 并永久停用（`disable_guard_restore`）；
  3. e2eVenv 显式 `syscallGuard: true` 继续验证内联 svc 重定向。
  4. e2eVenv 增加签名代理回归断言：宿主包签名与 `android` 包签名必须不同（防再次误替换）。
- **小米无 SIM adb 安装**：新增 `ratel fix-adb-install [-s serial]`（需 root）：设置
  `persist.security.adbinstall=1` / `persist.security.adbinput=1`；HyperOS 额外原地改手机管家
  `remote_provider_preferences.xml` 的 `permcenter_install_intercept_enabled=false` 并
  force-stop 手机管家。原理参考 CHERWING/xiaomi_usb_security_bypass 与
  yanshen240-boop/hyperos-adb-install-fix；不 root 无法改 persist 属性（命令会提示）。
- **32 位 runtime（armeabi-v7a）**：`runtime` 增加 `armeabi-v7a` 构建（Dobby/LSPlant 32 位
  编译通过）；`Bootstrap`/`ModuleLoader` 改为按 `Process.is64Bit()` 选 ABI（64 位进程
  arm64/x86_64，32 位宿主 armeabi-v7a）；`ratel_jni.cpp` 的 libart ELF 解析由硬编码 Elf64
  改成 `ElfW`（32/64 位通用，默认 libart 路径按 __LP64__ 选 lib/lib64）；toolchain 注入 runtime
  so 与模块 CMake abiFilters 加 armeabi-v7a。小红书 9.60.0 / 快手 14.11.30 重打包产物已含
  `assets/ratel/lib/armeabi-v7a/libratel.so`（svc 守护在 32 位仍为 unsupported）。
- **验证**：runtime/toolchain 编译通过；SIGTRAP 冲突的根因来自其它会话留下的
  `/private/tmp/anr_now.txt`；本轮 adb 上只有其它会话在用的模拟器（未连接真机），
  WebView 修复 / svc 自停用 / 32 位真机运行均未实测，需真机回归。
- **回滚**：`SignatureProxy` 去掉 hostPackage 过滤（不推荐）；svc 守护删
  `syscallGuard`/`disable_guard_restore`；`fix-adb-install` 删除命令与文档。

## [2026-12-25] runtime R8 混淆包名隔离（修复与宿主混淆类冲突）

- **目标**：微信重打包后启动崩溃 `NoSuchFieldError: No field a ... in class Lj;`，
  原因是 runtime release R8 把内部实现类混淆到**默认包**（`La;`..`Lz;`、`La0;`..`Lz0;`），
  与宿主（微信）自己的单字母混淆类冲突，dex 合并时把宿主类静默替换（构建日志“替换 19 类”）。
- **改动**：`runtime/proguard-rules.pro` 增加 `-repackageclasses 'com.ratel.rt'`，混淆后的
  runtime 内部类统一带包名；`com.ratel.api.**`/入口/JNI/Provider 等 keep 项语义不变。
- **验证**：改后微信重打包构建“替换 1 类”（仅入口 Application 注入），安装启动到
  `WelcomeActivity`；MULTI 下 `switchEnv user_1` 生效（进程按 user_1 重启、数据目录隔离、
  serial 变化），切回 default_0 指纹恢复；`resetEnv` 生成新指纹。
  抖音重打包启动 `MainActivity`，MULTI 下 envmock + svc trap 守护生效（微信/字节的 app so
  包括 `libmetasec_ml.so` 218 处 svc 被改写），`addUser/switchEnv/resetEnv` 通过。
- **遗留**：豌豆荚下载的小红书 9.60.0、快手 14.11.30 仅含 `armeabi-v7a`，模拟器只有
  arm64-v8a 无法安装（原版也报 `INSTALL_FAILED_NO_MATCHING_ABIS`）；runtime 当前也只构建
  arm64-v8a/x86_64，32 位 app 需要补 armeabi-v7a runtime 与 32 位设备再测。
- **回滚**：删除 `runtime/proguard-rules.pro` 末尾的 `-repackageclasses 'com.ratel.rt'` 行并重建
  runtime/toolchain。

## [2026-12-25] 内联 svc 裸系统调用拦截（实验工具类）

- **目标**：补齐 libc hook / `syscall()` 包装覆盖不到的场景——风控 SDK 用内联汇编
  `svc #0` 直接进内核读 `/proc`、`/sdcard` 等，进程内 inline hook 抓不到。
- **改动**：新增 `runtime/src/main/cpp/syscall_guard.cpp`（随 envmock 启用）：
  扫描 app 自身非系统 so（排除 libratel.so）可执行段的 `svc #0`，改写为模块专属
  `brk #0x2A55`；SIGTRAP handler 读 ucontext 的 x8/x0..x5，对绝对路径类 syscall 套用现有
  redirect 规则后用 raw svc 转发并回写 x0；扫点在 envmock init、模块 native 加载后、
  后台每 500ms 扫 `/proc/self/maps`。JNI `nativeEnableSyscallGuard`，EnvMock 初始化末尾调用。
  测试侧 `examples/e2e-host/venv/jni/nativemodule.c` 增加内联 `svc(openat)` 写
  `/sdcard/ratel-venv-rawsvc.txt`，`Main.java`/`build.gradle.kts` 增加 step1/3/5/6 断言。
  修了测试模块切用户时 `onResume` 反复被同一 intent extra 触发导致杀进程-重启循环（removeExtra）。
- **调研结论**：seccomp 路线在 Android 多线程 app 不可用（API33 5.15：`NEW_LISTENER|TSYNC`
  EINVAL、每进程单 listener EBUSY、TRAP 进程内 handler 自拦、fork helper 破坏 `/proc/self`
  与 binder/hwbinder 的 fd 语义；app seccomp 策略禁 openat2/faccessat2）。参考项目：
  outflanknl/seccomp-notify-injection、ydah/seccomp-notify、Linux seccomp_unotify(2)。
  小红书 APK 未取得（apkpure/apkcombo/apkmirror 均连不通）；改成可复现的内联 svc 原生模块
  作为真实调用形态样本，不声称反编译了小红书。
- **影响**：API33 模拟器 `e2e` / `e2eVenv` / `e2eHot` / `e2eCtl` / `e2eXposed` / `e2eRposed` /
  `e2eManager` / `e2eSuperAppium` / `e2eInstall` 全过（e2eVenv step1/3/5/6 新增 rawsvc 断言）。
  限制：只支持 arm64；只拦 app 自身 so 的 svc；普通 libc 调用零额外开销；系统 so 不改写。
- **回滚**：删除 `syscall_guard.cpp` 并在 `EnvMock.init` 去掉 `nativeEnableSyscallGuard()` 调用
  （或还原本提交及 nativemodule/e2e 测试改动）；不涉及内核或外部依赖。

## [2026-12-24] 真机验证 + INSTALL 模式 + e2e 覆盖补齐

- **INSTALL 模式实现**（P1）：设备指纹持久化（跨启动稳定）；检测到重装（apk mtime 变化）
  时清空 app 数据（保留 `files/ratel/`、`lib/`）并重置指纹（`VirtualEnvRuntime` /
  `EnvMock`）；新增 `e2eInstall`（首次空数据 → 二次稳定保留 → `pm install -r` 重装清数据+新指纹）
- **e2e 覆盖补齐**：
  - `e2eCtl` 增 provider 断言：`updateHookStatus`、`getHotmoduleStatus`、`updateHotmoduleStatus`、
    `getScheduledTasks`、`cancelScheduledTasks`、`getSignatureOverride`
  - `e2eHot` 改 `adb reverse`（真机可用，不再依赖 10.0.2.2）
  - `e2eManager` 守护测试改 `killMe` 自杀 + pidof 轮询（真机/ROM 差异）
  - `installApk` 回退 root（`su -c 'pm install -r'`）；watchdog 增加 `startActivity` 回退
    （MIUI 拦截跨应用 provider 唤醒时仍可拉起）
- **manager UI 可点击化**：列表标注 `[守护中]`，点击进入详情页 `AppDetailActivity`（状态、
  环境模型按钮、一机多号用户列表/切换/删除/添加/禁用 API 开关、证书与假签名、热发/守护开关、
  定时任务、杀死进程、无障碍设置）；主界面有刷新与无障碍入口。不做旧版「候选应用改造/
  设备端重打包」与模块/证书在线仓库（架构不适用）
- **manager 界面美化**：hacker 终端风（暗底 + 等宽字体 + 绿色文字 + 细边框卡片 + 暗色
  Material 主题，`Ui.java` 统一控件工厂）
- **一键新机**：`resetEnv`（控制通道 + 模块 API `VirtualEnv.resetEnv()`）——清空当前用户数据
  + 重置设备指纹（删除 fake 目录，下次启动重新生成全部指纹），杀进程重启；MULTI 保留用户
  身份；manager 详情页「NEW DEVICE（一键新机）」按钮；e2eVenv step6 验证（用户不变、
  数据清空、指纹重置）；切用户/一键新机杀进程对齐 1.x `ProcessUtil.doKill`（先杀同 uid 其它
  进程再杀自己，多进程 app 整包退出）
- **envmock 风控加强**（对齐并超过 1.x envmock）：
  - 整机画像一致：`Build.*` 机型字段 + `ro.product.*`/`ro.build.*` 系统属性 + native 属性 +
    `/system/build.prop` 文件三处同步（8 套机型画像，每用户随机）
  - `Settings$NameValueCache.getStringForUser`（1.x 同款入口）+ `NameValueTable.getString`：
    android_id / bluetooth_address / advertising_id / oaid / pps_oaid / adb_enabled=0
  - `ro.debuggable=0`、USB 调试状态属性（1.x SystemPropertiesFake）
  - SIM 订阅列表（ISub：iccid/number/imsi）、基站 CellInfo/getCellLocation（cid/lac）、
    ILocationManager binder 定位、IPv6 末 3 字节扰动、`/dev/ashmem` boot_id 别名
  - OAID / 广告 ID：Settings 键 + 厂商 SDK（vivo/OPPO/华为/MTK MdidSdk）
  - e2eVenv 增加 Build/Settings/build.prop 跨用户/同用户/一键新机断言（真机通过）
- **参考 GitHub 伪装项目再加强**（DeviceSpoofLab-Hooks / DeviceResetSpoofer / AndroidFaker）：
  - fingerprint 的 Android 版本段对齐真实 `Build.VERSION.RELEASE`；Build TAGS/TYPE/USER/
    HOST/RADIO + IS_DEBUGGABLE/IS_EMULATOR/IS_USER 等标记
  - SystemProperties getInt/getBoolean/getLong 重载 + baseband 尾段伪装
  - 运营商（mccmnc/名称/国家）、蓝牙 MAC/名称、NetworkInterface.getHardwareAddress、
    WifiManager.getScanResults 清空（before 短路）、安装来源伪装 Play 商店（仅本 app）
  - StatFs Java 方法偏移（Android 17+ StructStatVfs 反射写失效的兜底）
  - e2eVenv 增断言（API 33 模拟器全套通过，含 e2eInstall/e2eVenv）
  - native 高级 hook：libc `syscall()` 包装转发（native 直调 syscall(2) 的路径类调用也走重定向）；
    e2eVenv nativemodule 用 syscall(openat) 写 /sdcard 并做跨用户/一键新机断言
  - 已知问题：API 37 预览模拟器上 File.delete(目录) 在 libc rmdir 处 SIGILL（fs hook 相关），
    resetEnv/START_UP/INSTALL 的目录清理在该镜像崩溃，待查（API 33/真机 API 31 正常）
- **真机验证**：Android 12（API 31，Xiaomi 22041216C，root）9 个 e2e 通过；其中 e2eManager
  的守护拉起因 MIUI 拦截跨应用唤醒（设备锁屏/未授「关联启动」）明确标 SKIP，其余断言通过
- **文档**：`docs/restore-1x-features.md` P2/P3/P5 标记 `[x]`；`docs/project-yaml.md` INSTALL 语义；
  `AGENTS.md` 真机注意与 e2e 命令

## [2026-12-24] 恢复 1.x 被砍能力（restore-1x）

- **一机多号**（P0+P1）
  - `project.yaml` 新增 `virtualEnvModel: DISABLE|START_UP|INSTALL|MULTI`（→ ratel-config.json）
  - native 目录级重定向 + 白名单（libc hook 覆盖 open/openat/stat/access/mkdir/unlink/rename/opendir 等）
  - 数据按用户隔离到 `files/ratel/users/<userId>/{data,de}/`；状态 `files/ratel/state.properties`
  - 模块 API：`com.ratel.api.j` + 桥 `h.b` + `com.ratel.plugin.VirtualEnv`
  - 验证：`e2eVenv`（MULTI 切换/隔离/回切）
- **envmock 设备伪装**（P2，分三切片）
  - 每用户 `DeviceFingerprint`（IMEI/MEID/IMSI/ICCID/手机号/serial/android_id/MAC/SSID/BSSID/定位/MediaDrm）
  - Java before-hook：TelephonyManager、Settings、Build.getSerial、SystemProperties、WifiInfo、
    LocationManager、MediaDrm、binder 代理层
  - native `__system_property_get` hook
  - `SystemClock.elapsedRealtime/elapsedRealtimeNanos` 每用户抖动（TimeFake 核心）
  - `PackageInfo.firstInstallTime/lastUpdateTime` 每用户偏移（install-time 伪装）
  - apk/lib 文件 mtime 伪装（native stat hook，每用户偏移）
  - VPN 隐藏（NetworkCapabilities / IConnectivityManager / NetworkInterface.getAll）+
    LinuxFileFake 子集（boot_id / 网卡地址 / soc serial 重定向）
  - SdcardFake（/sdcard、/storage/emulated/0、/mnt/sdcard 每用户隔离）+ SizeFake
    （ActivityManager.getMemoryInfo 内存总量、Os.statvfs f_blocks 偏移）
  - 验证：`e2eVenv`（指纹已伪装/跨用户不同/同用户稳定/定位/native 属性）
- **群控控制通道 + manager app**（P3）
  - 受管 app 注入 `content://<pkg>.ratel.control` provider（1.x AIDL 方法集）+ `com.ratel.managed` meta-data
  - `examples/manager`（com.ratel.manager）：扫描受管应用 + 操作对话框（状态/切换用户/增删用户/切换模型/杀进程）
  - 定时任务：runtime `TaskScheduler` + provider `scheduleTask`（switchEnv/addUser/removeUser/
    switchEnvModel/killMe/executeCmd）
  - 无障碍服务：`RatelAccessibilityService`（手势/全局动作，群控自动化入口）
  - 证书信息只读展示：`getStatus` 增 originCertCount / originCertSha256，manager 对话框展示
  - 证书写入管理：setSignatureOverride / clearSignatureOverride / getSignatureOverride /
    getAppSignatureSha256（state `signatureOverride` 持久化，SignatureProxy 运行时覆盖；
    重启进程后生效；manager 对话框「设置/清除假签名」）
  - 守护：`WatchDogService` + `ManagerControlProvider`（watch/unwatch/getWatched），
    对 watched app 定时 ping 控制 provider 保持/拉起进程
  - 验证：`e2eCtl`、`e2eManager`
- **云端热发**（P4）
  - `project.yaml` `hotModule.url` → 主进程异步拉取配置、下载校验落盘、下次启动加载
  - 启动即拉取 + 每 10 分钟定时刷新
  - 验证：`e2eHot`（Gradle 内 HttpServer + 模拟器 10.0.2.2）
- **Xposed / Rposed 兼容层**（P5，部分）
  - `de.robv.android.xposed.*` 最小 API + `com.virjar.ratel.api.rposed.*` 别名包
  - `invokeOriginalMethod`（经 LSPlant backup）已支持
  - 构造器 hook（api f.e / f.f、Natives nativeHookConstructor / nativeUnhookConstructor、
    Xposed/Rposed hookMethod / hookAllConstructors 支持 Constructor）
  - ModuleLoader 识别两种外部入口并回调；模块工程 proguard keep 兼容类
  - 验证：`e2eXposed`、`e2eRposed`
- **SuperAppium UI XPath 引擎**（P5）
  - plugin-base 源码树移植 146 个类（去 sekiro 子包；fastjson 改 org.json；最小 commons/inspect 兼容）
  - 工作区释放改为 plugin-base 源码清单（writeSourcesManifest → plugin-base-sources.txt）
  - 验证：`e2eSuperAppium`
- **验证矩阵**：API 37 模拟器全套 e2e 通过；API 33 模拟器全套 e2e 通过
  （e2e / e2eVenv / e2eHot / e2eCtl / e2eXposed / e2eRposed / e2eManager / e2eSuperAppium）
- **构建链修复**：toolchain `processResources` 跨项目 build 产物 VFS 快照可能判 UP-TO-DATE
  （jar 内嵌旧 runtime.dex）→ `outputs.upToDateWhen { false }` 强制每次执行；e2e 轮询加固
- **已知未恢复**（详见 docs/restore-1x-features.md §8）：仅 SuperAppium `sekiro/` 可选子包未移植
  （依赖外部 sekiro/fastjson，远程调试集成）。
