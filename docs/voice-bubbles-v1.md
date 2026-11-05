> **v1 历史说明**：本文记录的是早期“固定试听文本 / 单向语音气泡”阶段及其当时证据，保留原始事实不回改。当前已实现双向语音、玩家原声分块上传、识别失败可回听和 `huhutalk_send_voice` 工具语音，请以 [voice-conversation-v2.md](voice-conversation-v2.md) 为当前实现入口；本文不再表示当前只有固定试听能力。

# 手机语音消息 v1 交接（服务端 + 客户端接线 + 原生验收）

状态：服务端主路径与协议已冻结；客户端 `VoiceMessageClient` / `PhoneVoicePlayer` / `ClipVoiceBackend`
与聊天页语音气泡已接线，并已在 Windows 本机原生驱动中完成实际游戏验收。首次 pass1 真实云合成成功，
但收机检查失败；04 修复 `PhoneOverlay.hide()` / `doHideNow()` 后，两次独立无 Key pass2 完整通过。
**不声称所有运行都通过**：attempt-1 保留原失败现场；修复后只重跑了无 Key 回放，没有再次付费合成，
因此也没有新的 pass1 全绿结论。
本文件记录公共接口、握手、线程契约、当前实现边界和实际验收证据，不重复源码。

## 冻结公共接口

- `com.huhutalk.common.voice.VoiceMessageRef(messageId, contentHash, byteSize, durationMillis, serverWorldId)`
- `com.huhutalk.common.voice.VoiceProtocol.Request(requestId, maidStableId, messageId, expectedServerWorldId, operation)`
  - `Operation.SYNTHESIZE | READ`
  - `toJson()` / `decodeJson(String)`
- `com.huhutalk.common.voice.VoiceProtocol.Response(requestId, maidStableId, messageId, serverWorldId, status, error, text, ref, chunkIndex, chunkCount, data)`
  - `Status.GENERATING | READY | CHUNK | ERROR`
  - `toJson()` / `decodeJson(String, byte[])`（音频字节走网络包独立字段）
- 网络包：`C2SVoiceMessagePacket(payloadJson)`、`S2CVoiceMessagePacket(metadataJson, data)`
- 服务端入口：`VoiceMessageService.handle(ServerPlayer, Request, Consumer<Response>)`、
  `onPlayerGone(UUID)`、`onServerStopping(MinecraftServer)`

限额：`MAX_CHUNK_BYTES = 24576`，`MAX_AUDIO_BYTES = 2 MiB`，`MAX_CHUNKS = 86`，
`MAX_TEXT_CHARS = 500`。分块固定从 0 开始，客户端按 `ref.byteSize()` / `chunkCount` 顺序重组。
共享网络版本：`huhutalk-phone-voice-v1`。

## 客户端必需的世界握手（不合成、不收费）

1. 初次 `SYNTHESIZE` 前**不需要**先打开档案页。客户端先发送
   `expectedServerWorldId = "voice-bootstrap"`（合法 sentinel）。
2. 服务端在读取音频库或调用 TTS 之前比较世界，返回
   `ERROR / STALE_WORLD`，其中 `serverWorldId` 是实际 `originWorldId`。
3. 客户端从该响应学习实际 worldId，随后用**同一 messageId、新的 requestId** 重发一次。
   该握手响应不返回 ref，也不触发合成或计费。
4. `READ` 同样在任何后台音频读取前核验 `expectedServerWorldId`；不匹配直接
   `STALE_WORLD` 并带实际 worldId。客户端**不得**自动改写已有 `ref.serverWorldId`
   后重试，必须走用户重新生成流程。

## 线程与状态

- `handle` 必须在服务端主线程调用；所有 `sink` 回调也在主线程。
- 每个 `MinecraftServer` 首次请求时在主线程创建 `State`，`originWorldId` 在主线程解析一次并
  写入不可变字段；后台只读该字符串，不访问 `SavedData` / `ArchiveService`。
- SYNTHESIZE：后台查已有记录 → 不存在才回主线程 `QwenTtsClient.synthesize`（主线程取凭据快照）
  → 后台保存 → 主线程 READY。已有记录直接返回同 ref，不重复付费。
- READ：纯音频库读取，永不重新合成。每玩家一次 READ 未发完前不接受第二次，READ 间隔至少 5 tick，
  每服务器最多 4 个后台读取任务。
- 投递前复查连接、maid 归属和世界；登出/停服取消挂起 future 并释放槽位。
- `Outcome` 异常路径必定携带非空 `VoiceException.Code`（未分类运行时异常归为 `IO`），
  成功结果必定含 message / MP3 info / worldId；不存在把 `null` 当成功继续投递的路径。

## 客户端当前实现（已编译，已原生验收）

- `VoiceMessageClient`：封装 SYNTHESIZE / READ 请求与分块重组；生成中防 pending 覆盖，
  bootstrap 匹配非 STALE 的 ERROR 及时失败，READY 后写入 `ChatHistoryStorage`。
- `PhoneVoicePlayer`：聊天页持有的播放器；`toggle(VoiceMessageRef)` 切换播放/暂停，
  `stateFor(ref)` 返回 `IDLE / LOADING / PLAYING / PAUSED / FAILED`，`reset()` 停止播放并释放 Clip；
  `tickActive()` 在离开有效页面时兜底 reset。`resetAll()` 为幂等静态入口（先摘 `active` 再 reset，无 active 时 no-op）。
- `ClipVoiceBackend`：原生端 MP3 解码播放；MUTE 状态与每次 start 刷新增益已修正。
- `ChatHistoryStorage`：`ChatMessageEntry` 支持 `voice`（旧 9/8/7 参构造兼容，缺字段为 null），
  `appendVoice` 按 messageId 去重；最后一条为语音时预览键为 `gui.huhutalk.chat.preview.voice`。
  历史只保存 `VoiceMessageRef`，**不保存播放进度**，重新打开从 0 开始。
- `ChatPage`：`ChatMessage.voice` 保留引用；打开页面/收到 READY revision 时恢复历史语音；
  语音条绘制、滚动高度、点击命中共用 `voiceBubbleMetrics`；点击语音条调用
  `voicePlayer.toggle(ref)` 并请求重绘，命中范围仅消息可见区内的气泡本体。
- 语音条窄宽度时声纹减少根数并收窄，状态文字按实际剩余宽度截断，不与播放图标重叠。
- 实机同时显示两条原生圆角语音气泡（生成条 + 既有 probe fixture 条），声纹、秒数、
  播放/暂停状态显示正常；点击驱动真实 JavaSound `Clip`，非假 handle。
- 收机生命周期：`PhoneOverlay.hide()` 一开始收起就调用 `PhoneVoicePlayer.resetAll()`，
  `doHideNow()` 也调用，覆盖模型手机离手等直接隐藏路径；不再依赖 `tickActive()` 在下一次
  客户端 tick 观察隐藏（隐藏与再次 toggle 可能落在同一 tick），重复调用幂等。
- 语言键：`gui.huhutalk.chat.voice_loading / voice_play_failed / voice_seconds /
  voice_preview_title / voice_generating / voice_ready / voice_generate_failed /
  preview.voice`；`voice_seconds` 仅一个 `%s` 占位，其余无参数。
- 手动入口（本阶段）：聊天页底部 `+` 面板 → 语音试听（固定试听文本）发起生成；
  点击语音气泡播放/暂停；切页/收机/进入相机/重新加载均按上述生命周期停止并归零。

## 原生两次启动验收驱动（已实际运行）

`-PvoiceBubbleSmoke` 提供 `runVoiceBubbleSmoke`，游戏目录固定为
`runtime/voice-bubble-client`，QuickPlay 世界 `voice-bubble-smoke`，窗口 2048x1280，
主场景 GUI 2 / FOV 70；驱动源码只在 `src/debugSmoke`，不进入正式 jar。

```bat
gradlew.bat build -PvoiceBubbleSmoke -PvoiceSmokePass=1 ^
  -PvoiceSmokeCredentialSource=D:/Moddevelop/MDK-1.21.1-ModDevGradle-main/run/config/touhou_little_maid/sites/llm.json
gradlew.bat runVoiceBubbleSmoke -PvoiceBubbleSmoke -PvoiceSmokePass=1 ^
  -PvoiceSmokeCredentialSource=D:/Moddevelop/MDK-1.21.1-ModDevGradle-main/run/config/touhou_little_maid/sites/llm.json

gradlew.bat runVoiceBubbleSmoke -PvoiceBubbleSmoke -PvoiceSmokePass=2
```

- pass1：核验世界真实路径、和平难度与 80 自然 tick 等待；真实 `ChatPage` 面板语音试听点击
  发起 SYNTHESIZE，临时读取上游传入的 aliyun `secret_key` 注入隔离 TLM 站点内存，READY
  立即恢复旧值；真实网络/服务端 store/S2C/history 后写 `fixture.json`。另把既有
  `runtime/voice-v1-cloud-probe/probe.mp3` 作为同 owner/maid 的第二条 fixture，仅用于
  换条单通道验证，不是新云生成。
- pass2：读取同一 `fixture.json`、stableId/messageId 和同一存档，**不读取、不请求 key**，
  仅做服务端 hash 复核与真实 READ 回放。
- 两条 pass 都检查：READY 不自动播放；点击气泡后真实 `Clip` 帧推进；暂停 10 tick 帧固定、
  继续帧增长；切页/收手机/相机清零并关闭旧 Clip；加载中切页晚到也不 PLAYING；自然结束
  IDLE/0；客户端移除女仆实体后仍可 READ；owner 改他人时显式生成快速 NO_PERMISSION 且不写历史。
- 输出：`runtime/voice-bubble-results/result-pass-1.json`、`result-pass-2.json`、
  `fixture.json`、`01-ready.png / 02-paused.png / 03-playing.png`。任一 required 检查缺失、
  失败、截图未写入或 240 秒硬超时，`completed=false`；驱动只 `mc.stop()` 自己的测试 JVM。

### attempt-1：首次真实 pass1（部分失败，现场保留）

- 真实云合成成功：53851 bytes / 2688 ms；READY 后不自动播放；存档历史与真实 `Clip`
  播放/暂停/续播主路径成功。
- **收机检查失败**：`phoneHideReset` 未通过。隐藏与下一次 toggle 可能在同一客户端 tick
  完成，`tickActive()` 看不到隐藏窗口，旧 Clip 未及时停止。
- 该次失败证据原样保留为 attempt-1，不覆盖、不重写。

### 04 修复（已审核）

- `PhoneOverlay.hide()` 开始收起时立即 `PhoneVoicePlayer.resetAll()`；`doHideNow()` 同样
  reset，覆盖模型手机离手等直接路径，幂等安全；不改页面 `onClose` 既有逻辑。
- 调试驱动 case19 在确认手机不可见后，再等满 2 个完整客户端 tick 才断言 `IDLE + 0`
  并重新 toggle；保留 60 tick 隐藏超时失败，未降低既有断言。

### attempt-2：04 后两次独立无 Key pass2（完整通过）

两次均从同一存档与 `fixture.json` 回放，**未再次付费合成**，也不读取 key：

- 两次均为 50 个 required 检查、56 个总 check，`missing` / `failed` / `errors` 为空，
  `completed=true`。
- 第一次 pause 帧 6513 → resume 帧 8193；第二次 pause 6753 → resume 8433；
  均为后台真实 `Clip` 帧，结束时 `IDLE` 且 position 0。
- 实际显示 2048x1280、GUI 2、FOV 70、俯仰 0；两条原生圆角语音气泡及声纹/秒数/播放暂停正常。
- 切页、收机、相机、加载取消、owner 错误、客户端实体移除后回放全部通过。
- 证据：
  `D:/Moddevelop/.workflow/projects/huhutalk/runtime/voice-bubble-results/attempt-2-pass/result-pass-2.json`
  与 `D:/Moddevelop/.workflow/projects/huhutalk/runtime/voice-bubble-results/result-pass-2.json`。

## 边界与尚未验证

- 目前生成入口只有聊天页 + 语音试听，试听文本固定；独立 Key 设置界面与自动回复生成
  不在本阶段。
- 暂时复用 TLM aliyun 既有 key；历史 READ 不依赖 Key（pass2 已验证无 Key 回放）。
- 仅完成 Windows 本机原生验收，不声称跨平台或独立服务器测试。
- 第二次 pass2 是复用已云生成并保存的真实消息回放，不等于再次通过一次新的 pass1 合成；
  attempt-1 的收机失败结论仍作为历史保留。
- 自动化测试：134 tests、0 失败、0 错误、1 个既有权限 skip；语言资源在 02c2 独立审计。
- 真实 key 文件只由上游运行时通过 project property 传入，driver 不保存、不打印 key 或原始 JSON。
