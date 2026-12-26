# 恢复 ratel 1.x 被砍功能 — 差距分析与移植方案

> 目的：梳理 ratel2 砍掉了 ratel-core 的哪些能力，以及要在 ratel2 上把它们（在一机多号、
> 群控、云端热发等场景下，Android 10+ 可用）恢复回来需要做什么。
> 参考仓库：`ratel-core`（旧版，平头哥 1.x）、本仓库 `ratel2`。

## 0. 一句话结论

ratel2 砍掉的不是一个两个开关，而是**旧版整条 on-device 生态**：虚拟环境/一机多号、
群控远程控制、云端热发、manager app，以及它们依赖的旧 hook 层与 API 生态。
旧版跑不了 Android 10+ 的根因是 `targetSdk 28` 时代的容器式实现（SandHook + native IO
重定向沙箱）。所以"恢复"的正确做法是**在 ratel2 已有基础设施（LSPlant / Dobby /
hiddenapibypass / 现有 native 文件重定向 / 模块加载）上重写这些功能**，而不是把旧类搬过来。

## 进度（restore-1x 分支）

- [x] **P0 基础设施**：runtime 内部 hook helper（Bootstrap 直接用 `Natives`）；运行时配置
  扩 `virtualEnvModel`（project.yaml → ratel-config.json）；native 目录重定向 + 白名单 +
  libc 文件 API 覆盖（open/openat/stat/lstat/fstatat/access/mkdir/unlink/rename/opendir …）；
  module-api 扩 `com.ratel.api.j`（虚拟环境）+ 桥 `h.b` + plugin-base `VirtualEnv`。
- [x] **P1 一机多号**：MULTI 数据隔离（`/data/user/0|/data/data|/data/user_de/0/<pkg>/`
  → `files/ratel/users/<uid>/{data,de}/`，`files/ratel/` 与 `lib/` 白名单）、用户切换（写状态 +
  杀进程）、add/remove user、START_UP 清数据；状态文件 `files/ratel/state.properties`。
  **一键新机**：`resetEnv`（清空当前用户数据 + 重置设备环境：删除 fake 指纹目录，下次启动
  重新生成全部指纹，杀进程重启；MULTI 保留用户身份，非 MULTI 清数据 + 删 fake）；模块 API
  `VirtualEnv.resetEnv()`；manager 详情页「NEW DEVICE（一键新机）」按钮。切换用户/一键新机杀进程
  对齐旧版 `ProcessUtil.doKill`：先杀同 uid 其它进程再杀自己（多进程 app 整包一起退出）。
  验收：`./gradlew :examples:e2e-host:e2eVenv` 全过（e2eVenv step6：数据清空 + 指纹重置 +
  用户不变；API 33/37 模拟器 + 真机 API 31）。
- [x] **P2 envmock**（设备指纹伪装）：
  - `DeviceFingerprint`：每用户一套稳定指纹（IMEI 通过 Luhn / MEID / IMSI / ICCID / 手机号 /
    serial / android_id / MAC），MULTI 持久化到 `<userDir>/fake/fingerprint.properties`，
    START_UP 每次启动重新生成；
  - `EnvMock`（LSPlant before-hook）：`TelephonyManager` 的 getImei/getDeviceId/getMeid/
    getSubscriberId/getSimSerialNumber/getLine1Number、`Settings.NameValueTable.getString`
    （android_id / bluetooth_address）、`Build.getSerial`、`SystemProperties.get`（serial 相关）、
    `WifiInfo.getMacAddress`；
  - e2eVenv 断言：指纹已伪装、不同用户不同、同用户重启稳定。
  - 第二切片（e2eVenv 增加定位断言）：`LocationManager.getLastKnownLocation/getLastLocation`
    返回假坐标（每用户持久化、跨用户不同/同用户稳定）；`WifiInfo.getSSID/getBSSID`；
    `MediaDrm.getPropertyByteArray(deviceUniqueId)`；binder 代理层
    （`IPhoneSubInfo$Stub$Proxy` / `IDeviceIdentifiersPolicyService$Stub$Proxy` /
    `ITelephony$Stub$Proxy` 的 String 返回方法按指纹替换）。
  - 第三切片：native 系统属性伪装——`__system_property_get` hook（`ratel_set_fake_property`，
    JNI `nativeSetFakeProperty`），EnvMock 下发 ro.serialno / ro.boot.serialno / ro.build.serial；
    e2eVenv 增加 native serial 断言（测试 native 模块直接调 `__system_property_get`）。
  - 第四切片：`SystemClock.elapsedRealtime/elapsedRealtimeNanos` 每用户抖动（0~60s，对齐
    1.x TimeFake 核心；e2eVenv 增加一致性断言）；热发刷新改为启动即拉取 + 每 10 分钟定时
    （对齐 1.x HotModuleManager 定时器）。
  - 第五切片：安装时间伪装——`PackageInfo.firstInstallTime/lastUpdateTime` 每用户 0~120s 偏移
    （SignatureProxy 的 getPackageInfo 拦截调用 EnvMock.patchPackageInfo）；老指纹文件缺字段时
    以 androidId 派生稳定回退值并回填落盘（避免抖动值漂移）。
  - 第六切片：文件 mtime 伪装——native `ratel_set_fake_mtime` + stat/lstat/fstatat 命中
    apk路径 / lib 目录时返回加偏移的 mtime（对齐 1.x fakeLibDir/fakeSourceDir）；
    e2eVenv 断言 apk lastModified 已伪装 / 跨用户不同 / 同用户稳定。
  - 第七切片：网络/文件特征——隐藏 VPN 痕迹（`NetworkCapabilities.hasTransport(TRANSPORT_VPN)`
    → false、`hasCapability(NET_CAPABILITY_NOT_VPN)` → true、`IConnectivityManager$Stub$Proxy.
    getNetworkCapabilities` 后处理移除 VPN、`NetworkInterface.getAll` 过滤虚拟网卡）；
    `LinuxFileFake` 子集（`/proc/sys/kernel/random/boot_id`、网卡 address、soc serial 重定向到
    每用户假文件）。验收：e2eVenv boot_id 已伪装/跨用户不同/同用户稳定。
  - 第八切片：SdcardFake（`/sdcard/`、`/storage/emulated/0/`、`/mnt/sdcard/` 重定向到每用户
    `<userDir>/sdcard/`，预建 `Android/data/<pkg>`）；SizeFake（`ActivityManager.getMemoryInfo`
    与 `IActivityManager$Stub$Proxy.getMemoryInfo` 内存总量加每用户偏移、`android.system.Os.
    statvfs` 的 `f_blocks` 加偏移）；e2eVenv 断言 sdcard 跨用户隔离/保留、内存总量与块数
    跨用户不同/同用户稳定。修复 toolchain `processResources` 跨项目 build 产物 VFS 快照
    判定 UP-TO-DATE 导致 jar 内嵌旧 runtime.dex 的问题（`outputs.upToDateWhen { false }`）。
  - 第九切片（风控加强，对齐并超过 1.x envmock）：
    - **整机画像一致**：`DeviceFingerprint` 增机型画像（8 套真实机型：brand/manufacturer/model/
      device/product/board/hardware/buildId/display/bootloader/fingerprint），同步改写
      `Build.*` 静态字段、`ro.product.*/ro.build.*` 系统属性（Java hook + native 属性表）与
      `/system/build.prop` 文件（旧版只改 serial；现在三处一致、整机换机）
    - **Settings 全路径**：`Settings$NameValueCache.getStringForUser`（旧版同款入口）+
      `NameValueTable.getString`：android_id / bluetooth_address / advertising_id /
      oaid / pps_oaid / adb_enabled=0
    - **系统属性**：ro.debuggable=0、persist.sys.usb.config=none、sys.usb.config/state=mtp
      （1.x SystemPropertiesFake）
    - **SIM 订阅**：`ISub$Stub$Proxy` getActiveSubscriptionInfoList/ForSimSlotIndex/
      getActiveSubscriptionInfo → SubscriptionInfo mIccId/mNumber/mSubscriberId/mImsi
    - **基站**：`ITelephony$Stub$Proxy.getAllCellInfo`（cid/lac/ci/tac）与 getCellLocation
      （Bundle / CellIdentityGsm）；**定位 binder**：`ILocationManager$Stub$Proxy` 返回 Location
      的方法
    - **网络**：IPv6 末 3 字节每用户稳定扰动（1.x NetworkMockController）
    - **OAID/广告 ID**：Settings 键 + 厂商 SDK（vivo IdentifierManager.getOAID /
      heytap OpenIDSDK.getOaid / 华为 AdvertisingIdClient.getAdvertisingIdInfo /
      bun MdidSdk.getOaid）
    - **文件**：`/dev/ashmem<假boot_id> → /dev/ashmem<真boot_id>` 别名（1.x LinuxFileFake）
    - 新字段（buildProfile/advertisingId/oaid/cid/lac）持久化；老指纹文件缺字段用 androidId
      hash 稳定回退并回填
    - e2eVenv 新增断言：Build/Settings/build.prop 跨用户不同、同用户稳定、一键新机后变化
  - 第十切片（参考 GitHub 开源伪装项目：DeviceSpoofLab-Hooks / DeviceResetSpoofer /
    AndroidFaker）：
    - 机型画像的 `Build.FINGERPRINT` 版本段对齐真实 `Build.VERSION.RELEASE`（修复
      "fingerprint 写 Android 13、Build.VERSION 是 12" 的可检测矛盾）；补齐 Build.TAGS/TYPE/
      USER/HOST/RADIO 与 IS_DEBUGGABLE/IS_EMULATOR/IS_USER/IS_USERDEBUG/IS_ENG
    - `SystemProperties.getInt/getBoolean/getLong` 重载 + baseband 尾段按用户改写
    - 运营商：`getNetworkOperator/getSimOperator/getNetworkOperatorName/getSimOperatorName/
      getSimCountryIso/getNetworkCountryIso`（11 套运营商画像，每用户稳定）
    - 蓝牙 `getAddress/getName`、`NetworkInterface.getHardwareAddress`（wlan/bt 假 MAC，
      其它非 lo 置零）、`WifiManager.getScanResults` 清空（before 短路，不依赖定位权限）
    - 安装来源：`getInstallerPackageName` / `InstallSourceInfo.getInstallingPackageName/
      getUpdateOwnerPackageName/getPackageSource` → Play 商店（仅本 app）
    - `StatFs` Java 方法偏移（Android 17+ 上 `StructStatVfs` 字段反射写入失效的兜底）
    - e2eVenv 增断言：版本一致/运营商/安装来源/扫描清空/网卡 MAC/蓝牙/SystemProperties 重载
    - 未采用（评估后放弃）：`Build.VERSION.SDK_INT` 改写（会改变 app/框架分支行为，风险高）、
      WebView JS 注入（navigator/GPU/screen）、Locale/时区、Sensor/Battery/Camera/InputDevice/
      Display 尺寸、AppSetID、eUICC、Account 列表、`/proc` 文件伪装
  - 第十一切片（native 高级 hook）：
    - libc `syscall()` 包装 hook：native 代码直接 `syscall(SYS_openat/stat/access/readlink/mkdir/
      unlink/rename/statx… )` 也经同一路径重定向（覆盖 native SDK 绕过 open/stat 等 libc 包装的直调）；
      e2eVenv 的 nativemodule 用 `syscall(openat)` 写 `/sdcard` 文件、Java 读回，并断言跨用户隔离
      与一键新机重置。
    - 原生模块 API（已有）：`ratel_module_init(api)` 提供 Dobby inline `hook/unhook`、
      `resolve(lib, symbol)`、`watch_library(name, cb)` —— 可对 app 的 native .so（例如风控 SDK
      的 so）任意符号下 hook，或 dlopen 时回调后再 hook。
    - 内联 svc 拦截（新增，arm64，**opt-in**）：`runtime/src/main/cpp/syscall_guard.cpp`
      在项目配置 `syscallGuard: true`（且 envmock 启用）时扫描 app 自身非系统 so（排除
      libratel.so）可执行段的 `svc #0`（0xD4000001），
      改写为 `brk #0x2A55`；SIGTRAP handler 从 ucontext 取 x8/x0..x5，对绝对路径类 syscall
      （openat/newfstatat/faccessat/readlinkat/statx/mkdirat/unlinkat/renameat/renameat2/
      openat2 等）套用同一 redirect 规则后用 raw svc 转发、回写 x0，PC+4 继续。扫描时机：
      envmock init、模块 native 加载后、后台线程扫 `/proc/self/maps`（前 5 秒 200ms，之后
      500ms）补偿运行期
      dlopen/System.load 的 app so。普通 libc 调用零开销（系统 libc 内 svc 未改写，由
      libc hook 覆盖）。e2eVenv 的 nativemodule 用内联 `svc(openat)` 写 `/sdcard`，断言跨
      用户隔离与一键新机重置。
    - 为什么没用 seccomp（API33 5.15 内核实测，供后续参考）：`NEW_LISTENER|TSYNC` 返回
      EINVAL，且每进程仅一个 listener（第二个 EBUSY），多线程 app 无法用 USER_NOTIF 覆盖
      所有线程；TSYNC+TRAP 的进程内 handler 自己也被 filter 拦（openat 递归）；fork helper
      又会破坏 `/proc/self` 与 `/dev/hwbinder` 等必须同进程打开的 fd 语义（实测 hwbinder
      mmap EINVAL）；app seccomp 策略也禁止 openat2/faccessat2（app 内直调被 SIGSYS 杀），
      handler 无法用它们绕过。参考实现：outflanknl/seccomp-notify-injection（USER_NOTIF+
      ADDFD）、ydah/seccomp-notify（Ruby 绑定）、Linux `seccomp_unotify(2)` / 内核 selftest；
      进程内 inline hook 路线参考 Frida/Dobby 社区。
    - 与宿主 SIGTRAP 信号栈的冲突（实测抖音 41.7.0，**默认关闭的直接原因**）：抖音的
      `libsafemode.so` / `libnpth.so` 自己安装 SIGTRAP 信号处理（字符串含 SIGTRAP /
      `enableSignalHandlerNative` / `npth_signal_init`），并在信号处理里拿 npth 的
      pthread mutex。本守护把 svc 改成 `brk` 产生的假 SIGTRAP 会被宿主信号栈接管，触发
      ANR 死锁（ANR 栈：main 等 `NanoStorage` class 锁，LegoHandler 在
      `libsafemode → libnpth → pthread_mutex_lock`，metasec-bg-handler 在
      `art::SignalChain::Handler` 里等 npth mutex）。因此默认关闭，按 app 显式打开；
      开启后后台线程每 200ms 检查 `sigaction(SIGTRAP)` 是否仍是本守护 handler，被接管就
      把所有 brk 还原回 svc 并永久停用（`disable_guard_restore`，已记录站点地址）。
      抖音这类带自带崩溃/安全模式信号 SDK 的 app 建议保持 `syscallGuard: false`
      （envmock/MULTI 文件重定向不依赖它）。e2eVenv 显式设置 `syscallGuard: true` 验证。
    - 限制：x86_64 未实现（ucontext 寄存器布局按 arm64）；只覆盖扫描到的 app so 里的 svc，
      系统 so/libc 内 svc 不改写（由 libc hook 覆盖）；加固壳对 svc 的混淆不处理；其它进程的
      系统调用不在进程内 hook 范围。
    - armeabi-v7a（32 位）运行时已构建：Bootstrap/ModuleLoader 按 `Process.is64Bit()` 选
      ABI，libart ELF 解析改 `ElfW`，toolchain 注入 v7a runtime 与模块 so。实测 32 位快手
      DISABLE 模式可启动；MULTI 模式踩到 Dobby arm32 重定位 bug（hook bionic `faccessat` 后
      调 orig 崩），已让 DobbyHook 在重定位失败时返回失败，并在 arm32 暂不 hook `faccessat`
      的 Dobby Thumb 条件分支重定位 bug（0xe000→0xd000）已修复，arm32 `faccessat` hook
      已恢复，真机独立测试与 32 位快手 MULTI 通过。快手 KWSecurity 初始化失败在原版 APK 上
      同样出现（原版 native errno 70117 / me100111，重打包版 me100103 report1），不是重打包
      回归；系统「此应用与最新版 Android 不兼容」弹窗对原版也会出现（targetSdk 30）。
      小红书 9.60 自带 `org.lsposed.hiddenapibypass`，runtime 内嵌版本由 R8 改名重打包
      （不 keep 类名）避免遮蔽，真机已能启动到 IndexActivityV2。
  - 待补：无（P2 所列项已覆盖）。
- [x] **P4 云端热发**：`project.yaml` `hotModule.url` → `ratel-config.json` hotModuleUrl；主进程
  异步拉取配置（沿用 1.x `{"status":0,"data":[{"fileHash","ossUrl","enable"}]}`），下载 +
  校验（含 xposed_init/native_init）落盘 `files/ratel/hot/modules/`，下次启动由 ModuleLoader
  加载全部热发模块（与 embed/dev 并存）。验收：`e2eHot`（宿主内 HTTP 服务 + 模拟器 10.0.2.2）
  全过。热发配置服务端需自建（旧 ratel.virjar.com 端点不在本仓库范围）。
- [x] **P3 manager app + 群控**：
  - 目标 app 注入 `content://<pkg>.ratel.control` 的 ContentProvider（exported，manifest 由
    toolchain `InjectControlProvider` 注入；runtime `RatelControlProvider`）；
  - 方法覆盖 1.x AIDL：getClientInfo / getStatus / multiUserStatus / switchEnv / addUser /
    removeUser / updateMultiEnvAPISwitchStatus / switchEnvModel / getHotmoduleStatus /
    updateHotmoduleStatus / killMe / executeCmd / updateHookStatus；
  - 验收：`e2eCtl`（adb `content call` 驱动：状态、executeCmd、switchEnv 重启后生效）全过。
  - manager app 轻量版（`examples/manager`，com.ratel.manager）：扫描带 `com.ratel.managed`
    meta-data（toolchain 注入，与 provider 同处）的受管应用；列表（守护中的 app 标
    `[守护中]`）；点击进入详情页 `AppDetailActivity`：状态（模型/用户/进程/证书指纹/假签名）、
    环境模型按钮（DISABLE/START_UP/INSTALL/MULTI）、一机多号用户列表（切换/删除/添加 +
    禁用 API 切换开关）、证书/假签名设置与清除、热发开关、守护开关、定时任务列表/添加/取消、
    杀死进程、无障碍服务设置；全部经 `<pkg>.ratel.control` provider 调用（守护集合走 manager
    自己的 control provider）；验收：`e2eManager`（manager 扫描到受管 app + 无障碍 + 守护
    watch 集合）全过 + 真机详情页冒烟（getStatus 成功渲染）。
  - 定时任务：runtime `TaskScheduler`（状态 `scheduledTasks`；控制通道 `scheduleTask` /
    `getScheduledTasks` / `cancelScheduledTasks`；action：switchEnv/addUser/removeUser/
    switchEnvModel/killMe/executeCmd；执行前先移除任务，避免杀进程后重启重复调度）。
    验收：`e2eCtl` 断言调度 `switchEnv` 3 秒后生效。
  - 无障碍服务：`examples/manager` 的 `RatelAccessibilityService`（全局动作/手势 + 连接日志，
    manifest 声明 BIND_ACCESSIBILITY_SERVICE + accessibility_service_config）；验收：`e2eManager`
    经 adb 启用无障碍后断言 "RatelAccessibility connected"。
  - 证书信息只读展示：`getStatus` 增 `originCertCount` / `originCertSha256`（RuntimeConfig 解析
    originCerts）；manager "查看状态" 用对话框展示 JSON；e2eCtl 断言证书数量与指纹。
  - 守护：`examples/manager` 的 `WatchDogService` + `ManagerControlProvider`
    （`content://com.ratel.manager.control` 的 watch / unwatch / getWatched）。只对 watched
    集合里的受管 app 每 5s 调其控制 provider 的 `getClientInfo`——进程被 kill 后该 IPC 触发
    系统重新拉起进程，不依赖 Android 10+ 已失效的 /proc 进程枚举；e2eManager 用 debuggable
    host + `run-as kill` 精确杀进程后断言 pid 变化 + watchdog ping 日志。
  - 证书写入管理：provider 增 `setSignatureOverride` / `clearSignatureOverride` /
    `getSignatureOverride` / `getAppSignatureSha256`；state `signatureOverride` 持久化；
    Bootstrap 启动时套用；`SignatureProxy` 支持运行时覆盖签名（假签名经签名代理替换
    app 可见签名）；manager 对话框增「设置假签名」「清除假签名」；`getStatus` 增
    `appSignatureSha256` / `signatureOverrideSet`。注意：包管理器会缓存 PackageInfo，
    覆盖在重启进程后生效。验收：e2eCtl 断言 默认=原证书指纹 → 覆盖后=sha256(hello) →
    清除后恢复。
- [x] **P5 Rposed/Xposed 兼容层 + SuperAppium**：
  - `de.robv.android.xposed.*`（plugin-base 源码，模块工程随源码编译）：IXposedHookLoadPackage /
    XC_MethodHook（MethodHookParam/Unhook）/ XC_MethodReplacement / XposedBridge
    （hookMethod/hookAllMethods/unhookMethod/log/getXposedVersion）/ XposedHelpers 常用子集 /
    callbacks.XCallback、XC_LoadPackage；
  - 底层转发 ratel2 LSPlant hook（com.ratel.api.i）；runtime ModuleLoader 检测
    IXposedHookLoadPackage 入口并构造 LoadPackageParam 回调；`i` 增 unhook 转发；
  - 模块工程 proguard keep `de.robv.android.xposed.**`；plugin-base compileOnly 加 android.jar；
  - 验收：`e2eXposed`（Xposed 模块入口 + XposedHelpers.findAndHookMethod 生效）全过。
  - Rposed 别名包已补（`com.virjar.ratel.api.rposed.*`：IRposedHookLoadPackage / RC_MethodHook /
    RC_MethodReplacement / RposedBridge / RposedHelpers / callbacks.RCallback、RC_LoadPackage）；
    runtime 同时识别两种入口；验收：`e2eRposed` 全过。
  - invokeOriginalMethod 已补：api `f.d(Method, Object, Object[])` 转发 LSPlant backup；XposedBridge /
    RposedBridge 调用；e2eXposed / e2eRposed 增加断言。
  - 构造器 hook 已补：api `f.e(Constructor, c)` / `f.f(Constructor)`（`i.k` / `i.l` 桥）；
    `Natives.nativeHookConstructor` / `nativeUnhookConstructor`；`HookerAdapter.target` 改
    `Executable`；Xposed/Rposed `hookMethod` 支持 `Constructor`、`hookAllConstructors` 真正实现；
    e2eXposed 构造器 before/after 断言通过。
  - SuperAppium 已移植：plugin-base 源码树新增 `com/virjar/ratel/api/extension/superappium`
    （146 个类；去掉依赖外部 sekiro 的 `sekiro/` 可选子包；fastjson 改 `org.json`；
    补最小 `external.org.apache.commons.lang3` StringUtils/NumberUtils/BooleanUtils 与
    `com.virjar.ratel.api.inspect.Lists`；宿主 Context 用 `SuperAppium.context()` 从
    ActivityThread 懒加载）。工作区释放改为 plugin-base 源码清单
    （`writeSourcesManifest` → `plugin-base-sources.txt`，不再硬编码文件列表）。
    验收：`e2eSuperAppium`（View 树 XPath 求值 nodes>0）通过。

验证矩阵：API 37 模拟器全套 e2e 通过；API 33 模拟器全套 e2e 通过
（e2e / e2eVenv / e2eHot / e2eCtl / e2eXposed / e2eRposed / e2eManager）。

## 1. 旧版被砍功能清单（含出处）

| 功能 | 旧版实现（ratel-core） | ratel2 状态 |
|---|---|---|
| 一机多号：多用户数据隔离 + 切换 | `container-runtime-repkg/.../runtime/MultiUserManager.java`、`RatelEnvironment.java`、`RatelConfig.java`、`base-lib-ratel-api/.../VirtualEnv.java`、`ratelmanager/.../ui/RatelAppDetailActivity.java`（一机多号面板） | 无 |
| 虚拟环境设备指纹伪装（envmock） | `container-runtime-repkg/.../envmock/**`（42 个类：`TelephonyManagerFake`、`TimeFake`、`LocationFake`、`SerialFake`、`SettingsFake`、`SystemPropertiesFake`、`SdcardFake`、`WifiXSSIDFakeV2`、`MediaDrmFake`、`MSAFake`、`NetworkMockController`、`idfake/*`、`binder/*`、`providerhook/*` 等） | 无 |
| 群控 / 远程控制 | `managerbridge`（AIDL `IRatelRemoteControlHandler`：killMe/executeCmd/switchEnv/removeUser/addUser/multiUserStatus/callSchedulerTask/updateHotmoduleStatus/switchEnvModel 等）、`ratelmanager/.../SocketProvider.java`（本地 TCP 5975）、`RatelAccessibilityService.java`、`TaskSchedulerService.java`（cron）、`AppDaemonTaskManager.java`、`AppWatchDogService.java`、`container-runtime-repkg/.../runtime/ipc/RatelRemoteControllerHandler.java`、`SchedulerTaskLoader.java` | 无 |
| 云端热发 | `container-runtime-repkg/.../runtime/HotModuleManager.java`（HTTP 拉配置→下载→加载，定时刷新，开关）、`XposedModuleLoader.java`（热发模块加载） | 无（单模块模型：embed / dev） |
| manager app | `ratelmanager/`（56 个 java：应用列表/证书/模块/详情页/设置，设备端重打包引擎 `RatelRepkger` 等） | 无（明确不做 manager） |
| Rposed / Xposed 兼容 API | `base-lib-ratel-api/.../rposed/**`、`base-lib-xposed-bridge/**`、`container-runtime-repkg/.../hook/sandcompat/**` | 无（换成了 `module-api` 单字符 API + LSPlant） |
| SuperAppium UI 自动化 | `base-lib-ratel-extension/.../superappium/**`（169 个类） | 无 |
| 多引擎入口 | `container-runtime-repkg/.../runtime/engines/`：`EngineRebuildDex` / `EngineAppendDex` / `EngineShell` / `EngineZelda`（Zelda 是旧的多开引擎） | 无（只有 `entry.scheme: clinit / acf`） |
| 证书/licence 体系 | `ratelmanager/.../model/RatelLicenceContainer.java`、`RatelCertificate` 等 | 无 |
| 构建期重打包（PC 侧） | `container-builder-repkg`（repkg/append/zelda/shell 模式、dex 拆分合并、manifest 处理器）、`container-builder-rdp`、`container-inject-template` | 有等价物（toolchain：init/build/pull/inject/sign） |

## 2. ratel2 已有、可直接复用的基础设施

- **hook**：LSPlant（Java 方法 hook，API 29–37 实证）+ Dobby（native inline hook）+ hiddenapibypass。
  模块侧 API `module-api/api`，桥 `com.ratel.api.h`，`runtime/HookProviderImpl`。
- **文件重定向**：`Natives.nativeRedirectFile(orig, new)`（open/openat hook）+ `RatelZip` 豁免，
  已用于 crcBypass。目前只支持**单文件**，没有目录级重定向与白名单。
- **模块加载**：`runtime/ModuleLoader`（embed assets / dev 包名），单模块模型。
- **配置**：`assets/ratel/ratel-config.json`（构建期生成，签名证书信息等）；无运行时可变配置。
- **注入/构建**：toolchain 的 clinit/acf 入口、stub、dex 遮蔽、签名、split。
- **native API 表**：`module-api/native/ratel/native/ratel_native.h`（hook/unhook/resolve/
  watch_library/redirect_file）。

## 3. 为什么不能直接搬旧代码

1. **构建代差**：旧版 AGP 4.1.3、Java 8、`android.support.*`、Groovy + shell 脚本；
   ratel2 铁律是 AGP 9.4.1 / JDK 17 / 全 gradle 化 / 不引 `android.support`。
2. **hook 引擎不同**：旧版 `SandHook` + 自研 hookstub（`MethodHookerStubs64/32` 硬编码 ART 偏移）
   + `XposedCompat`；ratel2 用 LSPlant（上游）+ Dobby。旧 hook 代码在 10+ 上失效，必须换。
3. **Java 侧 hook 与 native 侧的职责拆法不同**：旧 `BinderHookManager`
   （hook IBinder.transact / Parcel 读写）是 VirtualApp 路线；ratel2 目前只有 native
   open 重定向，没有任何 binder/parcel or Java framework hook。
4. **单模块 vs 多模块/热发**：ratel2 刻意做了单模块模型；旧版是多模块 + manager 下发 + 热发。
   要做热发和群控，需要先把模块加载模型扩展成多来源。
5. **旧版没有可用的"一机多号"实现基线**：`MultiUserManager` 依赖 native IORelocator 的目录
   重定向 + 白名单，以及每进程启动时的环境配置，ratel2 都没有。

## 4. 分阶段移植方案

### P0 基础设施（先决）

- **runtime 内部 hook helper**：runtime 自身可直接用 `Natives.nativeHookMethod` 做框架层
  hook（不必绕模块 API）。
- **运行时配置层**：把 `ratel-config.json` 扩成可运行时读写，增加
  `virtualEnvModel`（DISABLE/START_UP/INSTALL/MULTI）、`multiUser`、`hotModule`、
  `managerBridge` 等字段；配置落盘在 `<pkg>/files/ratel/`。
- **native 文件系统重定向扩展**：`nativeRedirectFile` → 目录级重定向 + 白名单；
  覆盖 open/openat/stat/access/mkdir/rename/unlink/readlink（对齐旧 `IORelocator` 覆盖面）。
- **module-api 扩接口**：新增虚拟环境能力（语义对齐旧 `VirtualEnv`）。
- 验收：runtime 自测（非 UI）通过；不影响现有 e2e 八断言。

### P1 一机多号（MultiUser）

- 移植 `MultiUserManager` 逻辑：`userId` 集合、`nowUser`、add/remove/switch（kill 重启）。
- 数据隔离：`/data/data/<pkg>`、`/data/user/0/<pkg>`、`/data/user_de/0/<pkg>`、sdcard
  按 userId 重定向到 `<pkg>/files/ratel/envmock/<userId>/...`；白名单 `lib` 等。
- 模式：`DISABLE` / `START_UP`（每次启动清数据）/ `INSTALL`（重装清）/ `MULTI`（多用户）。
- 验收（模拟器 API 29/33/36）：
  - 两个 userId 的 app 数据互不可见；
  - 切换后重启生效；新增/删除用户正确；
  - 模块（dex/so）加载不受目录重定向影响（`RatelZip` 豁免路径覆盖）。

### P2 设备环境伪装（envmock）

- Java 层（LSPlant）：`TelephonyManager.getImei/getDeviceId/getSubscriberId/getSimSerialNumber/getLine1Number`、
  `Settings.Secure.getString(android_id)`、`WifiInfo` MAC、`LocationManager`、`Time` 等，按 SDK 29–37 分版本适配。
- native 层：系统属性（`Build.*` / `ro.*`）伪装（等价的 `__system_property_get` hook）、MAC 伪装。
- 指纹模型：完整对齐旧 `FingerPrintModel`，每 userId 固定指纹并持久化。
- binder 层：旧 `BinderHookManager` 那套（Parcel 读写）优先用 Java 代理层 hook 覆盖；
  覆盖不到的系统服务再补 binder hook（每个 Android 版本要单独适配，风险最高）。
- 验收：同 P1 设备矩阵 + 旧 `demoapp/DualAppCheckTest` 等价脚本。

### P3 manager app + 群控

- manager app（新写，Android app）：目标应用列表、每应用 envModel/多用户/热发开关、证书管理。
- bridge：沿用旧 `SettingsProvider`/`ContentResolver.call()` 协议，或本地 socket。
- 群控：TCP 5975 等价 `SocketProvider` + AIDL `IRatelRemoteControlHandler` 等价接口 +
  定时任务（cron）+ 无障碍服务 + 守护。
- 验收：manager 切 MULTI → 目标 app 重启生效；socket 指令可驱动；定时任务可执行。

### P4 云端热发

- 模块加载扩展为多来源（embed / dev / hot）；`HotModuleManager` 等价实现：HTTP 配置、
  下载校验、落盘热加载、定时刷新、开关。
- 旧默认端点是 `http://ratel.virjar.com/api/ratel/ratel-hot-module/hotModuleConfig?...`，
  该服务端不在本仓库内——需要自建服务端或指定可用的配置地址（写进 `project.yaml`）。

### P5 API 兼容层（可选，按需）

- Rposed / Xposed 兼容 API（映射到 LSPlant hook），让旧模块源码基本不改即可跑；
- SuperAppium（纯 Java 扩展，基本可直接移植，需适配 Android 10+ 的 Accessibility/Inspector 差异）。

## 5. 验收总则

- 每个阶段跑 `./gradlew :examples:e2e-host:e2e`（需设备/模拟器）并保持八断言全过；
- 新增能力的验证脚本补进 e2e 或独立示例；
- 兼容矩阵沿用 AGENTS.md（API 29/31/33/34/35/36/37）。

## 6. 环境前提（当前机器）

- 已有：JDK 17、android-37.0 平台、build-tools 36/37。
- **缺**：`ndk;30.0.16248370`、`cmake;3.31.6`（`sdkmanager` 可装）。
- 需要 Android 10+ 真机或模拟器才能跑 e2e。

## 7. 风险与待决

1. binder/Parcel 级别 hook 在 Android 10–17 每版都要适配，是工作量最大、最不确定的部分。
2. 云端热发依赖自建服务端（旧端点不在仓库内）。
3. 单模块模型 → 多模块/热发 的架构变更会触及 toolchain 与 runtime 的加载链。
4. 旧版有 licence/证书体系，ratel2 无；是否需要恢复需确认。
5. 微信/大型 app 的场景需要真机矩阵验证，耗时。

## 8. 收尾现状（restore-1x 分支）

### 已恢复并验证

| 领域 | 能力 | 验证 |
|---|---|---|
| 一机多号 | virtualEnvModel + libc 目录重定向 + MultiUser 隔离/切换/API；
  START_UP 启动清数据；INSTALL 重装清数据+重置指纹 | e2eVenv / e2eInstall |
| envmock | 指纹（IMEI/MEID/IMSI/ICCID/手机号/serial/android_id/MAC/SSID/BSSID）、
  TelephonyManager/Settings/Build/SystemProperties/WifiInfo/LocationManager/MediaDrm/binder 代理层、
  native `__system_property_get`、时钟抖动、安装时间、apk/lib mtime、
  VPN 隐藏（NetworkCapabilities/IConnectivityManager/NetworkInterface.getAll）、
  LinuxFileFake 子集（boot_id / 网卡地址 / soc serial 重定向）、SdcardFake（/sdcard 每用户隔离）、
  SizeFake（内存总量 / statvfs 块数偏移） | e2eVenv |
| 群控 | `<pkg>.ratel.control` provider（1.x AIDL 方法集）、manager app 扫描/操作、
  TaskScheduler 定时任务、无障碍服务、守护（WatchDogService + watch 集合）、
  证书展示（getStatus 含 originCertCount/Sha256）与运行时假签名覆盖
  （setSignatureOverride/clearSignatureOverride） | e2eCtl / e2eManager |
| 云端热发 | hotModule.url → 拉取/下载/校验/落盘/下次启动加载 + 定时刷新 | e2eHot |
| 兼容层 | `de.robv.android.xposed.*`、`com.virjar.ratel.api.rposed.*`、
  invokeOriginalMethod、构造器 hook | e2eXposed / e2eRposed |
| SuperAppium | 1.x UI XPath 引擎（146 类，去 sekiro 子包，最小 commons/inspect 兼容） | e2eSuperAppium |

### 已知未恢复（设计决策 / 现实限制）

- 1.x 清单内的功能项已全部恢复。仅 **SuperAppium 的 `sekiro/` 可选子包**未移植
  （依赖外部 `com.virjar.sekiro` 与 fastjson，属远程调试集成而非 UI XPath 核心）。
- **Android 17（API 37）预览模拟器已有问题**：安装 libc 文件 hook 后，Java `File.delete()`
  删目录在 libc `rmdir` 处 SIGILL（ILL_ILLOPC）——导致 `resetEnv`/`START_UP`/`INSTALL` 的
  目录清理在该镜像崩溃（同镜像上 `File.delete(dir)` 也会崩）。API 33 模拟器与 API 31 真机
  正常。待查（疑似 Dobby 与 Android 17 PAC/BTI 桩函数兼容）。
- **一键新机语义（有意不加的两项）**：`resetEnv` 只重置「当前虚拟用户 + 该 app 全部进程」，
  不自动拉起 app（避免意外弹 UI、且 ROM 后台启动可能被拦；1.x 也无此步）；不提供
  「一次重置所有用户」（MULTI 下会销毁其它用户数据，当前无使用场景）。若后续有场景，
  现有 API 可直接组合：reset 后由 manager 调 `getLaunchIntentForPackage` 拉起；或遍历
  `availableUsers` 逐用户切过去 reset。
> 验证矩阵：API 33 模拟器全套 e2e 通过（含第十切片新增断言与 e2eInstall）；API 37 模拟器
> 其余 e2e 通过，但 `resetEnv`/目录删除在 API 37 预览镜像崩（见「已知未恢复/设计决策」）；
> 真机 Android 12（API 31，Xiaomi 22041216C，root）9 个 e2e 通过（adb install 被 MIUI 拦截时
> 回退 `su -c pm install`；provider 唤醒被 MIUI 拦截时 watchdog 回退 startActivity；
> e2eManager 守护拉起因 ROM 拦截跨应用唤醒/设备锁屏明确标 SKIP，其余断言通过；本轮新增
> 风控伪装仅 API 33 模拟器复测）。
