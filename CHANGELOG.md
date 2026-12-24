# Changelog

本文件记录 `restore-1x` 分支的改动：在 ratel 2.0 上恢复 ratel 1.x 被砍能力。
设计、差距分析、剩余项见 [docs/restore-1x-features.md](docs/restore-1x-features.md)。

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
