# 狐狐 Talk 1.2.4 · Forge 1.20.1

[English](README.en.md) · [更新日志](CHANGELOG.md) · [全部发行版](https://github.com/LUOCHUNsemianimus/huhutalk/releases)

狐狐 Talk 支持玩家私聊、群聊、语音和视频通话，还可以用手机拍照。**玩家之间聊天和通话无需安装车万女仆。**

## 下载与安装

按 Minecraft 版本和加载器选择一个 JAR。本分支对应 **Forge 1.20.1**。

本次移植涵盖主版 1.2.4 的经典与现代界面切换、相机与图库及空间动态页面调整、问问 AI 更新助手、群聊与互动自动额度，以及视频渲染和区块常加载调整。群聊计划以分钟显示主动互动的目标间隔和实际间隔，高级设置以秒显示玩家发言后的避让时间。两者同时计时，自动开聊仍受参与条件和付款设置限制。

下表保留已发布版本的下载链接。

| Minecraft | 加载器 | Java | 直接下载 JAR | 详情 |
| --- | --- | --- | --- | --- |
| 1.20.1 | Forge 47.4.16+ (47.x) | 17 | [huhutalk-1.2.4-forge1.20.1.jar](https://github.com/LUOCHUNsemianimus/huhutalk/releases/download/v1.2.4-forge1.20.1/huhutalk-1.2.4-forge1.20.1.jar) | [发布说明](https://github.com/LUOCHUNsemianimus/huhutalk/releases/tag/v1.2.4-forge1.20.1) |
| 1.21.1 | NeoForge 21.1.243+ (21.1.x) | 21 | [huhutalk-1.2.4.1.jar](https://github.com/LUOCHUNsemianimus/huhutalk/releases/download/v1.2.4.1/huhutalk-1.2.4.1.jar) | [发布说明](https://github.com/LUOCHUNsemianimus/huhutalk/releases/tag/v1.2.4.1) |

1. 升级前请备份存档和配置。
2. 将对应的 HuhuTalk JAR 放入实例的 `mods` 文件夹，移除旧版 HuhuTalk。联机时，服务端和所有客户端请使用同一版本。
3. **车万女仆为可选前置。** 使用女仆联动时，请在客户端和服务端安装适用于 Minecraft 1.20.1 的 [车万女仆](https://github.com/TartaricAcid/TouhouLittleMaid) Forge 版 **1.5.3 或更高的兼容版本**。与女仆聊天前，请先配置车万女仆的聊天模型。

如果实例已装车万女仆 1.5.2 或更早版本，请先升级再启动。Forge 会检查已安装版本，女仆聊天使用了 1.5.3 的聊天历史压缩接口。

移植版详情见 [Forge 1.2.2 发布说明](docs/releases/1.2.2-forge1.20.1.md)。

路径点功能可选装 JourneyMap。更多设置和操作方法见游戏内手机「手册」。

## 功能

- 查找玩家联系人，发送照片和语音，检索聊天记录并引用消息。
- 在群聊中分享图片、发起通话，也可以回看通话记录。
- 用手机横屏或竖屏拍照，浏览和分享动态。
- 安装车万女仆后，可以与女仆对话、分发物品并查看任务汇报。

## 模型服务与数据

女仆 AI 聊天、识图和语音合成等功能会使用配置的外部服务，可能产生费用。发送图片进行识图时，图片及相关提示会交给所选模型服务处理；请按自己的数据需求选择平台。手册和界面英文化不强制改变 AI 回复语言。

## 从源码构建

使用 Java 17，在仓库根目录运行 `gradlew.bat build`。Forge 版 JAR 位于 `build/libs/`。

## 反馈与协议

请通过 [GitHub Issues](https://github.com/LUOCHUNsemianimus/huhutalk/issues) 提供问题表现、模组/加载器版本，以及相关光影名称和版本。提交日志前移除 API 密钥等私人信息。

代码采用 [Apache-2.0](LICENSES/Apache-2.0.txt)；罗春制作的自有美术采用 [CC BY-NC-SA 4.0](LICENSES/CC-BY-NC-SA-4.0.md)。第三方资源保留原许可，Pixabay 音效不改套上述协议；具体来源记录未找回。见[授权范围](LICENSING.md)、[第三方资源声明](THIRD_PARTY_NOTICES.md)。由罗春使用 AI 工作流协助开发；感谢车万女仆及相关项目、资源作者与测试玩家。
