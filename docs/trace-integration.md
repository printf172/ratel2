# 算法分析用 trace 项目调研（2026-12-26）

结论前提：**unidbg、ratel2、UniXposed 仍按独立项目使用**；ratel2 自己内置了 Java 方法级
trace（`project.yaml` 的 `trace.*` → `TraceRuntime`，logcat `RatelTrace`）和 native 函数级
trace（`trace.native` 的 `lib!symbol` → `RatelNativeTrace`，Dobby inline hook），见
[project-yaml.md](project-yaml.md)；不依赖也不集成 unidbg/Frida；逐指令级 trace 仍用外部工具。

当前本地 unidbg：`/Users/wangjie/IdeaProjects/printf172/unidbg`（fork `printf172/unidbg`，
HEAD `74789253`）。这台 Mac 跑不了 unidbg，需要时放到 209 服务器上跑；目前没有必须运行
unidbg 的任务。

## 候选对比

| 项目 | 语言/许可 | 活跃度 | 能力 | 集成判断 |
|---|---|---|---|---|
| [unidbg](https://github.com/zhkl0228/unidbg) ★5.4k | Java / Apache-2.0 | 非常活跃（2026-12 仍在更新） | 模拟 Android native `.so`；`traceCode` 指令 trace、`traceRead/traceWrite` 内存 trace、`traceKtr`；支持 MCP/AI 调试、agent skill；ARM32/ARM64 | 离线还原 native 算法独立工具；用本地 fork，需在 209 服务器运行 |
| [Frida](https://github.com/frida/frida) ★23k | Meson / 自定义许可 | 非常活跃 | 动态注入、`frida-trace`、Java/native hook、Stalker | 独立外部工具；检测面大 |
| [MikuTrace](https://github.com/ltlly/MikuTrace) ★46 | Rust / NOASSERTION | 活跃（2026-12） | Frida 17.x Stalker ARM64 指令级采集 + WebUI + AI 友好 query | 真机动态 trace 候选；许可需先和作者确认 |
| [GumTrace](https://github.com/lidongyooo/GumTrace) ★493 | C / 无许可 | 活跃 | Frida Gum Stalker ARM64 指令级 trace，支持 Android/iOS | 功能强但**无许可证**，只能研究/自用，32 位不支持 |
| [stalker_trace_so](https://github.com/oacia/stalker_trace_so) ★346 | Python / MIT | 2025 | IDA 插件，解决 frida-trace 无法在 so 加载时 trace，生成 Frida 脚本 | MIT，可独立使用/借鉴脚本 |
| [CYRUS-STUDIO/frida_stalker](https://github.com/CYRUS-STUDIO/frida_stalker) ★109 | JS / 无许可 | 2025 | Stalker 反 OLLVM：函数调用/参数/调用栈/指令寄存器 trace | 学习参考；无许可 |
| [jnitrace](https://github.com/chame1eon/jnitrace) ★1.8k | TS / MIT | 2023 | Frida 的 JNI API 调用 trace | JNI 层（非指令级），MIT；独立外部工具 |
| [stackplz](https://github.com/SeeFlowerX/stackplz) ★1.5k | C / Apache-2.0 | 活跃（2026-07） | eBPF syscall trace + 64 位 so uprobe/硬件断点，打印参数/栈/寄存器 | 许可好、活跃；需 root、内核 5.10+，仅 ARM64；本机（5.10.198、root）满足；独立 root 工具 |
| [ZenTracer](https://github.com/hluwa/ZenTracer) ★476 | Python / 无许可 | 2019 已归档 | Frida Java 方法 trace GUI | 已废弃，不推荐 |
| [Jarida](https://github.com/BitTheByte/Jarida) ★132 | Java | 活跃 | Jadx + Frida 的 Java 方法 trace/改返回值 GUI | Java 层思路可参考；非 native 算法 |

## 使用建议（ratel2 已内置 Java 方法 trace；外部工具仍独立）

1. **离线 native 算法分析**：直接用本地 unidbg（`/Users/wangjie/IdeaProjects/printf172/unidbg`），
   需要时到 209 服务器上跑；`traceCode/traceRead/traceWrite/traceKtr` 与 MCP 都是它自身能力，
   与 ratel2 无关，不用改 ratel2 代码。
2. **真机指令级 trace**：按场景选独立工具——MikuTrace（Frida 17，WebUI/AI query，先确认许可）、
   GumTrace（无许可仅自用）、stalker_trace_so（MIT，IDA 插件）；它们都不进 ratel/UniXposed
   产物。
3. **JNI 层**：jnitrace（MIT，Frida）；**系统调用/so uprobe**：stackplz（Apache-2.0，需 root、
   内核 5.10+、仅 ARM64）。
4. **Java 层**：ratel2 已内置配置驱动的 Java 方法 trace（`project.yaml` `trace.enabled/
   classes/methods/stack`，输出 logcat `RatelTrace`）；UniXposed 也可按需自行扩展 Java trace。
   这两者是各自项目功能，不引入第三方项目。

## 对当前设备的适配

- 本机 Redmi 22011211C：HyperOS OS1.0 / Android 14 / kernel 5.10.198 / root；`stackplz` 的
  内核/root 条件满足但不支持 32 位进程；快手/小红书为 armeabi-v7a，真机 Stalker 方案只覆盖
  64 位（GumTrace/MikuTrace 都是 ARM64）。
- 32 位 so 更适合用 **unidbg** 离线模拟分析（支持 ARM32），与当前 ratel 的 v7a 运行时方向互补。
