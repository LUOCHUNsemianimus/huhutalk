# 2026-10-29 Forge 1.1.1 移植收尾

## 目的与范围

把 NeoForge 1.1.1（`896a4f0`）的历史检索/引用、救援叙事开关、文本物品并发上下文、豆包预设与平台图标等
增量落到 Forge 1.20.1 分支（基线 `2a4a039`）。本日志记录本轮 Forge 1.1.1 移植、检查与文档收尾过程，
不新增功能；不修改用户原 pianchang 实例与 NeoForge 主工作树。

## 实际平台适配边界

- Minecraft 1.20.1 / Forge 47.4.16 / Java 17 / 车万女仆 1.5.3 Forge（最低 1.5.3）。
- 客户端与服务端必须同更；协议 `forge1201-phone-quote-v2`，与旧 1.1.0 Forge 不兼容。
- 服务端归档/图片/传输存储页在 1.1.0 Forge 已存在；本版增量不含这些“首创”声明。
- 成品目标 `build/libs/huhutalk-1.1.1-forge1.20.1.jar`；尚未提交/推送、无新 GitHub Release。

## 检查证据

- 06/07/08 阶段固定离线构建通过，测试源与 gametest 均编译；10 最终文档版构建与源码指纹匹配。
- 11 把 JUnit 工作目录与 `user.dir` 隔离到 `build/test-runtime`；53 项在新环境真实执行通过，
  仓库根 3 份已跟踪日志构建前后字节不变（上游按保存的 SHA 独立核对）。
- 53 项 JUnit 保持（49 同源 + 4 真实 Forge wire），456 个自有双语键审计通过。
- 原生 94 checks + 6 张逐张审核截图；Forge 专用服 3 个 GameTest `All 3 required tests passed`。
- 救援叙述关闭 + 死亡掉手机原生三阶段 PASS：真实复活/补给发生，三种救援 Kind 均不播报。
- 10 两处注释修正：`build.gradle` 的 JUnit 说明改为“保留测试失败导致构建失败的默认行为”；
  `ForgeSupplyRescueSmoke` 的 Gradle 开关注释纠正为 `-PsupplyRescueNarrationOff`，代码不变。

## 保留的失败与停止现场

- 09 仅初始化、未付费派发/未构建：上游过早预复制文档导致准入护栏拒绝续派；纯复制文件已移回
  `work/forge111-phone-memory-template.md`，未重置旧任务。
- 05 第二次 Gradle 实际 BUILD SUCCESSFUL，但因 JUnit 新生成的 `logs/debug*.log[.gz]` 被源码指纹误收集而阻塞；
  06 通过 `.gitignore` 只遮住新增日志后取得当阶段稳定构建；11 再隔离 Test 工作目录，从根源避免改写原 tracked 日志。
- 原生 01 的 94 checks 通过但六图看不到引用气泡：初始化未从自动 MODEL 切到 O 浮窗，07 修为
  `!isFloatingScreen()` 时真实 toggle，复跑后六图通过。
- 早期 SDK/依赖缓存与生成日志导致的停止均保留；最终绿灯来自 06/07/08/10，不掩盖失败。

仓库根 `logs/debug-1.log.gz`、`debug.log`、`latest.log` 是基线已跟踪文件，本轮不删除、不改写、不 `git rm`。
后续是否由上游保留当前副本、恢复原始 tracked 日志并另做最终固定构建，以届时实际记录为准；本日志不把
尚未执行的恢复写成已执行。

## 未验证范围

- 真实付费模型自主 `tool_call`、1.1.1 正常游玩与用户视觉体验仍待验收。
- 最终包审计（版本/Java 17/关键类/gametest 与测试库排除/资产许可/SHA256）由上游完成。
- 归档采集为 `partial`；本地清理不删服务端归档；MFM 适配 SPI 未实现。

## 上游最终收尾

本轮测试产生的仓库根日志已完整另存项目隔离 runtime/forge111-junit-root-logs-archived；两份曾改写的 Git 已跟踪日志已恢复为本任务起始基线字节，其他日志均保留。JUnit 后续输出位于 build/test-runtime/logs，不回退任何生产功能或归档数据。最终状态的固定构建绑定步骤 12，打包核验记录于工作流 work/forge111-final-audit.json；正常使用及真实模型验收仍由用户执行。
