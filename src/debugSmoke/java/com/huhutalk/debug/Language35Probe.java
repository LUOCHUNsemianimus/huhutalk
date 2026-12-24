package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatSerializable;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.huhutalk.HuhuTalk;
import com.huhutalk.core.chat.MaidLanguage;
import com.huhutalk.core.social.MaidLifeDecision;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.core.space.SpaceDirector;
import com.huhutalk.integration.maid.MaidSocialModel;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class Language35Probe {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().serializeNulls().create();
    private static final String SETTING = "Winefox is a proud kung fu maid who enjoys tending the fields.";
    private static final String[] SCENES = {"space_zh", "private_zh", "group_zh", "task_zh", "space_en"};
    private static final long TIMEOUT = Duration.ofMinutes(7).toNanos();
    private static final List<Map<String, Object>> results = new ArrayList<>();
    private static final Map<String, Object> checks = new LinkedHashMap<>();
    private static Run run;
    private static volatile boolean stop;
    private static volatile boolean languageReady;
    private static volatile boolean languageFailed;
    private static boolean languageStarted;
    private static boolean finished;
    private static long started;

    private Language35Probe() {}

    private static boolean enabled() {
        return "1".equals(System.getenv("HUHUTALK_LANG35"))
                && "social-playtest".equals(System.getProperty("huhutalk.acceptanceProfile"))
                && !System.getProperty("huhutalk.acceptanceOutput", "").isBlank()
                && !System.getProperty("huhutalk.voiceBubbleSmokeWorld", "").isBlank();
    }

    private static boolean isolated(MinecraftServer server) {
        return !server.isDedicatedServer() && server.isSingleplayer() && !server.isPublished()
                && server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().equals(
                Path.of(System.getProperty("huhutalk.voiceBubbleSmokeWorld")).toAbsolutePath().normalize());
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onEntityJoin(EntityJoinLevelEvent event) {
        if (!enabled() || !(event.getLevel() instanceof ServerLevel level)
                || !(event.getEntity() instanceof EntityMaid maid)) return;
        if (isolated(level.getServer()) && (run == null || run.maid != maid)) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        if (!enabled()) return;
        var mc = Minecraft.getInstance();
        if (stop) { stop = false; mc.stop(); return; }
        if (!languageStarted) {
            languageStarted = true;
            var languages = mc.getLanguageManager();
            if ("zh_cn".equals(languages.getSelected())) languageReady = true;
            else {
                languages.setSelected("zh_cn");
                mc.reloadResourcePacks().whenComplete((unused, failure) -> {
                    languageReady = failure == null;
                    languageFailed = failure != null;
                });
            }
        }
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Pre event) {
        if (!enabled() || finished || !isolated(event.getServer())) return;
        var server = event.getServer();
        if (started == 0) started = System.nanoTime();
        try {
            require(System.nanoTime() - started < TIMEOUT, "timeout");
            require(!languageFailed, "client_language_reload_failed");
            var players = server.getPlayerList().getPlayers();
            if (!languageReady || players.size() != 1) return;
            var owner = players.getFirst();
            require(server.isSingleplayerOwner(owner.getGameProfile()), "owner_mismatch");
            if (!"zh_cn".equals(owner.clientInformation().language())) return;
            if (run == null) { run = new Run(server, owner); run.setup(); }
            run.tick();
        } catch (Exception failure) {
            finish(false, failure instanceof ProbeFailure ? failure.getMessage() : failure.getClass().getSimpleName());
        }
    }

    private static final class Run {
        final MinecraftServer server;
        final ServerPlayer owner;
        EntityMaid maid;
        int index;
        boolean pending;
        Run(MinecraftServer server, ServerPlayer owner) { this.server = server; this.owner = owner; }

        void setup() throws Exception {
            require(server.getWorldPath(LevelResource.ROOT).toRealPath().equals(
                    Path.of(System.getProperty("huhutalk.voiceBubbleSmokeWorld")).toRealPath()), "world_mismatch");
            require(owner.serverLevel() == server.overworld(), "owner_not_overworld");
            for (var level : server.getAllLevels()) for (var entity : level.getAllEntities())
                require(!(entity instanceof EntityMaid), "template_maid_loaded");
            maid = new EntityMaid(owner.serverLevel());
            maid.setPos(owner.getX() + 2, owner.getY(), owner.getZ());
            maid.setTame(true, true);
            maid.setOwnerUUID(owner.getUUID());
            maid.setPersistenceRequired();
            maid.setCustomName(Component.literal("Winefox"));
            maid.setModelId("geckolib:winefox");
            maid.setHomeModeEnable(false);
            var manager = maid.getAiChatManager();
            manager.customSetting = SETTING;
            manager.llmSite = "deepseek";
            manager.llmModel = "deepseek-v4-flash";
            manager.ttsSite = MaidAIChatSerializable.NO_TTS_SITE;
            manager.chatLanguage = "";
            manager.addUserHistory("今天的麦田真好看。");
            manager.addAssistantHistory("是呀，麦穗长得很好。");
            require(owner.serverLevel().addFreshEntity(maid), "spawn_failed");
            require(manager.getLLMSite() instanceof LLMOpenAISite site && SocialLifeFactsAcceptanceDriver.official(site)
                    && "deepseek-v4-flash".equals(manager.getLLMModel()), "official_flash_unavailable");
            require("en_us".equals(manager.getChatLanguage()), "manager_default");
            require("zh_cn".equals(MaidSocialModel.chatLanguage(maid)), "owner_language");
            require(manager.chatLanguage.isEmpty(), "empty_field_changed");
            maid.setOwnerUUID(UUID.randomUUID());
            require("en_us".equals(MaidSocialModel.chatLanguage(maid)), "offline_fallback");
            maid.setOwnerUUID(owner.getUUID());
            require("zh_cn".equals(MaidSocialModel.chatLanguage(maid)), "owner_restore");
            manager.chatLanguage = "en_us";
            require("en_us".equals(MaidSocialModel.chatLanguage(maid)), "explicit_en");
            manager.chatLanguage = "ja_jp";
            require("ja_jp".equals(MaidSocialModel.chatLanguage(maid)), "explicit_ja");
            manager.chatLanguage = "";
            checks.put("manager_default", "en_us"); checks.put("owner_client_language", owner.clientInformation().language());
            checks.put("resolved_empty", "zh_cn"); checks.put("offline_fallback", "en_us");
            checks.put("restored_owner", "zh_cn"); checks.put("explicit_en", "en_us"); checks.put("explicit_ja", "ja_jp");
            checks.put("raw_empty_preserved", manager.chatLanguage.isEmpty());
        }

        void tick() throws Exception {
            require(server.getPlayerList().getPlayers().size() == 1 && server.getPlayerList().getPlayer(owner.getUUID()) == owner
                    && "zh_cn".equals(owner.clientInformation().language()), "owner_changed");
            if (pending) return;
            if (index == SCENES.length) { finish(true, null); return; }
            var manager = maid.getAiChatManager();
            manager.chatLanguage = index == 4 ? "en_us" : "";
            String language = MaidSocialModel.chatLanguage(maid);
            String instruction;
            String input;
            if (index == 0 || index == 4) {
                instruction = SpaceDirector.CREATION_PROMPT;
                input = SpaceDirector.creationInput(SETTING, language, List.of(), List.of(), false, false, null);
            } else if (index == 1) {
                instruction = field(MaidLifeDecision.class, "INSTRUCTION") + field(MaidLifeDecision.class, "PRIVATE_INSTRUCTION");
                input = JSON.toJson(Map.of("character_setting", SETTING, "language", language,
                        "available_outlets", List.of("silent", "private"), "optional_photos", Map.of(),
                        "observations", Map.of("fresh_output", "wheat"), "sharing_preference", "personality", "outlet_preference", "private"));
            } else if (index == 2) {
                instruction = field(Class.forName("com.huhutalk.core.social.GroupChatDirector"), "OPENING")
                        + "\n" + MaidLanguage.autonomousInstruction(language);
                input = JSON.toJson(Map.of("character_setting", SETTING, "directorAction", "open a casual conversation",
                        "public_context", "The wheat is growing."));
            } else {
                instruction = field(Class.forName("com.huhutalk.core.social.AgentTaskReports"), "INSTRUCTION");
                input = JSON.toJson(Map.of("character_setting", SETTING, "language", language,
                        "event", "DELIVERED", "order", "collect wheat", "fact", "wheat collected"));
            }
            var selected = MaidSocialModel.directDecision(maid).orElseThrow(() -> new ProbeFailure("transport_unavailable"));
            require("deepseek".equals(selected.provider()) && "deepseek-v4-flash".equals(selected.modelName()), "transport_mismatch");
            int scene = index++;
            pending = true;
            selected.model().request(instruction, input).whenCompleteAsync((reply, failure) -> {
                if (finished) return;
                if (failure != null || reply == null || reply.status() != Status.SUCCEEDED || reply.text() == null) {
                    finish(false, "request_failed_" + SCENES[scene]); return;
                }
                var result = new LinkedHashMap<String, Object>();
                result.put("scene", SCENES[scene]); result.put("language", language);
                result.put("output", reply.text()); result.put("usage", reply.usage());
                results.add(result);
                pending = false;
            }, server);
        }
    }

    private static String field(Class<?> type, String name) throws ReflectiveOperationException {
        var field = type.getDeclaredField(name);
        field.setAccessible(true);
        return (String) field.get(null);
    }

    private static void require(boolean condition, String code) {
        if (!condition) throw new ProbeFailure(code);
    }
    private static final class ProbeFailure extends RuntimeException {
        ProbeFailure(String code) { super(code); }
    }

    private static void finish(boolean success, String failure) {
        if (finished) return;
        finished = true;
        try {
            var root = Path.of(System.getProperty("huhutalk.acceptanceOutput"));
            Files.createDirectories(root);
            var data = new LinkedHashMap<String, Object>();
            data.put("completed", success); data.put("failure", failure); data.put("checks", checks);
            data.put("scenes", results); data.put("requests", run == null ? 0 : run.index);
            Files.writeString(root.resolve("lang35.json"), JSON.toJson(data));
        } catch (Exception error) {
            HuhuTalk.LOGGER.error("Language probe evidence write failed ({})", error.getClass().getSimpleName());
        } finally { stop = true; }
    }
}
