package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMSite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.config.subconfig.AIConfig;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.common.voice.VoiceMessage;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.voice.VoiceAssetStore;
import com.huhutalk.core.voice.VoiceMp3Info;
import com.huhutalk.init.HuhuTalkItems;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 原生语音气泡验收的服务端部分：隔离世界、真实女仆、真实语音 store 的第二条探针 fixture、
 * pass2 的 hash/归属复核，以及 debug 驱动协调的凭据临时注入与 owner 负例。
 *
 * <p>只在 {@code -PvoiceBubbleSmoke} 的 debugSmoke 源集编译；不进入正式 jar。</p>
 */
public final class VoiceBubbleSmokeBackend {
    public static final String MAID_NAME = "SmokeMaid";
    public static final String PROP_ENABLED = "huhutalk.voiceBubbleSmoke";
    public static final String PROP_WORLD = "huhutalk.voiceBubbleSmokeWorld";
    public static final String PROP_OUTPUT = "huhutalk.voiceBubbleSmokeOutput";
    public static final String PROP_PASS = "huhutalk.voiceBubbleSmokePass";
    public static final String PROP_CREDENTIAL_SOURCE =
            "huhutalk.voiceBubbleSmokeCredentialSource";
    public static final String PROBE_TEXT = "第二条语音条（既有探针音频，非新云生成）";
    private static final String SITE_ID = "aliyun";

    static final Map<String, Object> CHECKS = new ConcurrentHashMap<>();
    static final List<Map<String, Object>> ERRORS = new CopyOnWriteArrayList<>();

    public static volatile boolean ready = false;
    public static volatile boolean fatal = false;
    public static volatile String fatalDetail = "";

    private static final int ACTION_NONE = 0;
    private static final int ACTION_INJECT = 1;
    private static final int ACTION_RESTORE = 2;
    private static final int ACTION_OWNER_MISMATCH = 3;
    private static final int ACTION_OWNER_RESTORE = 4;
    private static volatile int action = ACTION_NONE;

    private static int pass = 1;
    private static EntityMaid maid;
    private static ServerPlayer owner;
    private static String stableId;
    private static UUID ownerId;
    private static String worldId;
    private static VoiceMessageRef probeRef;
    private static JsonObject fixture;
    private static boolean worldChecked;
    private static int prepareTicks;
    private static boolean ownerMismatch;
    private static boolean credentialsInjected;
    private static String oldSecretKey;
    private static volatile String credentialDetail = "not_requested";
    private static volatile boolean credentialInjectionFailed;
    private static volatile boolean credentialEverInjected;
    private static volatile boolean pass2NoKeyConfirmed;

    private VoiceBubbleSmokeBackend() {
    }

    public static int getPass() { return pass; }
    public static boolean isReady() { return ready; }
    public static boolean isFatal() { return fatal; }
    public static String getFatalDetail() { return fatalDetail; }
    public static String getStableId() { return stableId; }
    public static UUID getOwnerId() { return ownerId; }
    public static String getWorldId() { return worldId; }
    public static int getMaidEntityId() { return maid == null ? -1 : maid.getId(); }
    public static boolean isOwnerMismatchActive() { return ownerMismatch; }
    public static boolean credentialsInjected() { return credentialsInjected; }
    public static String credentialDetail() { return credentialDetail; }
    public static boolean credentialInjectionFailed() { return credentialInjectionFailed; }
    public static boolean credentialEverInjected() { return credentialEverInjected; }
    public static boolean pass2NoKeyConfirmed() { return pass2NoKeyConfirmed; }
    public static JsonObject getFixture() { return fixture; }

    public static JsonObject probeRefJson() {
        return probeRef == null ? null : refToJson(probeRef);
    }

    public static void requestCredentialInjection() { action = ACTION_INJECT; }
    public static void requestCredentialRestore() { action = ACTION_RESTORE; }
    public static void requestOwnerMismatch() { action = ACTION_OWNER_MISMATCH; }
    public static void requestOwnerRestore() { action = ACTION_OWNER_RESTORE; }

    public static void check(String name, boolean ok, String detail) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("ok", ok);
        entry.put("detail", detail);
        CHECKS.put(name, entry);
    }

    public static void error(String where, Throwable throwable) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("where", where);
        entry.put("error", throwable.getClass().getName());
        StringBuilder stack = new StringBuilder();
        for (StackTraceElement element : throwable.getStackTrace()) {
            stack.append(element).append('\n');
        }
        entry.put("stacktrace", stack.toString());
        ERRORS.add(entry);
    }

    public static boolean allChecksOk() {
        for (Object value : CHECKS.values()) {
            if (value instanceof Map<?, ?> map && Boolean.FALSE.equals(map.get("ok"))) {
                return false;
            }
        }
        return true;
    }

    private static void fail(String detail) {
        fatalDetail = detail;
        fatal = true;
        error("fatal", new IllegalStateException(detail));
    }

    public static void onServerTick(MinecraftServer server) {
        if (server == null || fatal) {
            return;
        }
        try {
            if (action != ACTION_NONE) {
                runAction(server);
            }
            if (!ready) {
                prepare(server);
            }
        } catch (Throwable throwable) {
            error("serverTick", throwable);
            fail("server tick failed: " + throwable);
        }
    }

    private static void prepare(MinecraftServer server) {
        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        if (players.isEmpty()) {
            return;
        }
        ServerPlayer player = players.getFirst();
        if (!worldChecked) {
            worldChecked = true;
            pass = Integer.parseInt(System.getProperty(PROP_PASS, "1").trim());
            try {
                Path expectedPath = Path.of(System.getProperty(PROP_WORLD, "")).toRealPath();
                Path actualPath = server.getWorldPath(LevelResource.ROOT).toRealPath();
                boolean ok = expectedPath.equals(actualPath);
                check("isolatedWorldPath", ok, "actual=" + actualPath);
                if (!ok) {
                    fail("world path mismatch: expected=" + expectedPath + " actual=" + actualPath);
                    return;
                }
                if (pass == 2) {
                    loadFixture();
                }
            } catch (Throwable throwable) {
                check("isolatedWorldPath", false, String.valueOf(throwable));
                fail("cannot resolve isolated world/fixture: " + throwable);
                return;
            }
        }
        if (player.isDeadOrDying() || !player.isAlive()) {
            check("playerAliveAtStart", false, "player is dead; upstream seed must be alive");
            fail("player not alive at start");
            return;
        }
        check("playerAliveAtStart", true, "connected player alive before test");
        if (++prepareTicks < 80) {
            return;
        }
        check("spawnWait80", true, "waited " + prepareTicks + " natural server ticks");
        try {
            setupWorld(server, player);
            prepareFixtures(server);
            ready = true;
        } catch (Throwable throwable) {
            error("prepare", throwable);
            fail("server preparation failed: " + throwable);
        }
    }

    private static void setupWorld(MinecraftServer server, ServerPlayer player) {
        ServerLevel level = player.serverLevel();
        player.setGameMode(GameType.SURVIVAL);
        server.setDifficulty(Difficulty.PEACEFUL, true);
        server.getGameRules().getRule(GameRules.RULE_KEEPINVENTORY).set(false, server);
        server.getGameRules().getRule(GameRules.RULE_NATURAL_REGENERATION).set(false, server);
        BlockPos base = new BlockPos(0, 99, 0);
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                level.setBlockAndUpdate(base.offset(dx, 0, dz), Blocks.STONE.defaultBlockState());
            }
        }
        player.teleportTo(0.5D, 100.0D, 0.5D);
        player.setHealth(player.getMaxHealth());
        player.getFoodData().setFoodLevel(20);
        player.clearFire();
        AIConfig.TTS_ENABLED.set(false);

        if (pass == 2) {
            String expectedStable = requireString(fixture, "stableId");
            maid = MaidStableIdHelper.findMaid(server, expectedStable);
            if (maid == null || !maid.isAlive()
                    || !player.getUUID().equals(maid.getOwnerUUID())) {
                throw new IllegalStateException("persisted owned maid is missing");
            }
        } else {
            maid = new EntityMaid(level);
            maid.setPos(2.5D, 100.0D, 0.5D);
            maid.setTame(true, true);
            maid.setOwnerUUID(player.getUUID());
            maid.setPersistenceRequired();
            maid.setInSittingPose(true);
            level.addFreshEntity(maid);
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
        }
        stableId = MaidStableIdHelper.getOrCreateStableId(maid);
        owner = player;
        ownerId = player.getUUID();
        worldId = ArchiveService.originWorldId(server);

        check("maidPhoneEquipped", PhoneHelper.hasPhone(maid), "bauble slot 0");
        check("peacefulDifficulty",
                server.getWorldData().getDifficulty() == Difficulty.PEACEFUL,
                "difficulty=" + server.getWorldData().getDifficulty());
        if (pass == 2) {
            check("pass2FixtureLoaded", true, "fixture.json");
            check("pass2StableReused", requireString(fixture, "stableId").equals(stableId),
                    "stable=" + stableId);
            check("pass2OwnerReused", requireString(fixture, "ownerUuid")
                            .equals(ownerId.toString()), "owner=" + ownerId);
            check("pass2WorldReused", requireString(fixture, "worldId").equals(worldId),
                    "worldId=" + worldId);
            LLMSite site = AvailableSites.LLM_SITES.get(SITE_ID);
            boolean hasKey = site instanceof LLMOpenAISite configured
                    && configured.secretKey() != null && !configured.secretKey().isBlank();
            pass2NoKeyConfirmed = !hasKey && !credentialEverInjected
                    && System.getProperty(PROP_CREDENTIAL_SOURCE, "").isBlank();
            check("pass2NoKeyLoaded", pass2NoKeyConfirmed, "no configured key or credential source");
        }
    }

    private static void prepareFixtures(MinecraftServer server) {
        VoiceAssetStore store = new VoiceAssetStore(
                server.getWorldPath(LevelResource.ROOT).resolve("data").resolve("huhutalk_voice"));
        if (pass == 2) {
            VoiceMessageRef generated = refFromJson(fixture.getAsJsonObject("generated"));
            verifyServerAsset(store, generated, "pass2GeneratedServerHash");
            probeRef = refFromJson(fixture.getAsJsonObject("probe"));
            verifyServerAsset(store, probeRef, "pass2ProbeServerHash");
            check("pass2ProbeFixture", probeRef != null, "probe ref from fixture");
            return;
        }

        Path probePath = Path.of(System.getProperty(PROP_OUTPUT, "voice-bubble-results"))
                .toAbsolutePath().getParent().resolve("voice-v1-cloud-probe").resolve("probe.mp3");
        try {
            byte[] bytes = Files.readAllBytes(probePath);
            VoiceMp3Info info = VoiceMp3Info.parse(bytes);
            String messageId = "voice-smoke-probe-" + UUID.randomUUID();
            VoiceMessage message = store.save(messageId, ownerId, stableId, PROBE_TEXT,
                    System.currentTimeMillis(), bytes);
            probeRef = new VoiceMessageRef(message.messageId(), message.contentHash(),
                    message.byteSize(), info.durationMillis(), worldId);
            check("probeFixtureSaved", true, "probe.mp3 saved under same owner/maid, bytes="
                    + message.byteSize());
        } catch (Throwable throwable) {
            error("probeFixture", throwable);
            check("probeFixtureSaved", false, String.valueOf(throwable));
            throw new IllegalStateException("probe fixture unavailable: " + throwable);
        }
    }

    private static void verifyServerAsset(VoiceAssetStore store, VoiceMessageRef ref, String checkName) {
        try {
            VoiceAssetStore.VoiceAsset asset = store.read(ownerId, stableId, ref.messageId());
            VoiceMessage message = asset.message();
            boolean ok = message.contentHash().equals(ref.contentHash())
                    && message.byteSize() == ref.byteSize()
                    && message.maidStableId().equals(stableId)
                    && message.ownerUuid().equals(ownerId);
            check(checkName, ok, "messageId=" + ref.messageId() + " hash=" + ref.contentHash());
        } catch (Throwable throwable) {
            error(checkName, throwable);
            check(checkName, false, String.valueOf(throwable));
            throw new IllegalStateException(checkName + " failed", throwable);
        }
    }

    private static void runAction(MinecraftServer server) {
        int current = action;
        action = ACTION_NONE;
        try {
            switch (current) {
                case ACTION_INJECT -> injectCredentials();
                case ACTION_RESTORE -> restoreCredentialsNow();
                case ACTION_OWNER_MISMATCH -> {
                    maid.setOwnerUUID(UUID.randomUUID());
                    ownerMismatch = true;
                    check("ownerMismatchApplied", true, "maid temporarily owned by another UUID");
                }
                case ACTION_OWNER_RESTORE -> {
                    maid.setOwnerUUID(ownerId);
                    ownerMismatch = false;
                    check("ownerRestoredBackend", ownerId.equals(maid.getOwnerUUID()),
                            "maid owner restored");
                }
                default -> {
                }
            }
        } catch (Throwable throwable) {
            error("serverAction" + current, throwable);
            if (current == ACTION_INJECT) {
                credentialInjectionFailed = true;
                credentialDetail = "inject_failed:" + throwable.getClass().getSimpleName();
            }
        }
    }

    /** 只在 pass1 显式请求时读取上游传入的真实 key 文件；pass2 不触碰该路径。 */
    private static void injectCredentials() {
        if (pass == 2) {
            credentialInjectionFailed = true;
            credentialDetail = "pass2_must_not_load_key";
            return;
        }
        String source = System.getProperty(PROP_CREDENTIAL_SOURCE, "");
        if (source.isBlank()) {
            credentialInjectionFailed = true;
            credentialDetail = "credential_source_missing";
            return;
        }
        try {
            JsonElement root = JsonParser.parseString(Files.readString(Path.of(source)));
            String key = findAliyunSecret(root);
            if (key == null || key.isBlank()) {
                credentialInjectionFailed = true;
                credentialDetail = "secret_key_missing";
                return;
            }
            LLMSite site = AvailableSites.LLM_SITES.get(SITE_ID);
            if (!(site instanceof LLMOpenAISite openAiSite)) {
                credentialInjectionFailed = true;
                credentialDetail = "aliyun_site_missing";
                return;
            }
            if (!credentialsInjected) {
                oldSecretKey = openAiSite.secretKey();
            }
            openAiSite.setSecretKey(key);
            credentialsInjected = true;
            credentialEverInjected = true;
            credentialInjectionFailed = false;
            credentialDetail = "injected";
        } catch (Throwable throwable) {
            credentialInjectionFailed = true;
            credentialDetail = "read_failed:" + throwable.getClass().getSimpleName();
            error("credentialInjection", throwable);
        }
    }

    /** 恢复原 key；可由服务端 action 或驱动 finish 的 finally 直接调用。 */
    public static synchronized void restoreCredentialsNow() {
        if (!credentialsInjected) {
            return;
        }
        try {
            LLMSite site = AvailableSites.LLM_SITES.get(SITE_ID);
            if (site instanceof LLMOpenAISite openAiSite) {
                openAiSite.setSecretKey(oldSecretKey);
            }
        } catch (Throwable throwable) {
            error("credentialRestore", throwable);
            credentialDetail = "restore_failed";
        } finally {
            credentialsInjected = false;
            oldSecretKey = null;
            credentialDetail = "restored";
        }
    }

    private static String findAliyunSecret(JsonElement element) {
        if (element == null) {
            return null;
        }
        if (element.isJsonObject()) {
            JsonObject object = element.getAsJsonObject();
            JsonElement id = object.get("id");
            if (id != null && id.isJsonPrimitive() && SITE_ID.equals(id.getAsString())) {
                JsonElement secret = object.get("secret_key");
                if (secret != null && secret.isJsonPrimitive() && !secret.getAsString().isBlank()) {
                    return secret.getAsString();
                }
            }
            for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
                String found = findAliyunSecret(entry.getValue());
                if (found != null) {
                    return found;
                }
            }
        } else if (element.isJsonArray()) {
            JsonArray array = element.getAsJsonArray();
            for (JsonElement child : array) {
                String found = findAliyunSecret(child);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static void loadFixture() throws Exception {
        Path path = outputDir().resolve("fixture.json");
        if (!Files.isRegularFile(path)) {
            throw new IllegalStateException("pass2 requires fixture.json from pass1: " + path);
        }
        fixture = JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8))
                .getAsJsonObject();
        check("fixtureJsonLoaded", true, path.toString());
    }

    private static Path outputDir() {
        return Path.of(System.getProperty(PROP_OUTPUT, "voice-bubble-results"));
    }

    public static JsonObject refToJson(VoiceMessageRef ref) {
        JsonObject object = new JsonObject();
        object.addProperty("messageId", ref.messageId());
        object.addProperty("contentHash", ref.contentHash());
        object.addProperty("byteSize", ref.byteSize());
        object.addProperty("durationMillis", ref.durationMillis());
        object.addProperty("serverWorldId", ref.serverWorldId());
        return object;
    }

    public static VoiceMessageRef refFromJson(JsonObject object) {
        return new VoiceMessageRef(requireString(object, "messageId"),
                requireString(object, "contentHash"), object.get("byteSize").getAsInt(),
                object.get("durationMillis").getAsLong(),
                requireString(object, "serverWorldId"));
    }

    private static String requireString(JsonObject object, String name) {
        JsonElement element = object == null ? null : object.get(name);
        if (element == null || !element.isJsonPrimitive()) {
            throw new IllegalStateException("fixture field missing: " + name);
        }
        return element.getAsString();
    }
}
