# 语音基础能力 v1 交接（voice-foundation-20261104-04）

本步在 03 现场修正并发恢复测试夹具，补齐 future 取消契约、公开异常安全边界与
`onSubscribe` 完成态复查。仍不接 UI、不改聊天行为、不改配置，也不改
`VoiceAssetStore` / `BailianVoiceCredentials` / `VoiceMessage` 接口；未读取真实
key 文件、未调用真实云端 API、未做游戏内验证。

## 真实探测事实（上游独立 probe）

- 端点：`https://dashscope.aliyuncs.com/api/v1/services/audio/tts/SpeechSynthesizer`
- 模型/音色：`qwen-audio-3.1-tts-flash` / `longanhuan_v3.1`
- 实际返回的 `output.audio.url` 为 **http**：
  `http://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/...`
- 同一地址升级为 HTTPS 后可下载 74971 字节 MP3；probe 记录 sha256
  `344052172b8e0d9a3e12a09d0a4d7511f66ba7ab235959ad72f8b1768df14f17`。
- 探测摘要只读位置：
  `D:/Moddevelop/.workflow/projects/huhutalk/runtime/voice-v1-cloud-probe/result.json`

本实现不解析、记录或输出该 URL 的 query/signature。

## 公开接口

### `com.huhutalk.common.voice.VoiceMessage`

纯数据 record：`messageId, ownerUuid, maidStableId, text, createdAtEpochMillis,
contentHash, mimeType, codec, sampleRate, byteSize`。不保存云端 URL。

### `com.huhutalk.core.voice.BailianVoiceCredentials`

- `load()` 只在服务端主线程调用，精确读取 `AvailableSites.LLM_SITES.get("aliyun")`
  的 `LLMOpenAISite.secretKey`；缺失/类型不符/空 key → `NO_CREDENTIALS`，无 provider
  回退。
- `toString()` 不含 key。本步仍只读复用现有 key，后续可替换独立来源。

### `com.huhutalk.core.voice.QwenTtsClient`

- `production()`：默认北京端点、官方 OSS 下载策略、只读 aliyun 凭据。
- `endpointForWorkspace(String)`：迁移用显式 workspace 端点。
- `synthesize(String text)`：调用线程取凭据快照，后台执行 HTTP + 下载。
- 返回 future 被 `cancel(true)` 时立即标记 aborted、取消当前 exchange 与 body
  subscription，然后释放并发位；取消后不会从合成响应继续进入下载。取消与 transfer
  登记竞争时，后登记的 transfer 会看到 aborted 并同样关闭。
- `VoiceSynthesis.mp3()` 返回防御性复制。
- 每个 client 最多 **2** 个进行中任务；满则立即 `BUSY`。
- 注入的 `HttpClient` 必须是 `Redirect.NEVER`，否则构造时拒绝，避免 Authorization
  跨主机重定向。

### `com.huhutalk.core.voice.VoiceAssetStore`

- `new VoiceAssetStore(Path root)`；生产下一步建议 `world/data/huhutalk_voice`。
- `save(messageId, ownerUuid, maidStableId, text, time, mp3Bytes)`：同 messageId 同
  内容幂等；内容冲突 `CONFLICT`；同一 JVM 多个 store 实例共享 save 临界区。
- `read(ownerUuid, maidStableId, messageId)`：必须三者齐全并核对元数据归属、资产
  长度、hash 与 MP3 头；不提供任意路径读取入口。

## 下载 URL 策略（生产）

仅接受精确主机 `dashscope-result-bj.oss-cn-beijing.aliyuncs.com`：

- `http:` 仅允许默认端口 80 / 无显式端口，且 **无 userinfo**；升级为
  `https:443`，path/query 原样保留。
- `https:` 仅允许默认端口 443 / 无显式端口。
- 其他主机、`endsWith` 伪域名、userinfo、异常端口、其他 scheme 一律 `URL_REJECTED`。
- 测试 loopback 策略只在 `core.voice` 包内可见，生产不开放任意地址。
- 本阶段只覆盖北京一个地域。

## 资源与超时

- 使用 `HttpClient.sendAsync` + 有界 `BodySubscriber`，记录 `Flow.Subscription`。
- 单请求 30s、总任务 90s；超时/超限会 cancel subscription、cancel exchange，
  以 `TIMEOUT`（或超限对应 code）完成 future，不让后台 body 读取永久阻塞。
- `onSubscribe` 登记 subscription 后再次检查 body 是否已完成并 cancel，覆盖
  timeout/取消发生在初次 isDone 检查与登记之间的资源遗漏窗口。
- JVM 内固定 daemon 超时调度器 + 每 client 并发信号量；不会每次请求新建不关闭线程。
- 任务完成/失败/超时/取消统一释放并发位；取消先终止 transfer 再释放。
- 同步磁盘 I/O 仍由调用方在后台线程执行。

## 错误信息

- 从公开 future 传播的异常只保留 `code`、受控固定说明和 HTTP 状态；不保留原始
  cause/suppressed，避免 key、签名 URL、响应体随异常链泄漏。
- HTTP 错误只暴露状态码 + 固定白名单内的已知 `error code`；白名单外（即使字符集
  合法且恰好等于 key）一律折叠为 `unknown`，不回显原始响应体。
- 空白文本（`isBlank`）→ `TEXT_EMPTY`；超长 → `TEXT_TOO_LONG`。
- 所有响应读取都有界：JSON ≤64KiB，音频 ≤2MiB；错误响应同样按上限读取/截断。

## 存储、ID 与并发

```
<root>/assets/<sha256>.mp3
<root>/messages/<ownerUuid>/<maidStableId>/<messageId>.json
```

- 音频库与 PNG `ArchiveAssetStore` 分离；临时文件 + 原子替换；读时重验 hash/长度/MP3。
- owner 必须是规范 UUID；maid/messageId 使用 Windows 安全文件名：
  - 拒绝冒号/ADS、尾点、尾空格、路径分隔符与穿越；
  - 拒绝保留设备名 `CON/PRN/AUX/NUL/COM1..9/LPT1..9`（含扩展名，大小写不敏感）。
- 同一 JVM 内所有 store 实例的 `save` 走同一个静态临界区，检查 messageId、写资产、
  写元数据之间没有无锁窗口；并发同 ID 不同内容只有一方成功，另一方 `CONFLICT`。
  不提供多进程/多服务器共享同一世界目录的支持。
- 字节数组防御复制；元数据 JSON schemaVersion=1。

## 测试

`src/test/java/com/huhutalk/core/voice/`：

- `QwenTtsClientTest`：本地 JDK `HttpServer`（固定 4 线程 + After `shutdownNow`/
  `awaitTermination`），覆盖协议字段、下载无 Authorization、空/空白/超长文本、无 key、
  HTTP 错误不泄露响应体与 key、坏/超大 JSON、空/坏/超大音频、redirect 不跟随、请求超时、
  **headers 已发但 body 停滞时取消并释放**、慢下载取消、并发满 `BUSY`（latch 确认两个
  handler 已进入）、超时/取消后正常请求恢复（等待业务连接关闭）、future 取消传播与
  取消后不进入下载、完整异常链不泄漏假 secret/签名 URL、注入 redirect client 拒绝、
  官方 http→https 变换与伪域名/异常端口/userinfo 拒绝。
- `VoiceAssetStoreTest`：落盘重建读取、幂等/冲突、owner/maid 隔离与元数据归属、
  越界 ID、Windows 保留名/ADS/尾点、符号链接、音频/文本上限、防御复制、篡改资产、
  多 store 实例并发冲突单赢家与同内容并发幂等。

符号链接写入测试在 Windows 无特权环境下使用 JUnit `Assume` 跳过。

## 本步未验证

- 未读取任何真实 `llm.json`，未使用真实 key，未联网调用百炼。
- 未进入游戏；未接手机 UI、播放、聊天或归档迁移。
- 真实账号开通、地域/workspace 兼容性、音质与端到端手机体验由上游后续验证。
- 生产 Java 客户端真实 HTTPS 下载与 MP3 解码由上游独立验证：上游已用 74971 字节真实
  云样本重建音频库并完整解码 156 帧 / 24kHz 单声道 / 3.744 秒；本步下游测试仍只使用
  本地假 HTTP，不代表重新执行了云端调用。
