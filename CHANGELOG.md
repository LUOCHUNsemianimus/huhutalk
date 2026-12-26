# 更新日志 / Changelog

## 1.2.4-forge1.20.1

### English

**Minecraft 1.20.1 · Forge 47.4.16+ (47.x) · Java 17**

- Choose between the default classic pixel UI and the modern UI with customizable colors. Explore redesigned chat, settings, camera, gallery and Space pages.
- Ask AI now highlights What's New and links directly to settings. You can approve, cancel or undo supported local changes in chat.
- Group activity presets coordinate proactive conversations. The group plan shows both target and effective intervals in minutes. The wait after a player speaks is shown separately in seconds.
- Fixed malformed maid replies in private chat, inconsistent contact fonts and navigation, and occasional language mismatches in proactive messages and reports. Explicit language preferences take priority.
- Improved rounded UI rendering, video rendering and persistent loading. Reduced repetitive logging.
- The Smartphone Pro altar recipe now costs 1.5 P and uses one Phone Watch, one copper ingot, one redstone dust, one glass block and two eyes of ender. The watch recipe is unchanged.
- Ask AI understands more everyday descriptions and follow-up questions. It can explain prerequisites, check supported local settings again after a change and keep related switches separate when you ask to adjust just one.
- Optional Deep Lookup is off by default. Open Ask AI → Chat & memory → Enable lookup for this session. It can share relevant local setting values with the model. Clear questions can be answered in one request. A tool lookup can add one paid request per question. Changes still require your approval.
- Fixed the UI style shortcut in Ask AI. It now opens the appearance options inside HuhuTalk.
- Eligible group owners can confirm a higher world interaction frequency and higher daily limits together when raising a group preset. Custom world quotas and personal sponsorship caps are preserved.
- Resetting the daily world allowance restores both group events and automatic requests. It does not refund previous charges or change personal sponsorship limits.
- Fixed the landscape transition and handset alignment when opening the camera from chat.

The Forge port does not include the full experimental Agent feature set.

For multiplayer, install the same build on the server and all clients. Back up your world and configuration before updating.

### 中文

**Minecraft 1.20.1 · Forge 47.4.16+ (47.x) · Java 17**

- 保留经典像素风作为默认界面，新增可自定义配色的现代风格，更新聊天、设置、相机、图库和空间动态页面。
- 问问 AI 新增版本更新红点和设置直达入口。支持在对话内授权、取消或撤销部分本机设置修改。
- 群聊活跃档位联动主动互动节奏，页面以分钟显示目标间隔和实际间隔，玩家发言后的避让时间单独以秒显示。
- 修复女仆私聊回复格式紊乱、联系人字体和页面跳转不一致，以及主动消息和任务汇报偶尔语言不符的问题。玩家明确设置的语言优先。
- 优化圆角绘制、视频渲染和常加载，减少重复日志。
- 智能手机 Pro 祭坛配方降低至 1.5 P 点，需要电话手表、铜锭、红石粉、玻璃各 1 个和末影之眼 2 颗。电话手表配方不变。
- 问问 AI 改进了口语提问和连续追问，能解释功能前置条件，调整设置后可重新读取支持的本机值。只想改一个开关时，会区分需要保留的关联设置。
- 深度查询默认关闭，可在「问问 AI → 对话与记忆」中为本次会话开启。开启后，相关本机设置值可能发送给模型。明确的问题可一次回答，需要调用工具时每题最多增加一次付费请求。修改设置仍需玩家授权。
- 修复问问 AI 的界面风格跳转，现在会直达 HuhuTalk 内的外观设置。
- 群聊升档时，符合权限要求的群主可一次确认同步提高全服互动频率和每日额度。保留自定义全服额度及个人赞助上限。
- 重置今日全服额度会同时恢复群事件和自动请求次数，个人赞助额度不变，已产生的费用不退。
- 修复从聊天内打开相机后切换横屏时缺少握持过渡动画和手机错位的问题。

Forge 版暂未完整移植实验性 Agent 功能。

联机请在服务端和所有客户端使用同一版本。更新前建议备份存档与配置。

## 1.2.2-forge1.20.1

### English

This release brings the HuhuTalk 1.2.2 feature set to Minecraft 1.20.1 with Forge 47.4.16 and Java 17. Use the same HuhuTalk version on the client and server. [Touhou Little Maid](https://github.com/TartaricAcid/TouhouLittleMaid) is optional for player social features. If installed, use version 1.5.3 or a newer compatible build of Touhou Little Maid for Forge 1.20.1 on both the client and server.

- **Chat and calls.** Find players, send private or group messages, share photos and voice clips, and make voice or video calls. Call history shows a single duration bubble on the caller’s side. Search chat history, jump back to an original message, or quote it in the conversation.
- **Groups and activities.** Share pictures or split item deliveries between maids. Group controls cover speaking order, idle participation and automatic replies. Groups can use approved sources and sponsorship settings when arranging replies or activities.
- **Maid conversations.** With Touhou Little Maid installed, talk with your maids, share photos and use conversation-driven activities and task reports. Model requests follow your configured permissions and budgets.
- **Maid albums.** Ask your maid in private chat to save a photo to her album. The owner must enable album publishing. Private chat photos stay visible only to the owner, and photos filed from the feed retain their original visibility.
- **Iron’s Arms ’n Artifice compatibility.** Fixed a mouse input conflict so scoped sensitivity and the phone cursor can work together.
- **Phone and social feed.** Read and share feed posts, open the in-game manual, and use Ask AI to find help from the bundled guide. The handheld camera supports portrait and landscape framing.

### 简体中文

HuhuTalk 1.2.2 现已移植到 Minecraft 1.20.1，使用 Forge 47.4.16 与 Java 17。请在客户端和服务端安装相同版本的 HuhuTalk。玩家联机社交功能可独立使用。若安装[车万女仆](https://github.com/TartaricAcid/TouhouLittleMaid)，客户端和服务端均需使用适用于 Minecraft 1.20.1 的 Forge 版 1.5.3 或更高的兼容版本。

- **聊天与通话。** 搜索玩家联系人、私聊或群聊，发送图片和语音，发起语音与视频通话。通话结束后，发起方一侧只显示一条通话时长气泡。可以搜索聊天记录、跳回原消息或直接引用。
- **群聊与活动。** 在群里分享图片或把物品分给多位女仆。群设置可调整发言顺序、闲置参与和自动回复，群互动按授权来源和赞助配置运行。
- **女仆互动。** 安装车万女仆后，可以和女仆聊天、分享照片、安排支持的活动，并在私聊中查看任务汇报。模型请求沿用已配置的权限和额度。
- **女仆相册。** 主人开启相册收录后，可以在私聊中请女仆将照片收进相册。私聊照片仅主人可见，从动态收录的照片沿用原来的可见权限。
- **Iron’s Arms ’n Artifice 兼容。** 修复鼠标输入冲突，开镜时可以同时使用副手手机光标。
- **手机与动态。** 浏览和转发动态，通过游戏内手册或「问问 AI」查找随包说明。手持相机支持横屏和竖屏构图。

## 1.1.1-forge1.20.1 — 待人工验收
本版为 NeoForge 1.1.1（`896a4f0`）向 Forge 1.20.1 的移植增量，基于 Forge 基线 `2a4a039`，尚未提交/推送发布，也尚无新 GitHub Release。
This is the Forge 1.20.1 backport delta from NeoForge 1.1.1 (`896a4f0`) on Forge baseline `2a4a039`; it is not committed, pushed or released yet.

### 新增与改进 / Added and improved

- 手机历史检索与读取工具，以及可选 `quotedMessageId` 引用气泡；服务端归档、图片与传输存储页在 1.1.0 Forge 中已存在，不属于本版首创。
  Phone-history search/read tools and optional `quotedMessageId` quote bubbles; server archive, image and transfer storage pages already existed in 1.1.0 for Forge and are not new here.
- 救援叙事开关：关闭 LLM 播报不停止实际补给、药水复活或死亡点重生；保留既有复活/任务/手机前提。
  Rescue-narration toggle: disabling LLM narration does not stop actual supply, potion rescue or death-point revival; existing rescue/task/phone prerequisites remain.
- 文本物品事件的并发/上下文处理，豆包（Doubao）预设与平台图标等 Neo 1.1.1 增量同步。
  Text item-event concurrency/context handling, Doubao presets and platform icons carried over from Neo 1.1.1.

### 升级与兼容说明 / Upgrade and compatibility

Minecraft 1.20.1、Forge 47.4.16、Java 17、车万女仆 1.5.3 Forge 为必需组件。客户端与服务端必须同更；协议为 `forge1201-phone-quote-v2`，与旧 1.1.0 Forge 不兼容。升级前备份存档与配置。
Minecraft 1.20.1, Forge 47.4.16, Java 17 and Touhou Little Maid 1.5.3 for Forge are required. Client and server must update together; the protocol is `forge1201-phone-quote-v2` and is incompatible with 1.1.0 for Forge. Back up worlds and configuration before upgrading.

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
