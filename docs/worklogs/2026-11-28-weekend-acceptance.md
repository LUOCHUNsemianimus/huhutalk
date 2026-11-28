# HuhuTalk 周末计划进度与双端验收

2026-11-28，NeoForge 1.21.1，分支 `codex/selfie-001`。车万女仆可选依赖的共同基线为 `553bae0`。本轮自动和手动双端验收对应 `d073bf8`，源码指纹为 `5be66f4be10212e9965f11ce763f6678de7719dac2f0e153ba019998792017e8`。本次记录覆盖本地开发分支。

## P0 · 基础架构

| 目标 | 当前状态 |
| --- | --- |
| 车万女仆解耦 | 已落地。无女仆的客户端、专用服和双玩家通讯均已实机运行。有女仆的通话动作与构图也有独立回归记录。 |
| 玩家联系人及通讯 | 已落地。玩家与女仆沿用同一联系人页和 `ChatPage`。在线陌生人自动出现，互动后保留为联系人，离线后可继续查看历史。文字、图片、语音消息、表情、游戏内物品附件和音视频通话已接入，分别有相关双端验证。拨号从聊天页工具发起。 |

## P1 · 通讯与拍摄体验

| 目标 | 当前状态 |
| --- | --- |
| 设置页迁移到顶栏头像 | 已落地。无女仆实机覆盖悬浮和手持手机的设置抽屉。原设置标签移作动态页计入 P3。 |
| 消息气泡、未读数量、进出动效 | 已落地，消息通知和未读有双端实机证据。用户通过本次紧凑版气泡。 |
| 语音和视频来电、铃声 | 真人来电的接听、拒绝和铃声已有实机验证，横幅绘制在手机内。女仆主动呼入及其来电横幅随 P4 的主动通话接入。 |
| 视频通话持握姿势 | 已落地。视频举机，真人主手持机的第一人称走单手渲染。有女仆的通话动作与酒狐构图已有专项修改。 |
| 玩家与女仆前后摄切换 | 已落地。双端实机验证两名玩家可独立换摄，女仆侧已接入切换工具和画面渲染。 |
| 玩家视频高 FOV 自拍 | 已有实现，双端实机在 FOV 100 取得有效前摄画面。 |
| 主副手自拍渲染换手 | 已落地，有两手实际成片的隔离验收证据。 |
| 玩家合照请求、女仆寻找拍摄点 | 待做。当前女仆自拍工具参数为构图与滚转。 |
| 自拍及拍摄横屏 | 已落地，无女仆相机夹具验证横竖成片。 |
| 三级好感度解锁搂脖子合照及受伤效果 | 待做，依赖双人合照。 |

本轮补充的挂起恢复和本机播放帧率已实测。退出视频页后会话保持连接，点击顶部气泡恢复同一通话和页面。仅 Alice 设为 15 FPS 时，Alice 实际显示 13.45 FPS，Bob 保持「无限制」并显示 25.72 FPS。两侧均为「无限制」时，此场分别测得 46.88 和 47.23 FPS。低档位在本机 JPEG 解码前筛帧，可减少解码和纹理上传。来电、挂起、消息气泡已缩小，悬浮手机的气泡随 GUI 倍率调整。用户实机通过帧率与气泡。自动验收验证语音数据转发，真人麦克风和扬声器听感没有单独取证。

支撑记录见 [设置与相机夹具](../../../.workflow/projects/huhutalk/runtime/daytime-fixtures/weekend-p1-06c-camera-framing-fixture/no-maid-client-camera-8ea75aed61a2438d82bc6cb13afd6e2a/fixture-result.json)、[女仆通话回归](../../../.workflow/projects/huhutalk/runtime/daytime-fixtures/weekend-p1-05c2-maid-call-merged-regression/maid-call-animation-05c88030622843beadf2c1836869e9d1/fixture-result.json)。

## P2–P4 · 社交与自主生活

| 阶段 | 已有基础与待交付目标 |
| --- | --- |
| P2 社交基础设施 | 现有女仆手机归档、单会话检索和 Agent 观察可以复用。生活处境档案、从人格提示词提取社交属性、跨原生记忆及私聊/群聊/空间的统一检索与权限、社交调度和 LLM 仲裁接口、自主行为开关与活跃度/Token 预算均待交付。 |
| P3 群聊与空间 | 玩家和女仆混合群聊、女仆互回与有限轮次群聊、动态入口、玩家图文/语音/表情发帖、女仆评论与回复工具、生活状态发帖、Agent 分享至空间/私聊/群聊均待做。女仆空间已确定支持「公开」和「仅主人可见」，女仆本人及主人均可设置。 |
| P4 自主生活 | 玩家成就和世界事件接入、女仆主动发消息和音视频呼入、性格与处境触发诉求、当面提醒群聊未读、自主集体活动、模拟冒险与纪念记录、真实 Agent 集体冒险均待做。 |

独立 Agent 线已有洞穴入口、可达候选和矿物观察，以及部分基础采集和换镐的实机证据。任务区域全域扫描、洞穴结构和工具辅助搜索仍需按新目标验证。已记录的自然首铁局未获得铁锭，完整生存任务链仍待验证。有限视角探索是后续独立目标。见 [Agent 最新可核对的能力实测](../../../.workflow/projects/huhutalk/work/huhutalk-first-iron-20261126-capability-results.md)。

## 验收现场归档

本轮归档了 9 份已结算的双端现场，包括 5 份正常关闭的手动现场、3 份通过的自动现场和 1 份失败的自动现场。记录逐份保留源码指纹、SHA-256、日志和结果，带存档的现场随目录一同保留。失败局是验收驱动读取横幅整型偏移时类型转换错误，修正后同一场景通过。

| 用途 | 记录 |
| --- | --- |
| 本轮人工通过 | [手动结算](../../../.workflow/projects/huhutalk/fixture-archive/daytime-fixtures/acceptance-local-fps-manual/no-maid-player-manual-4e7ddd0d43db43f0a4fb09caba62a52b/fixture-result.json) |
| 本轮自动验证 | [通过回执](../../../.workflow/projects/huhutalk/fixture-archive/daytime-fixtures/acceptance-local-fps-runtime/no-maid-player-live-media-411cecc3a04d4b098869a33bf99bdcb7/fixture-result.json)，[Alice 测量](../../../.workflow/projects/huhutalk/fixture-archive/daytime-fixtures/acceptance-local-fps-runtime/no-maid-player-live-media-411cecc3a04d4b098869a33bf99bdcb7/results/alice/alice-live-video.json)，[Bob 测量](../../../.workflow/projects/huhutalk/fixture-archive/daytime-fixtures/acceptance-local-fps-runtime/no-maid-player-live-media-411cecc3a04d4b098869a33bf99bdcb7/results/bob/bob-live-video.json) |
| 首次脚本错误 | [失败回执](../../../.workflow/projects/huhutalk/fixture-archive/daytime-fixtures/acceptance-local-fps-runtime/no-maid-player-live-media-07038d61e9ce47948cb7a18a9c7a2e49/fixture-result.json) |
| 同轮其他现场 | `weekend-manual-acceptance`、`unified-phone-manual-acceptance`、`acceptance-chat-tools-manual`、`acceptance-call-resume-cadence`、`acceptance-player-fps-cadence`、`acceptance-player-fps-manual`，均位于项目 `fixture-archive/daytime-fixtures`，每份含 `archive-record.json`。 |
