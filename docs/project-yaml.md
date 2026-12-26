# project.yaml 配置参考

工程根目录的 `project.yaml` 是 ratel 的全部配置。IDE 里直接编辑，下次 `./gradlew ratelBuild` 生效。

```yaml
package: com.example.app          # 只读（init 时从 APK 解析）
versionName: "1.2.3"              # 只读
versionCode: 45                   # 只读

entry:
  scheme: clinit                  # clinit（默认）| acf —— 注入方案

signing:
  keystore: ratel-dev.keystore
  alias: ratel
  storePassword: <init 时随机生成写回>

stubs:
  includes: []                    # stub 闭包种子（源码 import 自动补种，手动扩闭包用）
  # - 'com.example.**'

modules:
  embed: module/build/module.apk  # 内嵌模块 apk（单模块模型；默认指向工程 module/ 产物）
  dev: null                       # dev 插件包名（按包名直查已装 apk，快速迭代）
  native: true                    # native hook 接线开关（so 始终构建打包；false 时运行时
                                  # 不加载模块 native so——watch/redirect 会操作 linker）

crcBypass: false                  # apk 完整性校验对抗（origin apk 全量内嵌，体积翻倍）

virtualEnvModel: DISABLE          # 虚拟环境/一机多号：DISABLE | START_UP | INSTALL | MULTI

syscallGuard: false               # 裸 svc 守护（svc→brk + SIGTRAP handler，arm64）；默认关

hotModule:
  url: ""                         # 云端热发配置地址（http/https，空=关闭）

runtime:
  version: none                   # 预留
```

## 字段详解

### entry.scheme

- **clinit**（默认）：改写 application 类（无自定义 application 则 launcher activity）
  的 `<clinit>`，最先执行 `Bootstrap.bootstrap()` 再走原逻辑。绝大多数 App 用这个。
- **acf**：改写 manifest `appComponentFactory` → `RatelAppComponentFactory`（链式委托
  原 ACF）。适合加固 App（壳抢先于 application 类初始化，clinit 被阻挡）。

### signing

构建期签名用开发证书（自动生成）。原 App 的签名校验由**签名代理**处理：构建期提取
原始证书写入运行时配置，运行时代理 `IPackageManager.getPackageInfo` 把 signatures
替换为原始证书——app 内一切签名自检默认通过，与这里的开发证书无关。

### modules.embed / modules.dev（单模块模型）

一个工程至多一个模块 apk：

- **embed**：发布态，模块 apk 内嵌进宿主包。默认值指向工程 `module/` 的构建产物，
  `./gradlew ratelBuild` 自动先构建模块。
- **dev**：开发态，填一个独立安装的插件包名（如 `com.example.myplugin`）。宿主大包
  不动，改模块只重装几 KB 小包 + 重启宿主，秒级迭代。manifest 会自动定向注入
  `<queries>` 保证包可见。两者可同时配置。

模块 apk 形态：zip 容器，`classes.dex` + `assets/xposed_init`（每行一个入口类），
可选 `lib/arm64-v8a/<so>` + `assets/native_init`（原生模块）。

### crcBypass

开启后构建期把**原始 apk 完整内嵌**，运行时把 app 对 `base.apk` 的文件访问
（open/openat）重定向到原始字节——app 的 crc/hash 完整性自检读到的一直是原版内容。
代价：包体积接近翻倍。配套自动重建 Resources（防 zip 索引错位 crash）。

### stubs.includes

java 混编编译需要宿主类的 stub（签名闭包）。工程任务链按 `app-patch/` 源码的 import
自动播种；当你需要引用未被 import 的类（如反射目标、注解类）时手动追加 glob。

### virtualEnvModel

虚拟环境 / 一机多号（ratel 1.x `VirtualEnv` 能力在 2.0 上的重建）：

- **DISABLE**（默认）：关闭。
- **START_UP**：每次启动清空 app 数据（保留 `files/ratel/` 与 `lib/`）。
- **MULTI**：一机多号。按 `userId` 隔离数据目录：
  `/data/user/0/<pkg>/`、`/data/data/<pkg>/`、`/data/user_de/0/<pkg>/`
  libc 层重定向到 `/data/data/<pkg>/files/ratel/users/<userId>/{data,de}/`，
  Java 侧路径不变。切换用户写状态并杀进程，重启生效。
- **INSTALL**：设备指纹持久化（跨启动稳定）；检测到重装（apk mtime 变化）时清空 app
  数据（保留 `files/ratel/` 与 `lib/`）并重置指纹，下次启动重新生成。

MULTI 的运行时可切换用户见模块 API `com.ratel.plugin.VirtualEnv`
（`currentUser() / availableUsers() / switchUser() / addUser() / removeUser()`）。
运行时不接受 API 切换时可把状态文件 `state.properties` 的 `disableApiSwitch` 置 true
（`/data/data/<pkg>/files/ratel/state.properties`）。

### syscallGuard

裸系统调用守护：扫描 app 自身 so（排除系统库/libratel.so）里的内联 `svc #0`，改成
`brk #0x2A55`，SIGTRAP handler 按现有 redirect 规则改写绝对路径类 syscall 后用 raw svc
转发（覆盖 libc hook / `syscall()` 包装抓不到的风控 SDK 直调；仅 arm64）。

- **默认 `false`**。它不是 MULTI/envmock 的一部分，按 app 显式打开。
- **与宿主 SIGTRAP 冲突**：抖音 41.7.0 的 `libsafemode.so`/`libnpth.so` 自己安装 SIGTRAP
  信号栈并在信号处理里拿 npth mutex；brk 产生的假 SIGTRAP 会触发宿主信号链路
  → ANR/死锁（实测 main 卡 NanoStorage 锁、LegoHandler 卡 libnpth mutex）。
- 开启时后台线程每 200ms 检查 `sigaction(SIGTRAP)`，一旦被宿主接管会立即把所有 brk
  还原为 svc 并停用守护（所以不会永久破坏；但 200ms 窗口内仍可能有假信号）。
- 建议：风控 SDK 用裸 svc 且 app 自带的崩溃/安全模式不是 SIGTRAP 信号体系时打开；
  抖音/带 npth/safemode 类 SDK 的 app 保持关闭。

### trace

构建期在 `ratel-config.json` 写入 `traceEnabled/traceClasses/traceMethods/traceStack`；运行时
在 LSPlant 就绪后由 `TraceRuntime` 用现有 hook 能力给指定类的声明方法安装 before/after 回调，
输出到 logcat tag `RatelTrace`（参数、返回值或异常，可选调用栈）。类按需延迟解析（最多等 120 秒，
每 500ms 重试），适合类在应用启动后才加载的场景；`byte[]` 参数最多打印前 32 字节 hex。
此外 `trace.native` 可对 **native 函数级** 做内存 hook：Dobby hook 指定 `lib!symbol`（lib 如
`libc.so` 或 app 原生库；null/空 lib 用 RTLD_DEFAULT），logcat tag `RatelNativeTrace` 打印寄存器
参数与返回值（整数/指针；arm32 最多 4 参，arm64/x86_64 最多 8 参），最多 8 个符号。
限制：不解析浮点/SIMD/结构体参数；热路径 libc 符号（如 clock_gettime）hook 可能死锁，优先
hook app 自己的 so；真正的逐指令 trace 仍用独立工具（unidbg/Frida Stalker）。
例：

```yaml
trace:
  enabled: true
  classes: com.example.app.SignUtils,com.example.app.CryptoHelper
  methods: sign,encrypt           # 空 = 所有方法（可能很多，慎用）
  stack: false
```

### hotModule.url

云端热发（1.x `HotModuleManager` 等价）：运行时在主进程启动时异步 GET 该地址，
响应格式沿用 1.x：`{"status":0,"data":[{"fileHash":"...","ossUrl":"...","enable":true}]}`；
逐个下载 `ossUrl`（apk 需含 `assets/xposed_init` 或 `assets/native_init`）到
`/data/data/<pkg>/files/ratel/hot/modules/`，**下次启动**由模块加载器加载，与
`modules.embed` / `modules.dev` 并存。`enable=false` 跳过；已存在同名文件不重复下载。
需要宿主 app 有网络权限；服务端需自建。
