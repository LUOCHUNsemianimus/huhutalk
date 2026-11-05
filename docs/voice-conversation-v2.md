# 手机双向语音 v2 交接

状态：产品录音/协议/服务路径已实现并通过上游审查；本文件记录当前真实边界与原生验收方式。
v1 的固定试听/单向语音历史见 [voice-bubbles-v1.md](voice-bubbles-v1.md)，不再代表当前完整能力。

## 当前实现

- `huhutalk_send_voice(text)` 已通过 `ToolRegister` 注册。女仆模型可在手机聊天中自主选择发送一条独立语音；一轮回调最多 1 条，重复同 text 幂等，不替换为不同 text。普通文字回复不会自动做全量 TTS，只有工具意图在最终回复成功后消费。
- 玩家按住说话录音产生同一份 WAV：本地先分块上传原声，同时把同一份字节交给 STT。识别成功时 transcript 随 COMMIT 落盘，并走一次原 `MaidChatHandler` 聊天；识别失败或空转写仍保存原声，可点击回听，不触发 LLM。
- 单次录音 19 秒硬停；松手/硬停后最多等待 30 秒识别。上传用 Token/requestId 绑定，换世界、登出或取消会作废票据；离开聊天页/手机隐藏会重置播放位置并关闭旧 Clip。
- 支持 ALIYUN / TENCENT / SILICONFLOW 三个本地麦克风 STT 站点，可取到本地 WAV；PLAYER2 是远端录音，只能保留旧文字识别路径，不能保存原声。
- 语音合成暂时复用 TLM `aliyun` 站点的 key 读取（不复制 key、不写回配置）；独立语音设置/独立 key 仍属后续工作。
- READY 只表示已投递/落库，不自动播放；玩家点击气泡才真实加载 JavaSound Clip。

## 验收与证据

- 固定 build 当前通过；本轮文档/文案/断言改动后由上游再次运行。
- 单测：175 tests，0 failures，0 errors，1 个既有权限 skip。
- 资源审计：473 个语言键独立审计通过（上游脚本）。本轮只改一条中英文值，仍需上游重跑独立资源审计。
- 原生驱动已完成过 full 60 checks / replay 21 checks；但 07 调整了失败基线断言与 READY 文案，最终两轮必须由上游重新运行，本文件不编造最终帧值或最终截图结论。
- 原生验收驱动在独立 `runVoiceConversationSmoke`：

```bat
gradlew.bat runVoiceConversationSmoke -PvoiceConversationSmoke -PvoiceSmokePass=2 -PvoiceConversationMode=full -PvoiceSmokeCredentialSource=<显式授权 aliyun llm.json>
gradlew.bat runVoiceConversationSmoke -PvoiceConversationSmoke -PvoiceSmokePass=2 -PvoiceConversationMode=replay
```

full 必须显式提供 credentialSource，只把 key 写入隔离站点内存并在 READY/停服恢复；replay 不传 key，不触发 STT/LLM/TTS，只读取同存档三条语音并真实回放。产物与截图在 `runtime/voice-bubble-results`（`conversation-full.json` / `conversation-replay.json` / `conversation-fixture.json`）。

## 明确局限

- 测试采集使用本地生成的 16kHz/mono/16bit 3 秒 tone，不是用户口述；STT 是模拟适配器，未验证真实云端识别准确率。
- 测试 LLM 是本地适配器，未验证真实模型是否会选择该工具；工具调用路径本身是真实 `HuhuTalkChatCallback` + `VoiceMessageService`。
- 女仆 tool 语音使用真实 Qwen TTS（显式授权 key），真实协议/网络/服务端 store/历史/JavaSound 回放均参与；没有打开真实麦克风，也没有录制用户声音。
- 本文件不代表上游最终验收结论；最终以当前源码构建、独立资源审计和上游实际 full/replay 结果为准。
