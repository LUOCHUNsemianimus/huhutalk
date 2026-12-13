# HuhuTalk 1.2.2 · NeoForge 1.21.1

[简体中文](README.md) · [Changelog](CHANGELOG.md) · [All releases](https://github.com/LUOCHUNsemianimus/huhutalk/releases)

HuhuTalk adds private and group messaging, voice and video calls, and a phone camera to Minecraft. **Player chat and calls work without Touhou Little Maid.**

## Download and install

Choose one JAR for your Minecraft version and loader. This branch builds the **NeoForge 1.21.1** edition.

| Minecraft | Loader | Java | Download JAR | Details |
| --- | --- | --- | --- | --- |
| 1.21.1 | NeoForge 21.1.243+ (21.1.x) | 21 | [huhutalk-1.2.2.jar](https://github.com/LUOCHUNsemianimus/huhutalk/releases/download/v1.2.2/huhutalk-1.2.2.jar) | [Release notes](https://github.com/LUOCHUNsemianimus/huhutalk/releases/tag/v1.2.2) |
| 1.20.1 | Forge 47.4.16+ (47.x) | 17 | [huhutalk-1.2.2-forge1.20.1.jar](https://github.com/LUOCHUNsemianimus/huhutalk/releases/download/v1.2.2-forge1.20.1/huhutalk-1.2.2-forge1.20.1.jar) | [Release notes](https://github.com/LUOCHUNsemianimus/huhutalk/releases/tag/v1.2.2-forge1.20.1) |

1. Back up your world and configuration before upgrading.
2. Place the matching HuhuTalk JAR in the instance’s `mods` folder. Remove older copies of HuhuTalk. For multiplayer, use the same build on the server and all clients.
3. For maid interactions on **NeoForge 1.21.1**, install [Touhou Little Maid 1.5.3 for NeoForge 1.21.1](https://modrinth.com/mod/touhou-little-maid/version/tXG1TkGx) on both sides. Configure its chat model for maid conversations.

**NeoForge 1.2.2 and Touhou Little Maid 1.5.2** ([#2](https://github.com/LUOCHUNsemianimus/huhutalk/issues/2#issuecomment-7655072185)) — The 1.2.2 JAR declares 1.5.0 as the minimum, but 1.5.2 can crash the game when a maid entity is created, even in the creative inventory. If you use maid features, upgrade Touhou Little Maid to [1.5.3 for NeoForge 1.21.1](https://modrinth.com/mod/touhou-little-maid/version/tXG1TkGx) on both client and server. HuhuTalk 1.2.2 does not include the compatibility fix.

Install JourneyMap if you want waypoint integration. Open the in-game Manual for controls and setup. The starter kit includes a Pro phone, a smartwatch and a Wi-Fi block. Configure vision in Settings. Provider keys follow Touhou Little Maid’s server permissions.

## Features

- A handheld phone item and dedicated interface, with refreshed phone, smartwatch and Wi-Fi block models.
- Private chat, stickers, voice input, image messages, contact management and natural-language commands.
- Rear camera and selfies: mirrored live selfie previews and normally oriented saved photos. The desktop camera saves immediately; the chat camera keeps its confirmation, send and retake flow.
- Selectable vision providers and models, with player and maid appearance descriptions to provide identity context. Recognition depends on the chosen model and configuration.
- Refreshed app icons and desktop layout management. The Settings app icon can be moved but cannot be deleted.
- Press O to open a standalone floating screen without holding a phone. Keep camera control and use the phone cursor plus the bound confirm key to drag its status bar.
- Settings app → Display & Rendering groups aspect ratio, phone size, font scale, brightness and E-ink Screen. Icon style and other app-specific options remain in HuhuTalk's internal settings.
- Chinese and English interface/manual selected by Minecraft language. AI response language still follows the model and conversation configuration.
- Open a read-only chat archive from the maid profile and page through text, images and item-transfer events stored on the server, including messages that have left the current conversation context. See [phone history search and quotes](docs/phone-memory.md).
- Ask the maid to search archived history for the current owner and maid and quote a found message, image or item event in her reply. Search depends on model tool-calling support and is not used automatically in every conversation. See [phone history search and quotes](docs/phone-memory.md).

## Shaders and E-ink Screen

E-ink Screen is **off by default**: the held phone's screen is drawn after shader postprocessing, preserving interface colors and stable brightness. When enabled, the screen is drawn before shader processing and participates in the pack's effects, which may include bloom or ghosting. This changes render order only; it does not simulate grayscale, a low refresh rate or separate environmental brightness. The standalone floating screen is unaffected.

Development checks covered Iris 1.8.14-beta.1, Complementary Reimagined r5.9.3 and BSL 10.1.8 during this development phase. Other loaders, versions and settings need their own testing; compatibility with every combination is not guaranteed. See [shader compatibility notes](docs/phone-screen-shader-compat.md).

## Model services and data

AI maid chat, image recognition and speech synthesis use configured external services and may incur charges. Sending an image for recognition sends that image and related prompts to the selected model service. Choose providers appropriate for your data requirements. English UI/manual support does not force English AI replies.

## Building

With Java 21, run from the repository root:

```bat
gradlew.bat build
```

The output is `build/libs/`. Add `--offline --console=plain` when dependencies are cached. The repository's `gradle.properties` contains local developer proxy settings; adjust them for your network. Shader development dependencies are opt-in with `-PshaderDev=true` and are not bundled in the mod. See [shader development](docs/shader-dev.md).

## Feedback and license

Report issues through [GitHub Issues](https://github.com/LUOCHUNsemianimus/huhutalk/issues), including mod/loader versions and shader pack details where relevant. Remove API keys and other private information before sharing logs.

Code is licensed under [Apache-2.0](LICENSES/Apache-2.0.txt); original artwork by 罗春 is licensed under [CC BY-NC-SA 4.0](LICENSES/CC-BY-NC-SA-4.0.md). Third-party assets retain their original licenses; Pixabay audio is not relicensed under these terms, and its provenance records remain unavailable. See [licensing scope](LICENSING.md) and [third-party notices](THIRD_PARTY_NOTICES.md). Developed by 罗春 with an AI-assisted workflow. Thanks to Touhou Little Maid, related projects and resource authors, and everyone who tested the mod.
