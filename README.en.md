# HuhuTalk 1.2.4 · Forge 1.20.1

[简体中文](README.md) · [Changelog](CHANGELOG.md) · [All releases](https://github.com/LUOCHUNsemianimus/huhutalk/releases)

HuhuTalk adds private and group messaging, voice and video calls, and a phone camera to Minecraft. **Player chat and calls work without Touhou Little Maid.**

## Download and install

Choose one JAR for your Minecraft version and loader. This branch builds the **Forge 1.20.1** edition.

This port brings over the classic and modern UI options, camera, gallery and Space feed changes, the Ask AI update assistant, automatic quotas for group chat and interactions, and changes to video rendering and chunk loading from HuhuTalk 1.2.4. The group plan shows the target and effective proactive intervals in minutes. The delay after a player speaks is measured in seconds in advanced settings. Both timers run concurrently, and starting a topic still depends on eligibility and funding.

The table lists published downloads.

| Minecraft | Loader | Java | Download JAR | Details |
| --- | --- | --- | --- | --- |
| 1.20.1 | Forge 47.4.16+ (47.x) | 17 | [huhutalk-1.2.4-forge1.20.1.jar](https://github.com/LUOCHUNsemianimus/huhutalk/releases/download/v1.2.4-forge1.20.1/huhutalk-1.2.4-forge1.20.1.jar) | [Release notes](https://github.com/LUOCHUNsemianimus/huhutalk/releases/tag/v1.2.4-forge1.20.1) |
| 1.21.1 | NeoForge 21.1.243+ (21.1.x) | 21 | [huhutalk-1.2.4.1.jar](https://github.com/LUOCHUNsemianimus/huhutalk/releases/download/v1.2.4.1/huhutalk-1.2.4.1.jar) | [Release notes](https://github.com/LUOCHUNsemianimus/huhutalk/releases/tag/v1.2.4.1) |

1. Back up your world and configuration before upgrading.
2. Place the matching HuhuTalk JAR in the instance’s `mods` folder. Remove older copies of HuhuTalk. For multiplayer, use the same build on the server and all clients.
3. **Touhou Little Maid is optional.** For maid interactions, install [Touhou Little Maid](https://github.com/TartaricAcid/TouhouLittleMaid) **1.5.3 or a newer compatible Forge build** for Minecraft 1.20.1 on both the client and server. Configure its chat model for maid conversations.

If Touhou Little Maid 1.5.2 or earlier is installed, update it before starting Minecraft. Forge checks the installed version, and maid chat uses the history compression API from 1.5.3.

For details specific to this port, see the [Forge 1.2.2 notes](docs/releases/1.2.2-forge1.20.1.md).

Install JourneyMap if you want waypoint integration. Open the in-game Manual for controls and setup.

## Features

- Find player contacts, send photos and voice clips, search chat history and quote messages.
- Share pictures in groups, make calls and review call history.
- Take photos in portrait or landscape orientation and browse the social feed.
- With Touhou Little Maid installed, chat with maids, share items and review task reports.

## Model services and data

AI maid chat, image recognition and speech synthesis use configured external services and may incur charges. Sending an image for recognition sends that image and related prompts to the selected model service. Choose providers appropriate for your data requirements. English UI/manual support does not force English AI replies.

## Building

With Java 17, run `gradlew.bat build` from the repository root. The Forge JAR is written to `build/libs/`.

## Feedback and license

Report issues through [GitHub Issues](https://github.com/LUOCHUNsemianimus/huhutalk/issues), including mod/loader versions and shader pack details where relevant. Remove API keys and other private information before sharing logs.

Code is licensed under [Apache-2.0](LICENSES/Apache-2.0.txt); original artwork by 罗春 is licensed under [CC BY-NC-SA 4.0](LICENSES/CC-BY-NC-SA-4.0.md). Third-party assets retain their original licenses; Pixabay audio is not relicensed under these terms, and its provenance records remain unavailable. See [licensing scope](LICENSING.md) and [third-party notices](THIRD_PARTY_NOTICES.md). Developed by 罗春 with an AI-assisted workflow. Thanks to Touhou Little Maid, related projects and resource authors, and everyone who tested the mod.
