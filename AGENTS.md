# AGENTS.md — ratel 2.0 工程指导

本文件是仓库的权威导航：agent 或新维护者接手本仓库前先读完这里。
历史过程看 git log；这里只描述**现在的样子**与**必须遵守的规则**。

## 项目定位

ratel（平头哥）新一代版本。PC 端 APK 工程化二开工具链，产品形态对标 apktool：
`ratel init` 把 apk 展开为可移交的 gradle 工程 → 开发者以**写 Java 为主**（smali 为
指令级逃生舱）改造 → `ratel build` 增量重建 + 代码注入 + 重签名。xposed 式模块注入
是能力项，不是产品中心。

**核心叙事（一条论证链，文档对外表达统一按此结构）**：
「第一次让 Java 源码从混淆二进制到完整工程架构有可被承诺的技术路径」（点题断言：
二进制逆向史上无工具支持过；JS"混淆"本质是压缩可渐进还原，dex 此前无此路径）
→ 宏观主张「从逆算法到逆向架构」（定点破解的碎片补丁 vs 可持续演进的完整工程）
→ 落地路径「渐进式逆向」四步（按需多轮 pull——每轮完整出包/可装/可验证/可真实
用户测试，Java 与二进制原样类共存；反编译失败类降级保留 smali 原样回编不阻塞；
模块大部分还原后借 dex debug 信息/日志 tag（常=类名）/AI 语义推导逐步还原命名；
结构可自由重构时逆向架构成立——轻度混淆小 app 到重度混淆大 app 通吃）
→ 收束「渐进/多步/可回退/每步可验证=AI 擅长的工作方式，历史缺失的路径在 AI 时代
被补上」（AI 主题只在此处收束一次，不散落各步）
→ 边界（java 层为主战场；加固 App 拉壳代码、so 内部可 hook 不可还原、RN/Flutter
跨端栈业务在 JS/bundle——不承诺完整二开）。

**明确不做**：系统性对抗（binder ioctl、子进程注入等）；入口方案被加固挡住就换方案，
best-effort。裸 svc 守护作为 runtime 内实验工具提供（见 docs 第十一切片，arm64 限定）。
支持 Android 10–17（API 29–37）。

**restore-1x 分支（恢复 1.x 被砍能力）**：按 `docs/restore-1x-features.md` 分阶段恢复
一机多号 / envmock / 群控 / 云端热发 / 兼容层。进度与实现细节见该文档；新能力不改变
单模块模型与「全 gradle 化」铁律。

## 工程铁律

1. **构建产物零源码树**：so/dex/jar 产物绝不进 src/。产物聚合到各模块 build 目录，
   消费方用 `sourceSets.resources.srcDir` 直连（依赖链自动重建）。**严禁中间 Copy
   暂存任务**——Gradle Copy 的 input 指纹不刷新曾导致 jar 内嵌旧 so（真机抓到过）。
2. **全 gradle 化**：不写 shell 脚本；Windows 可执行后缀（exe/bat）在 build.gradle.kts
   内统一处理；外部工具只用 SDK 自带（cmake/ninja/aapt2/apksigner/keytool）。
3. **私有项目零提及**：任何来源的私有 fork 设计可参考、不可署名/提及（代码注释、
   文档、提交信息全部零痕——包括历史重写）。
4. **依赖治理**：稳定上游（LSPlant/Dobby 等）只内嵌社区上游核心代码（commit 见
   NOTICE），本地补丁标注 `ratel patch`，升级时 diff 重放勿整目录覆盖；能用 Maven
   坐标的不带源码；优先 ratel 自有实现（如 pxb-axml）弃社区替代品。
5. **版本两段式**（2.0 形态）；SDK jar 文件名冻结无版本段（SDK 与引擎强绑定同版本发布）。
6. **toolchain 钉 `options.release=17`**：不钉则编译目标跟随构建 JVM 漂移（曾出现
   v65 字节码在用户 gradle daemon JBR 17 上 LinkageError）。

## 仓库结构

| 模块 | 职责 |
|---|---|
| `module-api/` | 模块开发体系（面向模块开发者）：`api/`（单字符混淆层）、`plugin-base/`（语义门面源码，随模块 dex 编译）、`native/`（ratel_native.h 单一源头） |
| `runtime/` | 注入进 apk 的运行时（AGP app：R8 dex + native so + 签名代理 + LSPlant + native API） |
| `toolchain/` | PC 端 CLI（Java 17）：init/build/pull/stub/patchdex/cert/hookable/unpack/install/doctor |
| `examples/` | demo-module、dev-plugin、native-module、e2e-host、split-app(+split-apks-tool) |
| `docs/` | cli-reference / project-yaml / module-development |

toolchain 内部分层（`com.ratel.toolchain`）：`command/`（picocli）、`project/`
（工程布局/yaml/workspace 生成/origin 输入规范化）、`apk/`（增量 zip）、`dex/`
（DexStore/stub 生成/dex 遮蔽/patch dex/verifier）、`inject/`（clinit 注入/ACF 改写/
manifest 解析/签名提取/防重入检测/还原器）、`decompile/`（jadx 程序化）、`compile/`
（javac/locate/d8 驱动）、`sign/`（apksig）。manifest 二进制编辑用 ratel 1.x 传下的
`org.jf.pxb`（内嵌 toolchain 源码树）。

## 核心机制

### dex 手术 = 改名遮蔽

patch dex 命名为 `classes.dex` 并物理排在 zip 最前；原 dex 条目按序数 +shift 改名
（classes.dex=1、classes2.dex=2…不存在 classes1.dex），字节零重写。
BaseDexClassLoader 按 zip 条目顺序解析 → patched 类遮蔽旧类；旧字节保留（可审计）。
取代全量重序列化（微信 12MB×16 dex 从 10 分钟降到 0）。patch dex 由 d8 产出天然
合规，无 65535 原位溢出问题。

### 入口注入（可插拔，project.yaml entry.scheme）

- **clinit**（默认）：改写 application 类（无自定义则 launcher activity）的 `<clinit>`
  最先调 `Bootstrap.bootstrap()`。注入器支持给无 clinit 类新增。
- **acf**：manifest `appComponentFactory` → `RatelAppComponentFactory`（链式委托原 ACF，
  原值记在 meta-data）。适合加固 App。

### 签名代理（核心卖点，默认开）

构建期 apksig 提取原始证书 → `assets/ratel/ratel-config.json` 下发 → Bootstrap 反射
替换 `ActivityThread.sPackageManager` 为动态代理 → 拦截 `getPackageInfo` 把
signatures/signingInfo 换成原始证书。开发证书仅用于安装，与 app 内签名自检无关。
未签名 origin（bundle 直出）自动跳过；`--unpack` 恢复时证书经工程根 `origin-certs.txt` 携带。

### API 分层（混淆即 API）

- **api 层即混淆层**：`com.ratel.api` 全单字符（a=入口接口 / b=加载参数 / c=hook
  回调（内嵌 d=param、e=unhook）/ f=能力接口 / g=静态分发点 / h=桥持有），语义只在
  源码 javadoc 不进字节码。插件引用符号无特征，可整体混淆（病毒库难命中）。
- **plugin-base 语义门面**：开发者写 `Ratel.hookMethod(m, new MethodHook(){...})`；
  门面类随模块 dex 分发、随模块混淆。模块 dex = 自身类 + plugin-base 类（api 由宿主提供）。
- **桥 = 静态赋值无反射**：Bootstrap 直接 `h.a = new HookProviderImpl()`。native 方法
  全收 runtime 内部类 `Natives`（RegisterNatives 传 `getName()` 运行时真名，类名参与
  R8 混淆，方法名保留供注册表匹配）。R8 keep 全部 api 类，runtime 内部类照常混淆。
- **SDK 导出剔除桥**：api 的 sdkJar 剔 `h.class`——插件编译不依赖桥（经 plugin-base
  预编译 jar），开发者不可见、无法二次赋值破坏。工具链资源 `ratel/sdk/` 内嵌两个 jar，
  init 时释放到工程 `sdk/`。

### 单模块模型

无 manager 即无多插件概念：一个工程至多一个模块 apk。发布态 `modules.embed`
（asset 固定 `assets/ratel/module.apk`）+ 开发态 `modules.dev`（包名直查已装小包，
构建期定向注入 `<queries>`，运行时经原始 IPackageManager binder 直查 sourceDir）。
模块加载参数仅 packageName/processName/classLoader。加载 = 释放（**必须
setReadOnly**，Android 10+ 拒载可写 dex/so）+ DexClassLoader(parent=宿主 loader，
api 类 parent-first 拦截)。

### hook 运行时（Java + native 双层）

- **Java hook = LSPlant**（社区上游内嵌，Android 16 剥 .symtab 场景靠自研三路符号
  解析：.symtab → .dynsym → .gnu_debugdata（xz-embedded **XZ_SINGLE 模式**——无内部
  内存分配，规避 scudo 分配器冲突；不调 xz_dec_end）。libart 定位用 `dl_iterate_phdr`
  零竞态）。
- **native API**（模块 so 导出 `ratel_module_init(api*)`，函数指针表传入零链接依赖）：
  `hook`（Dobby inline hook 返 trampoline）/ `unhook` / `resolve`（dlsym）/
  `watch_library`（已加载立即回调；否则 hook dlopen/android_dlopen_ext libdl stub
  等加载回调，一次性）/ `redirect_file`（文件级重定向）。头文件
  `sdk/native/ratel_native.h`，struct 追加字段必须放尾部（二进制兼容），api_version 递增。
- **hook 点注入**：短方法被 AOT 内联无法 hook → `ratel hookable` 在方法开头插静态
  分发调用（`g.a(String)`），模块 `Ratel.hookableDispatch` 拦截。

### crcBypass（apk 完整性校验对抗）

project.yaml 开关（默认关——origin apk 全量内嵌，体积近翻倍）。运行时释放 origin
（只读）→ native hook open/openat 把 `base.apk` 重定向到 origin → app 自校验读到
原始字节。**必须配套 ResourcesRebuilder**：重定向后若 AssetManager 沿用旧 zip 索引
（patched 的 central directory）配新内容体（origin），索引与内容错位 → resource 读
axml 直接 crash；且 Android 刷新机制判定 apk 变化会触发 application 重复加载（副作用）。
重建 = 清 mResourceImpls/mCachedApkAssets/mActivityResourceReferences/mResourceReferences
→ createResourcesImpl（**P+ 双参**：key + ApkAssetsSupplier）→ 回填所有
Resources.mResourcesImpl（保对象身份）。classloader 的 dex fd 在 hook 安装前已打开，
patched dex 不受重定向影响。**runtime 自身读 patched apk 必须豁免**：统一走
`RatelZip.open()`（构造瞬间 suspend/resume 重定向）——open hook 曾劫持 runtime 自己
导致模块静默丢失。

### 一机多号（virtualEnvModel=MULTI，1.x 能力恢复）

`project.yaml` 的 `virtualEnvModel`（`DISABLE | START_UP | INSTALL | MULTI`，默认 `DISABLE`）
下发到 `ratel-config.json`。MULTI 时 Bootstrap 在模块加载前安装 libc 目录重定向
（`nativeRedirectDir` + `nativeWhitelistDir`）：
`/data/user/0/<pkg>/`、`/data/data/<pkg>/`、`/data/user_de/0/<pkg>/` →
`/data/data/<pkg>/files/ratel/users/<userId>/{data,de}/`，Java 侧路径不变；
`files/ratel/` 与 `lib/` 白名单不重定向。用户列表/当前用户/模型覆盖存
`files/ratel/state.properties`（白名单内）。切换用户 = 写状态 + 杀进程，重启生效。
模块 API：`com.ratel.plugin.VirtualEnv`（经 `com.ratel.api.j` + 桥 `h.b`）。
重定向 hook 覆盖 open/openat/stat/lstat/fstatat/access/mkdir/unlink/rename/opendir 等
（`ratel_native.cpp` 的 libc 层）；Android 10+ 不再依赖 1.x 那套 VirtualApp 式
`IORelocator` 全量钩子。

envmock（模型非 DISABLE 时）：Bootstrap 在模块加载前经 LSPlant before-hook 伪装
TelephonyManager 设备号、android_id、Build.getSerial、SystemProperties serial 相关、
WifiInfo MAC/SSID/BSSID、LocationManager 定位、MediaDrm deviceUniqueId，以及 binder 代理层
（IPhoneSubInfo / IDeviceIdentifiersPolicyService / ITelephony 的 String 返回方法）。
每用户指纹存 `<userDir>/fake/fingerprint.properties`（MULTI 持久化，START_UP 每次启动重新生成）。
native 侧 `__system_property_get` 同步 hook（ro.serialno 等，`nativeSetFakeProperty` 下发）。
文件 mtime 伪装：`ratel_set_fake_mtime`（apk/lib 目录，stat/lstat/fstatat 命中返回加偏移）。
网络/文件/大小伪装：VPN 痕迹隐藏（NetworkCapabilities / IConnectivityManager /
NetworkInterface.getAll）、LinuxFileFake 子集（boot_id / 网卡地址 / soc serial 重定向）、
SdcardFake（/sdcard、/storage/emulated/0、/mnt/sdcard → 每用户 `<userDir>/sdcard/`）、
SizeFake（ActivityManager.getMemoryInfo 内存总量、Os.statvfs f_blocks 偏移）。
风控加强（对齐/超过 1.x）：Build 机型画像（Build.* / ro.product.* / ro.build.* /
/system/build.prop 三处一致）、Settings NameValueCache（android_id/bluetooth_address/
advertising_id/oaid/pps_oaid/adb_enabled=0）、ro.debuggable=0 与 USB 状态属性、
SIM 订阅与基站 cid/lac、ILocationManager binder 定位、IPv6 末 3 字节扰动、
/dev/ashmem boot_id 别名、OAID/广告 ID 厂商 SDK 钩子；`resetEnv` 一键新机清数据 + 重置全套指纹。
指纹字段新增 buildProfile/advertisingId/oaid/cid/lac（老文件缺字段按 androidId hash 回退）。
补（参考开源伪装项目）：fingerprint 版本段对齐 Build.VERSION.RELEASE、Build TAGS/TYPE/
USER/HOST/RADIO/IS_DEBUGGABLE/IS_EMULATOR/IS_USER、SystemProperties getInt/getBoolean/
getLong 与 baseband、运营商画像、蓝牙 MAC/名称、NetworkInterface.getHardwareAddress、
WifiManager.getScanResults 清空、安装来源伪装 Play 商店、StatFs Java 偏移（API 37 兜底）。
native 高级 hook：libc `syscall()` 包装也走路径重定向（native 用 syscall(2) 直调覆盖）；模块原 API
`ratel_module_init(api)` 有 Dobby `hook/unhook/resolve/watch_library` 可 hook app 自己的 so。内联
`svc` 直连内核用 `svc → brk trap + SIGTRAP handler` 拦截（`syscall_guard.cpp`，arm64，只覆盖
扫描到的 app 自身 so；系统 libc 内 svc 仍由 libc hook 覆盖）。**默认关闭**（project.yaml
`syscallGuard: true` 才开）：抖音的 libsafemode/libnpth 自带 SIGTRAP 信号栈，brk 假 SIGTRAP
会触发 ANR 死锁；开启后若检测到 SIGTRAP handler 被宿主接管会自动还原所有 brk 并停用。

### 云端热发（hotModule.url）

`project.yaml` 的 `hotModule.url` 下发到 `ratel-config.json` 的 `hotModuleUrl`。主进程启动时
异步 GET 配置（格式沿用 1.x：`{"status":0,"data":[{"fileHash","ossUrl","enable"}]}`），
下载并校验（`assets/xposed_init` 或 `assets/native_init`）到
`files/ratel/hot/modules/`；**下一次启动**由 ModuleLoader 加载，与 embed/dev 并存。
e2e：`./gradlew :examples:e2e-host:e2eHot`（Gradle 内起 HttpServer，模拟器经 10.0.2.2 访问）。

### 群控控制通道（content://<pkg>.ratel.control）

toolchain 构建期在 manifest 注入 exported provider（`com.ratel.runtime.RatelControlProvider`，
authority `<pkg>.ratel.control`；已存在不重复注入）。外部（manager/控制器/adb）用
`ContentResolver.call` 或 `adb shell content call --uri content://<pkg>.ratel.control --method X --arg Y`
驱动，返回值在 Bundle 的 `result`。方法：getClientInfo / getStatus / multiUserStatus /
switchEnv / addUser / removeUser / updateMultiEnvAPISwitchStatus / switchEnvModel /
getHotmoduleStatus / updateHotmoduleStatus / killMe / executeCmd / updateHookStatus
（对应 1.x managerbridge AIDL）。e2e：`./gradlew :examples:e2e-host:e2eCtl`。

受管应用标记：toolchain 同时注入 meta-data `com.ratel.managed=true`（与 provider 同处）。
`examples/manager`（`com.ratel.manager`）扫描该 meta-data（`getInstalledApplications` 须带
`GET_META_DATA`，否则 metaData 为 null），列表（标 `[守护中]`）+ 详情页 `AppDetailActivity`
（状态、环境模型、一机多号用户、证书/假签名、热发/守护开关、定时任务、杀进程、无障碍），
经 provider 做控制；界面为 hacker 终端风（`Ui.java`：暗底/等宽/绿色，Manifest 用
`Theme.Material.NoActionBar`）。e2e：`./gradlew :examples:e2e-host:e2eManager`。
e2e：`./gradlew :examples:e2e-host:e2eManager`。

定时任务：runtime `TaskScheduler`（主进程 Timer；任务存 state `scheduledTasks`；provider
`scheduleTask` 参数 `action=...,arg=...,delayMs=...`；action：switchEnv/addUser/removeUser/
switchEnvModel/killMe/executeCmd；执行前先移除任务，避免杀进程后重启重复调度）。

无障碍服务：`examples/manager` 的 `RatelAccessibilityService`（手势/全局返回，群控自动化入口）。
e2eManager 经 adb 启用无障碍后断言连接日志。

守护：`examples/manager` 的 `WatchDogService` + `ManagerControlProvider`
（`content://com.ratel.manager.control` watch/unwatch/getWatched）。只对 watched 集合里的
受管 app 每 5s 调其控制 provider `getClientInfo`——进程被 kill 后该 IPC 会触发系统重新拉起
进程（不依赖 Android 10+ 已失效的 /proc 进程枚举）。e2e：e2eManager。

### Xposed 兼容层（de.robv.android.xposed.*）

plugin-base 源码树带 Xposed API 最小兼容（随模块工程源码编译）：IXposedHookLoadPackage /
XC_MethodHook（MethodHookParam/Unhook）/ XC_MethodReplacement / XposedBridge
（hookMethod/hookAllMethods/unhookMethod/log/getXposedVersion）/ XposedHelpers 常用子集 /
callbacks.XCallback、XC_LoadPackage。底层转发 `com.ratel.api.i`（LSPlant）。
ModuleLoader 对不实现 ratel 入口接口的类，反射检测 IXposedHookLoadPackage 并构造
LoadPackageParam 回调；模块工程 proguard keep `de.robv.android.xposed.**`；
plugin-base compileOnly 加 android.jar。构造器 hook 已支持（api `f.e(Constructor, c)` /
`f.f(Constructor)`；HookerAdapter target 为 Executable；Xposed/Rposed hookMethod 接受 Constructor）。
invokeOriginalMethod 已支持（api `f.d(Method,Object,Object[])` → LSPlant backup）。
e2e：`./gradlew :examples:e2e-host:e2eXposed`。

Rposed 别名包（`com.virjar.ratel.api.rposed.*`）同源提供：IRposedHookLoadPackage /
RC_MethodHook / RC_MethodReplacement / RposedBridge / RposedHelpers / callbacks.RCallback、
RC_LoadPackage。ModuleLoader 同时识别 Xposed 与 Rposed 两种入口。e2e：`e2eRposed`。

SuperAppium（1.x UI XPath 引擎）已移植到 plugin-base 源码树
`com/virjar/ratel/api/extension/superappium`（146 类，去 sekiro 子包；fastjson→org.json；
最小 commons-lang3/inspect 兼容；宿主 Context 用 `SuperAppium.context()` 懒加载）。
工作区释放改为 plugin-base 源码清单（`writeSourcesManifest` → 资源
`plugin-base-sources.txt`，`GradleWorkspaceGenerator.releasePluginBaseSources` 按清单释放）。
e2e：`e2eSuperAppium`。

### Split APK（集合保持，禁合并）

不做 arsc/dex/manifest 合并（bug 海）。只手术 base，其余 split 原样重签
（install-multiple 要求全集合同签名），`ratel install` 一键安装。init 输入支持
单 apk / split 目录 / .xapk / .apks（bundletool）。DFM（feature split）因
AGP+Gradle 9 组合 bug 暂不可用（见坑录）。

### 工作区形态（IDE 完整工程）

init 生成标准 gradle 工程，全部产物走 AGP 标准链路（禁手写 d8/zip——R8 无法接入）：

- `:module` = **AGP com.android.application**：module.apk 即应用产物（R8 混淆 dex +
  cmake jni so + assets）。release `minifyEnabled` + proguard-rules.pro（keep 反射
  入口 `ratel.module.Main`；**`-repackageclasses ratel.m` 独占包**——默认根包 a/b
  会与宿主 runtime dex 的混淆名碰撞，parent-first 下父类被宿主劫持
  InstantiationError）。plugin-base 以**源码**释放进 src/main/java（可读可改；
  Ratel 经 sdk jar 内已编译的 bridge `i` 转发——i 对 h 的引用只在字节码常量池，
  h 不出 sdk jar，模块编译无感知，工程里零 api 源码）。`buildModuleApk` =
  Copy 产物到 `module/dist/`（build/ 为 AGP 输出域不可占用）。jni 始终构建
  （`src/main/jni`，ratel_native.h 同居）；接线开关 `modules.native` 运行时判定。
- `:app-patch` = **AGP com.android.library**：javac 产物经任务 API 执行期取
  destinationDirectory（AGP 9 任务注册晚于脚本求值，挂接用 matching().configureEach）；
  maven 依赖走 `ratelDeps` 专属 configuration；smali/ 挂 sourceSets 源根
  （SmaliIdea 可索引，javac 只认 .java 共存无碍）。
- root `ratelBuild` 聚合（mustRunAfter 防并行竞态）+ `ratelPull -Pcls=`。
- stub（宿主类编译依赖）：CLI 产出**内容 hash 命名** jar 到 `app-patch/libs/`
  （`ratel-stubs-<sha1前8>.jar` + 前缀特征清理；路径随内容变——gradle 必重编 +
  IDE 必重索引，解"路径不变内容变"陷阱；默认入仓）。
- 工作区含 AGENTS.md（AI 助手导读）+ .gitignore（产物忽略；origin.apk/keystore/
  sdk jar/stub jar 跟踪——协作可直接构建；>100MB 走 git-lfs）。
- 开发证书 `ratel-dev.keystore` 在工程根（单证书常态，无 cert/ 目录）。
- java 混编链：ratelStub（import 播种）→ javac → ratelPatchDex（relocate 到
  `ratel.repack.*`）→ 遮蔽合并。jadx 输出仅阅读参考；kotlin 混编不做。

## 构建与验证

```bash
./gradlew build                             # 全量（双 ABI native）
./gradlew :toolchain:installDist            # 工具链发布布局 + dist 资源自检（CI 同款）
./gradlew :examples:e2e-host:e2e            # 全链回归（需设备，ANDROID_SERIAL 可选）
./gradlew :examples:e2e-host:e2eVenv        # 一机多号全链（MULTI 切换/隔离，需设备）
./gradlew :examples:e2e-host:e2eHot         # 云端热发全链（本地 HttpServer，需设备）
./gradlew :examples:e2e-host:e2eCtl         # 群控控制通道（content call 驱动，需设备）
./gradlew :examples:e2e-host:e2eXposed      # Xposed 兼容层（旧模块入口 + hook，需设备）
./gradlew :examples:e2e-host:e2eRposed      # Rposed 兼容层（1.x 入口 + hook，需设备）
./gradlew :examples:e2e-host:e2eSuperAppium # SuperAppium UI XPath 引擎（需设备）
./gradlew :examples:e2e-host:e2eManager     # manager 扫描受管应用（需设备）
./gradlew :examples:e2e-host:e2eInstall     # INSTALL 模式（重装清数据+重置指纹，需设备）
```

真机注意：MIUI 等 ROM 会拦截 `adb install`（INSTALL_FAILED_USER_RESTRICTED）——脚本里的
`installApk` 会回退 `adb push` + `su -c 'pm install -r'`；前台 manager 的 provider 唤醒被
ROM 拦截时 watchdog 回退 `startActivity`（MIUI 会弹「关联启动」确认框，设备锁屏时无法
自动允许）——e2eManager 检测到该 ROM 拦截时把守护拉起标 SKIP 而不是 PASS/FAIL。真机验证
范围：Android 12（API 31，Xiaomi 22041216C，root）9 个 e2e 通过（manager 守护项 SKIP）；
API 33/37 模拟器通过；更老/更新版本未逐一验证。

- 环境：JDK 17+ / android-37 / NDK 30.0.16248370 / CMake 3.31.6。runtime 为 AGP
  `com.android.application` + `multiDexEnabled=false`（遮蔽要求恰一个 classes.dex），
  dex 取 `intermediates/dex/release/minifyReleaseWithR8/`，so 取 `stripped_native_libs`
  （剥符号 10.9MB→760KB）。AGP 9.4.1 / Gradle 9.7.1（AGP 不追新：对齐 Android Studio 支持上限，避免迫使用户升级 IDE）。
- **e2e 八断言**（改 runtime/注入/签名代理必须跑过再提交）：bootstrap done /
  lsplant init ok / module entry ok / onResume hook 真实触发 / crcBypass redirect /
  resources rebuilt / self-crc==origin / axml-read OK。无设备自动 skip。
- 发布：tag `v*` → release.yml → `ratel-<版本>.zip` 挂 GitHub Release。

## Android 兼容矩阵（实证）

| 版本 | 验证方式 | 结论 |
|---|---|---|
| 29 (10) | e2e 模拟器 | 全过（minSdk 边界；Writable dex 限制发源版本，setReadOnly 实证） |
| 31 (12) | 模拟器全功能 | 全过（含微信 256MB 全管线） |
| 33/34/35 | e2e 模拟器 | 全过 |
| 36 (16) | 真机 2211133C | 全过（含 native 三件套、dev 链路、crcBypass、split） |
| 37 (17) | 模拟器 | 全过（与 16 同 .gnu_debugdata 符号架构） |
| 30/32 | — | 未逐一跑（相邻版本覆盖） |

x86_64：双 ABI 产物已含（ELF64 解析与 dobby trampoline 无架构硬编码）；本机
aarch64 无法运行验证（QEMU 不支持），运行时验证靠 CI x86_64 模拟器接 e2e。

## 坑录（按主题）

### 构建链 / Gradle

- toolchain `processResources` 把跨项目 build 目录（runtime.dex 等）当资源直连时，Gradle
  可能按 VFS 快照判定 UP-TO-DATE，jar 里留下旧 runtime.dex（实测踩到）——已改为
  `outputs.upToDateWhen { false }` 强制每次执行。
- Gradle 9.7 移除 AGP 8.x 的 internal API（InternalProblems）——AGP 8.x 全系不可用，须 AGP 9+。
- DFM（dynamic-feature）applicationId 解析 `Collection is empty`：AGP 8.7.3 与 9.4 均在
  （Gradle 9 组合 bug），待上游修复；config splits 不受影响。
- `dynamicFeatures.add()` 对 SetProperty 静默无效，须 `+=`。
- root 脚本引用子工程任务须 `gradle.projectsEvaluated`（求值顺序）。
- workspace 内 `./gradlew` 失败时先看子进程完整输出（e2e 的 runCmd 捕获后携带打印）；
  `ANDROID_HOME` **空字符串**视同未设置（`?:` 不触发、`File("")` 列表空直接抛错）。
- `ProcessBuilder.inheritIO()` 必须在 `start()` 之前——放后面无效且管道无人读。
- bundletool lib 无 main（自建封装 `examples/split-apks-tool`）；BuildApksCommand 拒绝
  覆盖已存在输出；device-spec 必含 supportedLocales。
- Gradle Copy 暂存链的指纹不可靠（见铁律 1）；Jar 任务不清理历史产物，改输出布局后要 clean。

### 运行时 / native

- JNI 注册宿主是 `Natives` 类——新 native 方法声明错类会导致 RegisterNatives
  **整体失败**（连 lsplant 都起不来，且报错只在 logcat）。
- Android 10+ 拒载可写 dex/so：提取后必 `setReadOnly`。
- lsplant `import std` 展开后 atoi 需显式 include cstdlib；xz 必须 XZ_SINGLE（XZ_DYNALLOC
  与 scudo 冲突 SIGABRT）；Android 16 GetMethodShorty 已删（反射 fallback）。
- dobby 的 /proc/self/maps 直接 deref 有早期 SIGBUS 竞态，且 SELinux 拒开
  /proc/self/mem——libart 定位一律 `dl_iterate_phdr` + 文件 symtab pread。
- open/openat hook 会劫持 runtime 自己读 patched apk——`RatelZip` 豁免（见 crcBypass）。
- DFM 之外的 split base 匹配必须精确 `base-master.apk`（base-arm64 等配置包 zip 序
  可能更前；ZipEntry 每次枚举新实例只能按名比较）。

### 工具链 / 工程

- apk-parser 解析新 AGP 的 sparse resources.arsc 必崩（BufferUnderflow）——读路径全面
  pxb-axml 直读二进制 manifest（ApkInfo 降级 / ManifestParser.DumpNode），不碰资源表。
- snakeyaml 对共享空集合输出 `*id00x` anchor——config 各集合用独立 ArrayList。
- jadx stub 兜底 glob 千万不能用 `**`（微信 229k 类闭包 11 分钟）；兜底 = 源码包推导。
- 已处理 APK 再进 init/build 是静默损坏（签名代理指错证书/dex 层叠/ACF 自委托）——
  `PatchedApkDetector` 三特征拒绝；`--unpack` 从产物精确还原（front dex 判定：
  含 `com/ratel/` 类 ∨ 类被更后 dex 遮蔽，无需构建期记录）。
- e2e/workspace 每次重建生成新开发证书——安装前先 uninstall（幂等，且 PM 未就绪时
  容错）；模拟器 `install -r` 对同 versionCode 不同签名可能不刷新，用 uninstall+fresh。

### 设备相关

- 版本矩阵脚本化时注意 AVD 的 .ini 半损坏（删 .avd 目录重建）与 GPU 残留
  （杀 qemu 进程；-no-window）。

## 设计决策速查（为什么）

| 决策 | 理由 |
|---|---|
| split 不做合并 | arsc/dex/manifest table merge 是 bug 海（APKEditor 打磨多年）；集合重签 + install-multiple 即可 |
| 单模块模型 | 无 manager 即无多插件概念；modulePath/appPath 对单模块无意义 |
| API 全单字符 + plugin-base | api 层 keep 后无语义特征（病毒库难做），插件可整体混淆；开发者仍用可读 API |
| 桥静态赋值非反射 | 反射非 Java 第一推荐；混淆后反射字符串维护脆弱 |
| 改名遮蔽非重序列化 | 原 dex 字节零改动：性能（分钟→0）、dex2oat 重校验面最小、可回滚 |
| jadx 输出仅阅读 | 反编译重命名/语法糖展开不可往返；回编一律 smali；关键字包名 java 无法表达 |
| kotlin 混编不做 | 语法糖展开问题，收益不抵坑；需要时 smali |
| stub = dexlib2→ASM 直出 | R8 混淆的 `if`/`do` 关键字包字节码层合法；泛型 Signature 透传零损失；毫秒级 |
| clinit 默认 + acf 备选 | clinit 不动 manifest 最小侵入；加固 App 壳抢先时 acf 兜底 |
| 开发证书随机密码明文存 yaml | 本地开发资产，不是秘密；发布者可换 |

## 内嵌上游核心

| 组件 | 版本/commit | 许可 | 本地补丁（升级时重放，全部标注 ratel patch） |
|---|---|---|---|
| LSPlant | 6ac2280 | LGPL-3（动态链接合规见 NOTICE） | import std 展开为传统 include；find_package(cxx) 改可选 |
| Dobby | c1da031 | Apache-2.0 | ProcessRuntimeUtility 改 pread（见坑录 dobby 条） |
| dex_builder | ac7fb22 | Apache-2.0 | — |
| xz-embedded | — | 0BSD | XZ_SINGLE 集成方式本身 |
| pxb-axml | ratel 1.x 内嵌 | Apache-2.0 | 修复 1.x 两个隐藏 bug（AddQueriesForPackage 参数遮蔽、package 子元素命名空间） |

工具链 Maven 依赖：dexlib2（已停更，dex 039；ART 自 API 28 未新增指令，覆盖 29-37，
遇新格式需换 fork）、jadx-core 1.5.6（程序化调用）、apksig、commons-compress、picocli、
snakeyaml、hiddenapibypass（AAR）。

## 已知问题 / 待办

- **32 位（armeabi-v7a）**：运行时/注入/双 ABI libpmm 已构建；Dobby arm32 重定位问题已修复
  （Thumb b.cond 基址 0xe000→0xd000），恢复 arm32 `faccessat` hook，真机独立测试与快手
  MULTI 已通过。
- **hiddenapibypass**：runtime 的 hiddenapibypass 不能让 R8 keep 类名（会遮蔽宿主自带类，
  小红书 9.60 实测 `NoSuchMethodError: a(ZZZ)V`）；当前 proguard 已去掉 keep，由 R8 混淆/
  重打包，AAR consumer rules 保留 Helper$* 成员名；真机小红书 9.60 启动通过。
- **内置 Java trace**：`project.yaml` `trace.enabled/classes/methods/stack` →
  `TraceRuntime`，logcat `RatelTrace`；真机 e2e-venv 验证通过（见 CHANGELOG）。
- **小米兼容/隐私弹窗**：旧 targetSdk 应用每次重启会弹「此应用与最新版 Android 不兼容」，
  点完确定后还会弹应用自己的隐私协议「同意」（小红书/微信/抖音/快手等），不点进不去；
  自动化脚本 `auto_consent` / `--consent-only` 先自动点掉这两种弹窗，不要误判为卡死。
- **小红书 ratel 9.60 未决**：辅助进程 `app_process32 com.xingin.tiny.daemon.e` 反复
  ClassNotFoundException/abort；旧测试数据下偶发 libart `Class::SetStatus` SIGILL（清数据重装消失）。
- **快手 KWSecurity 调查（2026-12-26）**：原版 APK 在同机也初始化失败
  （`native errno[70117] ... me[100111]`），ratel 重打包版为 `me[100103] sync initialize
  report:[1]`，因此不是重打包引入的回归，更像 root/Android14/旧版本环境问题；后台
  `com.kwai.framework.security` NPE 只偶发一次，疑为初始化失败的下游。HyperOS 的
  「此应用与最新版 Android 不兼容」系统弹窗对原版快手同样出现（targetSdk 30）。
- **Android 17（API 37）预览模拟器**：安装 libc 文件 hook 后 Java `File.delete()` 删目录在
  libc `rmdir` 处 SIGILL（ILL_ILLOPC），影响 `resetEnv`/`START_UP`/`INSTALL` 的目录清理；
  疑似 Dobby 与 Android 17 PAC/BTI 桩函数不兼容，待查。API 33 模拟器与 API 31 真机正常。
- `InitCommand` 双花括号内联调 CertCommand（hack，待重构为共享服务）。
- so 的 STORED+16KB 对齐未处理（runtime 注入的 so 走 assets 释放路径加载，不受影响；
  用户级文件替换功能已移除——dex 走混编/smali 正路、so 走 native hook、axml/资源不开放）。
- stub 生成不支持 enum/annotation 类（跳过并告警）。
- jadx 大 apk 首次全量索引秒级~十秒级，pull 单类也付此成本；待按需索引或进程内复用。
- CI 尚未接 x86_64 模拟器跑 e2e（x86_64 运行时验证缺口）。

## 维护流程

- 改 runtime/注入/签名代理 → 真机或模拟器跑 e2e（八断言）再提交，实测结果写进提交信息。
- 升级上游（lsplant/dobby）→ 重放 ratel patch → e2e + 真机冒烟。
- 新增 CLI 命令/参数 → 同步 `docs/cli-reference.md`（从 `ratel <cmd> --help` 实际输出
  整理）与 README 命令表；project.yaml 新字段同步 `docs/project-yaml.md`。
- 新增 native API 字段 → 只能加 struct 尾部 + api_version 递增 + 同步 ratel_native.h
  两份（toolchain 资源与 examples/native-module）。
