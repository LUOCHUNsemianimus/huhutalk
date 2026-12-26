# 更新日志 / Changelog

## 1.2.4.1 — Hotfix / 热修复

### English

**Minecraft 1.21.1 · NeoForge 21.1.243+ (21.1.x) · Java 21**

- Ask AI understands more everyday descriptions and follow-up questions. It can explain prerequisites, check supported local settings again after a change and keep related switches separate when you ask to adjust just one.
- Optional Deep Lookup is off by default. Open Ask AI → Chat & memory → Enable lookup for this session. It can share relevant local setting values with the model. Clear questions can be answered in one request. A tool lookup can add one paid request per question. Changes still require your approval.
- Fixed the UI style shortcut in Ask AI. It now opens the appearance options inside HuhuTalk.
- Eligible group owners can confirm a higher world interaction frequency and higher daily limits together when raising a group preset. Custom world quotas and personal sponsorship caps are preserved.
- Resetting the daily world allowance restores both group events and automatic requests. It does not refund previous charges or change personal sponsorship limits.
- Fixed the landscape transition and handset alignment when opening the camera from chat.

For multiplayer, install the same build on the server and all clients. Back up your world and configuration before updating.

### 中文

**Minecraft 1.21.1 · NeoForge 21.1.243+ (21.1.x) · Java 21**

- 问问 AI 改进了口语提问和连续追问，能解释功能前置条件，调整设置后可重新读取支持的本机值。只想改一个开关时，会区分需要保留的关联设置。
- 深度查询默认关闭，可在「问问 AI → 对话与记忆」中为本次会话开启。开启后，相关本机设置值可能发送给模型。明确的问题可一次回答，需要调用工具时每题最多增加一次付费请求。修改设置仍需玩家授权。
- 修复问问 AI 的界面风格跳转，现在会直达 HuhuTalk 内的外观设置。
- 群聊升档时，符合权限要求的群主可一次确认同步提高全服互动频率和每日额度。保留自定义全服额度及个人赞助上限。
- 重置今日全服额度会同时恢复群事件和自动请求次数，个人赞助额度不变，已产生的费用不退。
- 修复从聊天内打开相机后切换横屏时缺少握持过渡动画和手机错位的问题。

联机请在服务端和所有客户端使用同一版本。更新前建议备份存档与配置。

## 1.2.4 — 2026-12-24

- 经典界面仍为默认，可切换现代界面与配色。重设计相机、图库与空间动态页面。
- 问问 AI 新增更新红点、本地更新助手和设置直达。普通本机设置可确认、取消或撤销本次修改。
- 群聊与互动支持自动额度。额度和付款需分别确认，活跃节奏不保证发言。
- 优化视频渲染与常加载性能。
- 修复女仆主动私聊、空间发帖、群聊自主发言和任务汇报偶尔使用英文的问题。未设置语言时跟随在线主人的游戏语言，保留已有语言设置。
- 问问 AI 的更新红点会从桌面延续到右上角菜单和「本次更新」入口，打开更新详情后才消失。
- 降低智能手机 Pro 的祭坛合成成本。现在需要电话手表、铜锭、红石粉、玻璃各 1 个和末影之眼 2 颗，消耗 1.5 P 点（原为 4.0 P 点）。电话手表配方不变。

- Classic UI remains the default, with an optional modern UI and color palettes. The camera, gallery, and Space feed pages have been redesigned.
- Ask AI adds an update indicator, a local update assistant, and direct links to settings. You can confirm, cancel, or undo an ordinary local settings change.
- Group chat and interactions support automatic quotas. Quotas and payments require separate confirmation, and an active pace does not guarantee a reply.
- Improved video rendering and performance for constantly loaded areas.
- Fixed maids occasionally using English in initiated private chats, Space posts, autonomous group chat messages, and task reports. When no language is set, the online owner's game language is used; existing language settings are preserved.
- The Ask AI update badge now stays visible on the home screen, the top-right menu and the update entry until you open the update details.
- The Smartphone Pro altar recipe now costs 1 phone watch, 1 copper ingot, 1 redstone dust, 1 glass block, 2 eyes of ender and 1.5 P points (down from 4.0). The phone watch recipe is unchanged.

## 1.2.3 — 2026-12-13

- [#2](https://github.com/LUOCHUNsemianimus/huhutalk/issues/2) 车万女仆仍为可选依赖。若已安装，客户端和服务端均要求 1.5.3 或更高的兼容版本。1.5.2 缺少聊天历史压缩接口，旧版组合可能在创建女仆实体时崩溃。玩家互聊无需安装车万女仆。
- Touhou Little Maid remains optional for player messaging. If installed, both clients and servers now require a compatible version starting at 1.5.3. Version 1.5.2 lacks the chat history compression hook, which could cause a crash when creating a maid entity with earlier HuhuTalk builds.
- 为聊天前的历史压缩增加兼容检查，移除四份 Mixin 配置中指向缺失 refmap 的声明。
- Added a guard for chat history compression and removed references to a missing refmap from four Mixin configurations.

## 1.2.2 — 2026-12-11

### English

- **Group chat** — Choose **Show maids** when sending a picture to use your configured vision model. The director and replying maids share one description per image. Items sent to selected maids are split among them and give the director one chance to respond.
- **Group calls** — Improved local microphone selection and transcript delivery. The call screen shows when a reply is being planned, generated, synthesized, or played. Finished calls leave a duration record in the group chat.
- **Chat polish** — Group message sounds follow the appearance of their bubbles, and the inbox uses custom group avatars. The whole private voice-message bubble is clickable for playback.
- **Ask AI** — Meet **Null** on the redesigned welcome screen. Group owners can type **帮我配置** to apply a quieter Smart Director preset and set up sponsorship using their existing DeepSeek credential, or get a link to configure it if missing.
- **Maid interaction** — Space interactions can inherit the configured model and credential. New worlds start with **50** shared autonomous group events per day. Existing saved limits remain in effect.
- **Handheld video** — Full-size built-in Wine Fox models and their color variants share the bent-arm and camera calibration. The two smaller Wine Fox models keep their extended-arm pose. Off-hand phone controls work at any look angle with normal camera sensitivity.

### 中文

- **群聊附件**：发图时可选「让女仆看图」，复用已配置的识图模型，每张图只识别一次，导演和参与回复的女仆共用描述。传物品给指定女仆时会分配给各位，并给导演一次调度机会。
- **群通话**：改进本地麦克风选择和转写投递。通话页会显示安排回复、思考、合成和播放状态。通话结束后在群聊保留时长记录。
- **聊天体验**：群消息提示音随气泡出现，消息列表显示自定义群头像。私聊语音的整个气泡均可点击播放。
- **问问 AI**：新首页由 **Null** 向玩家问好。群主可输入「帮我配置」，启用较低活跃度的智能导演并设置群赞助。已有可用的 DeepSeek Key 会沿用，缺少时提供配置入口。
- **女仆互动**：空间动态互动可以沿用已配置的模型和 Key。新世界的每日群自主事件额度默认改为 **50**，已有存档继续使用保存的额度。
- **手持视频**：常规体型酒狐及其内置换色款共用弯肘持机和镜头校准，小酒狐与小小酒狐继续伸臂。副手持机在任意视角均可操作，视角保持原有灵敏度。

**Minecraft 1.21.1 · NeoForge 21.1.243+ · Java 21.** Update both client and server for multiplayer.

**Minecraft 1.21.1 · NeoForge 21.1.243 或更高的 1.21.1 版本 · Java 21。** 多人服请同时更新客户端和服务端。

## 1.2.1 — 2026-12-11

- 智能群聊由导演安排多位女仆接话、等待与收尾。玩家插话优先；世界共用的自主聊天事件名额与实际模型用量分开。手动模式保留人数和回复上限。
  Smart group chat now uses a director for multi-maid replies, player interruptions, pauses, and endings. Worlds share an autonomous chat event quota separate from provider usage. Manual modes retain their reply limits.
- 群视频复用客户端语音识别配置，支持自动录音和按键说话。群聊女仆镜头可独立启用「最佳性能」。私聊视频通话中发送的私聊文字可进入当前通话，由女仆按顺序用语音回应。
  Group video uses the existing client speech recognition settings for automatic recording and push-to-talk. Group maid cameras have a separate Best Performance option. Private messages sent during a maid video call can be answered in order in the same call.
- 群聊和私聊支持模型主动划分消息气泡。修复私聊语音点击播放、收到消息提示音和群聊女仆打字动作。
  Group and private replies support model-defined message bubbles. Restored private voice message playback, message sounds, and maid typing animations in groups.
- 空间动态支持女仆之间按可见权限参与评论和回复。「问问 AI」可以查阅更多设置，按名称查询有权查看的群聊和女仆状态。
  Maids can comment on and reply to one another's visible posts. Ask AI covers more settings and can look up authorized groups and maids by name.
- 世界事件关心与群消息近身提醒共用间隔。群视频邀请只由一位女仆发问，语气标签仅用于合成。
  World-event check-ins and nearby group reminders now share a cooldown. One maid asks each group video invitation, and voice cues stay out of captions.

## 1.2.0 — 2026-12-06

### 手机社交与多人联机 / Phone and multiplayer

- 玩家和女仆共用手机联系人、私聊、群聊与通话界面。玩家可互发文字、语音、图片、表情和物品，也可进行语音或视频通话。
  Players and maids share the phone's contacts, chats, groups and call screens. Player-to-player conversations support text, voice messages, images, stickers, items, and voice and video calls.
- 群聊新增带头像的邀请名单和真实附件气泡。群通话可选择邀请对象，最小化后可恢复同一通话；改进全屏布局、远端画面稳定性、前后相机和手持手机显示。
  Group chats now have avatar-based invitations and native attachment bubbles. Group calls can be minimized and resumed, with improvements to fullscreen layout, remote video stability, cameras and handheld rendering.
- 群视频中的每路女仆画面现在独立使用通话帧率设置，包括 15、30、60 和不限速。四方实测时，两路女仆在 60 帧和不限速档均跟上了测试机当时的游戏帧率。
  Each maid camera in a group video call now follows the call frame-rate setting independently, including 15, 30, 60, and Unlimited. Both maid feeds kept up with the test client's render rate in the 60 FPS and Unlimited modes during a four-participant playtest.
- 新增自定义表情管理，移除无女仆资源时的旧占位图标。改进聊天历史、资料页、相册和手机内通知。
  Manage custom stickers, with a clearer empty state when maid assets are unavailable. Chat history, profile pages, albums and phone notifications have also been improved.
- 更新通话按钮、操作提示和桌面图标。修复鼠标侧键按住录音、个人资料 3D 模型缺少皮肤外层，以及女仆视频静默时的默认口型。
  Updated call controls, tooltips and app icons. Fixed hold-to-record with a mouse side button, missing outer skin layers in the profile preview, and the maid's idle mouth pose in video calls.
- 给自己的女仆发「给我打个视频电话」可请求视频来电。女仆视频的合成台词与存档文字保持一致，挂断后在发起方一侧显示通话时长。通话原文继续供归档和对话上下文使用。
  Ask your maid to “Please video call me” in private chat. Video speech uses the same wording as the transcript, and the duration appears on the caller's side after hangup. The transcript remains available to the archive and conversation context.

### 自主模型和动态 / Autonomous models and posts

- 新增统一的「自主模型调度」设置。可选模型和付费来源，设置调用额度或选择不限，并单独暂停。面板显示实际调用量和配置缺失原因。
  The new Autonomous Model Scheduling settings bring together model and payer selection, custom or unlimited call budgets, an independent pause control, and actual usage.
- 群聊支持设置参与人数和每位女仆的发言次数。女仆可根据可见群历史接话、等待玩家或主动开启话题。「我的预算充足」提供更自由的模型调度预设。
  Set group participation and per-maid reply limits. Maids can use visible conversation history to choose who speaks next, wait for players, or start a conversation. An ample-budget preset allows more flexible model-driven scheduling.
- 在权限和配置允许时，群聊可衔接私聊、动态、视频来电或受限外出。动态支持可点击的转发卡片、好友提醒，以及可配置的评论、回复和点赞范围与时机。
  Where enabled and authorized, group chat can lead to private messages, posts, incoming video calls or restricted outings. Posts support clickable shares, friend reminders, and configurable comment, reply and like behavior.
- 改进女仆任务的观察、进度、取消和状态恢复，以及部分采集、耕作、制作与交付流程。
  Improved maid task observation, progress, cancellation and recovery, along with selected gathering, farming, crafting and delivery flows.

### 安装与升级 / Installation and upgrade

- **Minecraft 1.21.1 · NeoForge 21.1.243 或更高的 1.21.1 版本 · Java 21。** 多人服请同步升级客户端与服务端，升级前备份世界与配置。
  **Minecraft 1.21.1 · NeoForge 21.1.243 or later for 1.21.1 · Java 21.** Update both client and server for multiplayer and back up worlds and configuration first.
- 车万女仆 1.5.0+ 是女仆相关功能的可选依赖。玩家联机通信可在未安装车万女仆时使用。模型功能需要配置可用的服务，实际费用由配置的服务提供方计收。
  Touhou Little Maid 1.5.0+ is optional and enables maid features. Player communication works without it. Model features require a configured provider, whose pricing applies to actual requests.
- 游戏内双语手册补齐了服务器安装、玩家社交、语音和视频、资料和动态、女仆群聊、预算及任务的用法。
  The bilingual in-game manual now covers server setup, player social features, calls, profiles and posts, maid participation in groups, budgets and tasks.

## 1.1.1 — 2026-10-29

本节汇总 1.1.0 之后的手机归档、历史检索与引用改动。
This section covers the phone archive, history retrieval and quoting work since 1.1.0.

### 新增与改进 / Added and improved

- 服务端手机归档长期保存当前主人与当前女仆的手机文字、图片及双向物品传输事件；图片按内容哈希存入世界目录，传输记录包含发送、领取与丢地结果。
  Server-side phone archive retaining text, images and two-way item-transfer events for the current owner and maid; images are content-addressed in the world folder, and transfer records include sent, claimed and dropped outcomes.
- 女仆资料页新增只读手机存储页，可分页浏览归档中的文字、图片和结构化传输事件，并按需查看归档图片；本页不合并本机聊天记录，也不提供删除归档或领取物品的按钮。
  A read-only phone storage page in the maid profile pages through archived text, images and structured transfer events, loading archived images on demand. It does not merge local chat history or offer archive deletion or item claiming.
- 手机聊天支持检索当前主人与当前女仆的归档历史，并把找到的原话、图片或真实物品事件引用到女仆回复；引用显示原作者、原消息预览与原发送时间，且只挂在本次回复断句后的第一条气泡上。检索依赖模型支持工具调用，并非每次对话都会自动使用。
  Phone chat can search archived history for the current owner and maid and quote a found message, image or real item event in a maid reply. A quote shows the original author, preview and send time and appears only on the first bubble of the segmented reply. Search depends on model tool-calling support and is not used automatically in every conversation.
- 玩家随文字同发的物品会绑定到同一轮对话上下文，归档不再把物品事件与对应消息拆散；女仆发件的待领取事件也随当前回合归档。
  Items sent together with a player's text are bound to the same conversation turn, so the archive no longer separates the item event from its message; queued maid-to-player transfers are archived in the current turn as well.
- 识图设置更新豆包预设为 Seed 2.1 Pro / Lite / Turbo 与 Seed 2.0 Mini，并更新平台图标与名称显示；自定义模型仍走原输入通路。
  Vision settings update the Doubao presets to Seed 2.1 Pro / Lite / Turbo and Seed 2.0 Mini, with refreshed platform icons and names; custom models still use the existing input path.

### 修复与调整 / Fixed and adjusted

- 修复救援叙述开关：开关状态现在会同步到服务端，关闭后只停止 AI 救援叙述，药水救援本身仍照常执行。
  Fixed the rescue narrative toggle: its state now syncs to the server, and disabling it stops only the AI rescue narration while potion rescue still runs normally.
- 提供归档导出/导入基础，兼容读取旧 schema1 记录与缺少引用字段的 schema2 记录；导入按 ID 幂等并保留冲突处理。
  Archive export/import groundwork, with compatible reading of legacy schema1 records and schema2 records missing quote fields; imports are idempotent by ID and retain conflict handling.

### 升级与兼容说明 / Upgrade and compatibility

- 本发布包仅适用于 **Minecraft 1.21.1 / NeoForge**；Forge 1.20.1 分支暂未同步本轮功能。需要 Java 21、NeoForge 21.1.243 或更高的 1.21.1 对应版本，以及车万女仆（元数据最低 1.5.0）。
  This release targets **Minecraft 1.21.1 / NeoForge only**; the Forge 1.20.1 branch has not received these features yet. It requires Java 21, NeoForge 21.1.243 or newer for 1.21.1, and Touhou Little Maid (metadata minimum 1.5.0).
- 网络协议已变化（`huhutalk-phone-quote-v1`），**多人服的客户端与服务端都必须升级到 1.1.1**，不能与旧版本混用。
  The network protocol changed (`huhutalk-phone-quote-v1`); **both client and server on a multiplayer server must upgrade to 1.1.1** and cannot be mixed with older versions.
- 服务端归档不等于车万女仆完整的 AI 工作上下文，本轮未实现完整 provider；不承诺重建旧版本从未归档的数据。本机聊天清理不等于删除服务端归档。升级前请备份存档与配置。
  The server archive is not Touhou Little Maid's complete AI working context, and this round does not implement a full provider. Data never archived by older versions cannot be reconstructed. Clearing local chat does not delete the server archive. Back up worlds and configuration before upgrading.
- 传输事件历史是只读审计，不会重发物品；归档导出/导入只是基础能力，未集成 Maid File Manager（MFM）的 `.maid` provider。
  Transfer history is a read-only audit and never re-sends items. Archive export/import is groundwork only; the Maid File Manager (MFM) `.maid` provider is not integrated.

### 验证边界 / Verification scope

本轮交付以 49 项 JUnit（构建不跳过）、94 项原生链路检查、456 个自有双语键和六张上游检查截图为依据，对应本次功能的源码状态。原生检查不发起真实付费 LLM/TTS 请求，也未进行 Forge 运行实测；发布版本重新构建与资源审计由上游核对。
This delivery is supported by 49 JUnit tests (not skipped in the build), 94 native-chain checks, 456 bilingual keys and six upstream-reviewed screenshots, corresponding to the feature source state. The native checks do not make paid LLM/TTS requests and no Forge runtime test was performed; the release build and resource audit are rechecked upstream.

## 1.1.0 — 2026-10-18

本节汇总从 `v1.0.0-beta` 之后的开发改动；不补造历史正式版本日期。
This section summarizes development since `v1.0.0-beta`; no historical release dates are inferred.

### 新增与改进 / Added and improved

- 实体手持手机体验，以及手机、电话手表和 Wi-Fi 方块的新模型。
  Handheld phone experience and refreshed phone, smartwatch and Wi-Fi block models.
- 自拍前摄与实时镜像预览；保存照片为正常方向。桌面相机直接保存，聊天相机保留确认与重拍。
  Selfie camera with mirrored live preview and normally oriented saved photos. Desktop capture saves immediately; chat capture retains confirmation and retake.
- 识图平台/模型选择，玩家与女仆外貌描述，为女仆理解照片中的人物提供上下文。
  Vision provider/model selection and player/maid appearance descriptions to help contextualize people in images.
- 桌面 App 图标更新、图标布局管理及联系人分组等界面改进。
  Refreshed desktop icons, icon layout management, contact grouping and UI refinements.
- 中英文界面、系统提示和手册支持；手册小标题独立成行，功能段落间留空行。
  Chinese/English interface, system messages and manual; separate manual subheadings and spaced feature blocks.
- 设置 App 新增「显示与渲染」，迁入比例、大小、字体倍率、亮度；图标风格留在 HuhuTalk 内部设置。
  New Display & Rendering page in the Settings app for aspect ratio, size, font scale and brightness; icon style remains in HuhuTalk's internal settings.
- 新增默认关闭的「墨水屏」开关，仅调整手持手机屏幕在光影处理前/后的绘制顺序。
  E-ink Screen toggle, off by default, controlling whether the held phone screen is drawn before or after shader processing.

### 修复与调整 / Fixed and adjusted

- 优化 Iris 光影下自拍渲染开销及兼容性；修复 BSL 下手机屏幕文字重影、泛光的默认绘制路径。
  Reduced selfie rendering overhead and improved Iris compatibility; corrected the default phone-screen path for BSL text ghosting and bloom.
- 调整特殊手持位置，保持模型与离屏界面对齐，改善生存 HUD 对屏幕内容的遮挡。
  Adjusted the special holding position while keeping model and offscreen UI aligned, reducing survival HUD overlap.
- O 键独立悬浮屏不再要求主手持有 Pro 手机；状态栏支持独立光标拖动，不改变手持手机屏幕的位置。
  O no longer requires a Pro phone in the main hand; the standalone screen can be dragged by its status bar without moving the held phone screen.
- 设置 App 图标允许移动但禁止删除；新手礼包改为 Pro 手机、电话手表、Wi-Fi 方块，并更新提示。
  The Settings icon can be moved but not deleted; the starter kit now contains a Pro phone, smartwatch and Wi-Fi block with an updated notification.
- 修正手册物品配图：电话手表、Wi-Fi 方块、Pro 手机分别对应正确图片。
  Corrected manual illustrations for the smartwatch, Wi-Fi block and Pro phone.
- 发布版本元数据统一到 1.1.0，主页链接修正；明确代码采用 Apache-2.0、罗春制作的自有美术采用 CC BY-NC-SA 4.0，第三方资源保留原许可（Pixabay 音效为例外）。新增资源署名/来源清单，并将授权声明随 JAR 分发。
  Unified release metadata at 1.1.0 and corrected the homepage link; clarified Apache-2.0 for code, CC BY-NC-SA 4.0 for original artwork by 罗春, and retained original terms for third-party assets (including the Pixabay audio exception). Added asset attribution/provenance listings and bundled the license notices with the JAR.

### 升级与兼容说明 / Upgrade and compatibility

Minecraft 1.21.1、Java 21、NeoForge 与车万女仆为必需组件。升级前备份存档和配置。墨水屏开启后可能重新出现所选光影包的泛光/重影；不同光影版本效果可能不同。界面语言切换不会强制改变 AI 回复语言。

Minecraft 1.21.1, Java 21, NeoForge and Touhou Little Maid are required. Back up worlds and configuration before upgrading. Enabling E-ink Screen can reintroduce a shader pack's bloom/ghosting; results vary by pack and version. Interface language changes do not force the AI response language.

## v1.0.0-beta

仓库已有历史标签；本次不追溯重写其发布说明。
Existing historical repository tag; its release notes are not reconstructed here.
