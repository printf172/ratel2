# 算法分析用 trace 项目调研与集成建议（2026-12-26）

目标：给 ratel2 增加「分析算法」的 trace 能力。区分三条路线：离线模拟 native `.so`、
真机指令级 Stalker trace、Java/JNI 层 trace。

## 候选对比

| 项目 | 语言/许可 | 活跃度 | 能力 | 集成判断 |
|---|---|---|---|---|
| [unidbg](https://github.com/zhkl0228/unidbg) ★5.4k | Java / Apache-2.0 | 非常活跃（2026-12 仍在更新） | 模拟 Android native `.so`；`traceCode` 指令 trace、`traceRead/traceWrite` 内存 trace、`traceKtr`；支持 MCP/AI 调试、agent skill；ARM32/ARM64 | **首选集成**：唯一库形态 + 许可清晰 + Java 可直接嵌入/独立 module；适合离线还原签名/加密算法 |
| [Frida](https://github.com/frida/frida) ★23k | Meson / 自定义许可 | 非常活跃 | 动态注入、`frida-trace`、Java/native hook、Stalker | 外部工具，不嵌入；检测面大 |
| [MikuTrace](https://github.com/ltlly/MikuTrace) ★46 | Rust / NOASSERTION | 活跃（2026-12） | Frida 17.x Stalker ARM64 指令级采集 + WebUI + AI 友好 query | 真机动态 trace 最贴合现在的 AI 工作流；许可需先和作者确认，先作为外部伴随工具 |
| [GumTrace](https://github.com/lidongyooo/GumTrace) ★493 | C / 无许可 | 活跃 | Frida Gum Stalker ARM64 指令级 trace，支持 Android/iOS | 功能强但**无许可证，不能内嵌分发**；可参考/外置，44 位/32 位不支持 |
| [stalker_trace_so](https://github.com/oacia/stalker_trace_so) ★346 | Python / MIT | 2025 | IDA 插件，解决 frida-trace 无法在 so 加载时 trace，生成 Frida 脚本 | MIT 可借鉴脚本；插件形态不适合直接嵌入 ratel |
| [CYRUS-STUDIO/frida_stalker](https://github.com/CYRUS-STUDIO/frida_stalker) ★109 | JS / 无许可 | 2025 | Stalker 反 OLLVM：函数调用/参数/调用栈/指令寄存器 trace | 学习参考；无许可不内嵌 |
| [jnitrace](https://github.com/chame1eon/jnitrace) ★1.8k | TS / MIT | 2023 | Frida 的 JNI API 调用 trace | JNI 层（非指令级），MIT；可选外部工具 |
| [stackplz](https://github.com/SeeFlowerX/stackplz) ★1.5k | C / Apache-2.0 | 活跃（2026-07） | eBPF syscall trace + 64 位 so uprobe/硬件断点，打印参数/栈/寄存器 | 许可证好、活跃；需 root、内核 5.10+，仅 ARM64；本机（5.10.198、root）满足；外部 root 工具 |
| [ZenTracer](https://github.com/hluwa/ZenTracer) ★476 | Python / 无许可 | 2019 已归档 | Frida Java 方法 trace GUI | 已废弃，不推荐 |
| [Jarida](https://github.com/BitTheByte/Jarida) ★132 | Java | 活跃 | Jadx + Frida 的 Java 方法 trace/改返回值 GUI | Java 层思路可参考；非 native 算法 |

## 建议

1. **ratel2 内集成首选 unidbg**（Apache-2.0，Java，活跃，带 MCP/AI）。做成可选 Gradle module
   `emulate`（不进 runtime 核心，不增加 base CLI 体积），提供 `ratel emulate`：
   - 从 `project.yaml`/APK 读取 native lib 与 ABI（含 armeabi-v7a），加载 `.so`；
   - 设置 export/symbol、JNI 环境、参数与内存；
   - 支持 `--trace-code`/`--trace-read`/`--trace-write`/`--trace-ktr`，导出 `.ktr` 给
     KernelTrace 分析；可选 `--mcp` 给 AI 调试。
   - 注意：unidbg 的默认 Unicorn 后端是 GPLv2，若闭源分发需要复核/替换后端。
2. **真机指令级 trace 不默认内嵌 Frida/Stalker**：APK 检测面大、开销高（GumTrace 约 3 秒
   1G 记录），且 GumTrace 无许可、MikuTrace 许可待确认。用可选外部命令
   `ratel trace-native` 生成并驱动 Frida/MikuTrace 脚本；需要 root，不进入重打包产物。
   - 若只想看 so 加载时的函数调用流，借 `stalker_trace_so`（MIT）脚本形态；
   - 只看 JNI 调用用 `jnitrace`（MIT）；
   - 想要 eBPF 的系统调用/uprobe 栈/参数，`stackplz`（Apache-2.0，仅 ARM64 + root）。
3. **Java 方法级 trace 建议自研**：ratel 已有 LSPlant/Dobby 与模块 API，直接加一个内置
   trace 模块（按类/方法名过滤、记录 args/return/call stack，参考 Jarida/ZenTracer 的交互）；
   不引 Frida，能在重打包进程内工作，也不增加外部检测面。

## 对当前设备的适配

- 本机 Redmi 22011211C：HyperOS OS1.0 / Android 14 / kernel 5.10.198 / root；`stackplz` 的
  内核/root 条件满足但不支持 32 位进程；快手/小红书为 armeabi-v7a，真机 Stalker 方案只覆盖
  64 位（GumTrace/MikuTrace 都是 ARM64）。
- 32 位 so 更适合用 **unidbg** 离线模拟分析（支持 ARM32），与当前 ratel 的 v7a 运行时方向互补。
