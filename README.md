# 狐狐 Talk 1.2.2 · NeoForge 1.21.1

[English](README.en.md) · [更新日志](CHANGELOG.md) · [全部发行版](https://github.com/LUOCHUNsemianimus/huhutalk/releases)

狐狐 Talk 支持玩家私聊、群聊、语音和视频通话，还可以用手机拍照。**玩家之间聊天和通话无需安装车万女仆。**

## 下载与安装

按 Minecraft 版本和加载器选择一个 JAR。本分支对应 **NeoForge 1.21.1**。

| Minecraft | 加载器 | Java | 直接下载 JAR | 详情 |
| --- | --- | --- | --- | --- |
| 1.21.1 | NeoForge 21.1.243+ (21.1.x) | 21 | [huhutalk-1.2.2.jar](https://github.com/LUOCHUNsemianimus/huhutalk/releases/download/v1.2.2/huhutalk-1.2.2.jar) | [发布说明](https://github.com/LUOCHUNsemianimus/huhutalk/releases/tag/v1.2.2) |
| 1.20.1 | Forge 47.4.16+ (47.x) | 17 | [huhutalk-1.2.2-forge1.20.1.jar](https://github.com/LUOCHUNsemianimus/huhutalk/releases/download/v1.2.2-forge1.20.1/huhutalk-1.2.2-forge1.20.1.jar) | [发布说明](https://github.com/LUOCHUNsemianimus/huhutalk/releases/tag/v1.2.2-forge1.20.1) |

1. 升级前请备份存档和配置。
2. 将对应的 HuhuTalk JAR 放入实例的 `mods` 文件夹，移除旧版 HuhuTalk。联机时，服务端和所有客户端请使用同一版本。
3. 在 **NeoForge 1.21.1** 上使用女仆联动时，请在客户端和服务端安装[车万女仆 1.5.3（NeoForge 1.21.1）](https://modrinth.com/mod/touhou-little-maid/version/tXG1TkGx)。与女仆聊天前，请先配置车万女仆的聊天模型。

**NeoForge 1.2.2 兼容提醒**（[#2](https://github.com/LUOCHUNsemianimus/huhutalk/issues/2#issuecomment-7655072185)）。发行包声明的车万女仆最低版本为 1.5.0，但搭配 1.5.2 时，浏览创造栏或放置女仆都可能因创建女仆实体而崩溃。使用女仆联动时，请将客户端和服务端的车万女仆升级到 [NeoForge 1.21.1 版 1.5.3](https://modrinth.com/mod/touhou-little-maid/version/tXG1TkGx)。HuhuTalk 1.2.2 尚未包含此兼容修复。

路径点功能可选装 JourneyMap。初始礼包包含 Pro 版手机、电话手表和 Wi-Fi 方块。识图可在手机「设置」中配置，平台密钥的配置权限沿用车万女仆的服务端规则。更多操作见手机「手册」。

## 功能

- 可手持的手机物品与专用手机界面，更新的手机、电话手表及 Wi-Fi 方块模型。
- 私密聊天、表情包、语音输入、图片消息、联系人管理与自然语言指令。
- 后摄与自拍：自拍实时预览左右镜像，保存照片恢复正常方向。桌面相机拍摄后直接保存，聊天内相机保留确认、发送与重拍流程。
- 可选择识图平台与模型，并填写玩家、女仆外貌描述，为图片理解提供身份线索；识别结果取决于模型能力与配置。
- 新桌面图标与布局管理；设置 App 图标可移动、不可删除。
- 按 O 唤出独立悬浮屏，无需持有手机；保留视角控制，以手机独立光标和绑定确认键拖动状态栏调整位置。
- 设置 App →「显示与渲染」集中管理屏幕比例、大小、字体倍率、亮度及「墨水屏」。HuhuTalk 内部设置保留图标风格等选项。
- 中文、英文界面与手册，随 Minecraft 语言切换；AI 回复语言由模型及对话配置决定。
- 女仆资料页可打开只读的聊天档案，按页浏览服务端长期保存的文字、图片与物品传输事件；旧消息离开当前对话上下文后仍可回看。详见[手机历史检索与引用](docs/phone-memory.md)。
- 在手机聊天中可让女仆检索当前主人与当前女仆的归档旧记录，并把找到的原话、图片或物品事件引用到回复中；检索依赖模型支持工具调用，并非每次对话都会自动使用。详见[手机历史检索与引用](docs/phone-memory.md)。

## 光影与墨水屏

「墨水屏」**默认关闭**：手持手机屏幕在光影后处理完成后绘制，保留界面原色与稳定亮度。开启后在光影处理前绘制，参与光影效果，可能出现光影包自身的泛光或重影。它只改变渲染顺序，不模拟黑白、低刷新或独立的环境亮度；独立悬浮屏不受此开关影响。

本阶段针对 Iris 1.8.14-beta.1、Complementary Reimagined r5.9.3 与 BSL 10.1.8 做过开发环境验证。其他加载器、光影版本和配置仍需实测；不保证所有组合兼容。详见[光影兼容说明](docs/phone-screen-shader-compat.md)。

## 模型服务与数据

女仆 AI 聊天、识图和语音合成等功能会使用配置的外部服务，可能产生费用。发送图片进行识图时，图片及相关提示会交给所选模型服务处理；请按自己的数据需求选择平台。手册和界面英文化不强制改变 AI 回复语言。

## 从源码构建

使用 Java 21，在仓库根目录运行：

```bat
gradlew.bat build
```

产物位于 `build/libs/`。依赖已缓存时可加 `--offline --console=plain`。仓库 `gradle.properties` 含开发者本地代理配置，请按自己的网络环境调整。光影开发依赖仅在显式 `-PshaderDev=true` 时启用，见[光影开发环境](docs/shader-dev.md)，不会打包进模组。

## 反馈与协议

请通过 [GitHub Issues](https://github.com/LUOCHUNsemianimus/huhutalk/issues) 提供问题表现、模组/加载器版本，以及相关光影名称和版本。提交日志前移除 API 密钥等私人信息。

代码采用 [Apache-2.0](LICENSES/Apache-2.0.txt)；罗春制作的自有美术采用 [CC BY-NC-SA 4.0](LICENSES/CC-BY-NC-SA-4.0.md)。第三方资源保留原许可，Pixabay 音效不改套上述协议；具体来源记录未找回。见[授权范围](LICENSING.md)、[第三方资源声明](THIRD_PARTY_NOTICES.md)。由罗春使用 AI 工作流协助开发；感谢车万女仆及相关项目、资源作者与测试玩家。
