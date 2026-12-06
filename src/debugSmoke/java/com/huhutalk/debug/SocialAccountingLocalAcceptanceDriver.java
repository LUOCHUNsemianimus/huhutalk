package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMSite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.config.subconfig.AIConfig;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.HuhuTalk;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.network.S2CMaidOutingPacket;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.io.IOException;
import java.net.Proxy;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class SocialAccountingLocalAcceptanceDriver {
    static final String PROFILE = "social-accounting-local";
    static final String SITE = "huhutalk-social-accounting-local";
    static final String MODEL = "s02-social-accounting-model";
    record Identity(MinecraftServer server, UUID owner) {}
    record ClientSample(String key, long matches, long all) {}

    private static volatile Identity client;
    private static volatile SocialAccountingLocalScenario run;
    private static volatile boolean stop;
    private static long started;
    private static Path output;

    private SocialAccountingLocalAcceptanceDriver() {}

    private static boolean enabled() {
        return PROFILE.equals(System.getProperty("huhutalk.acceptanceProfile"))
                && !System.getProperty("huhutalk.voiceBubbleSmokeWorld", "").isBlank()
                && !System.getProperty("huhutalk.acceptanceOutput", "").isBlank();
    }

    static boolean narrationOnly() {
        return Boolean.getBoolean("huhutalk.acceptanceNarrationAccountingOnly");
    }

    static boolean narrationLateOfflineOnly() {
        return Boolean.getBoolean("huhutalk.acceptanceNarrationLateOfflineOnly");
    }

    private static boolean isolated(MinecraftServer server) {
        return server != null && !server.isDedicatedServer()
                && SocialLifeFactsAcceptanceDriver.world(server).equals(SocialLifeFactsAcceptanceDriver.expectedWorld());
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onJoin(EntityJoinLevelEvent event) {
        if (enabled() && event.getLevel() instanceof ServerLevel level && isolated(level.getServer())
                && event.getEntity() instanceof EntityMaid maid && (run == null || run.maid != maid)) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onClient(ClientTickEvent.Post event) {
        if (!enabled()) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (stop) {
            minecraft.stop();
            return;
        }
        var server = minecraft.getSingleplayerServer();
        client = isolated(server) && minecraft.player != null
                ? new Identity(server, minecraft.player.getUUID()) : null;
        var active = run;
        if (active == null || client == null || client.server() != active.server
                || !client.owner().equals(active.owner.getUUID())) return;
        if (active.lateOffline != null) {
            if (active.scope != null) active.lateOffline.clientTick(minecraft);
            return;
        }
        var scene = active.scene;
        boolean narration = narrationOnly();
        if ((!narration && scene == null) || active.scope == null) return;
        String key = narration ? NarrationAccountingLocalScenario.NARRATION : scene.key;
        String expected = narration ? NarrationAccountingLocalScenario.MESSAGE : scene.message();
        var messages = ChatHistoryStorage.getMessages(active.scope.maidId());
        active.clientSample = new ClientSample(key, messages.stream().filter(message ->
                !message.isPlayer() && expected.equals(message.text())).count(), messages.size());
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onServer(ServerTickEvent.Pre event) {
        var server = event.getServer();
        if (!enabled() || stop || !isolated(server)) return;
        try {
            if (started == 0) {
                started = System.nanoTime();
                Path path = Path.of(System.getProperty("huhutalk.acceptanceOutput")).toAbsolutePath().normalize();
                Files.createDirectories(path.getParent());
                Files.createDirectories(path);
                try (var entries = Files.list(path)) {
                    require(entries.findAny().isEmpty(), "output_not_fresh");
                }
                Files.createFile(path.resolve(".social-accounting-run"));
                output = path;
                require(!(narrationOnly() && narrationLateOfflineOnly()), "conflicting_fixture_modes");
                require(!AIConfig.LLM_ENABLED.get(), "startup_llm_enabled");
                require(AIConfig.LLM_PROXY_ADDRESS.get().isBlank(), "startup_proxy_configured");
            }
            require(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(115), "fixture_timeout");
            for (var level : server.getAllLevels()) {
                for (var entity : level.getAllEntities()) {
                    require(!(entity instanceof EntityMaid maid) || (run != null && run.maid == maid),
                            "foreign_maid_loaded");
                }
            }
            var players = server.getPlayerList().getPlayers();
            require(players.size() <= 1, "unexpected_player_count");
            var identity = client;
            if (run == null) {
                if (identity == null || identity.server() != server || players.isEmpty()) return;
                ServerPlayer owner = players.getFirst();
                require(owner.getUUID().equals(identity.owner()) && server.isSingleplayerOwner(owner.getGameProfile())
                        && owner.serverLevel() == server.overworld(), "unexpected_owner");
                if (!NetworkRegistry.hasChannel(owner.connection, S2CMaidOutingPacket.TYPE.id())) return;
                run = new SocialAccountingLocalScenario(server, owner, output);
                run.start();
            }
            require(identity != null && identity.server() == server && identity.owner().equals(run.owner.getUUID())
                    && players.size() == 1 && players.getFirst() == run.owner
                    && run.owner.serverLevel() == server.overworld() && run.maid.level() == server.overworld()
                    && (run.maid.isAlive() || (run.lateOffline != null && run.lateOffline.maidAbsent()))
                    && run.maid.isOwnedBy(run.owner), "world_or_owner_changed");
            if (run.tick()) finish(null);
        } catch (IOException | ReflectiveOperationException | RuntimeException error) {
            finish(error instanceof FixtureFailure ? error.getMessage() : error.getClass().getSimpleName());
        }
    }

    static void verifySite(LLMOpenAISite site, EntityMaid maid, URI uri) {
        require("http".equals(uri.getScheme()) && "127.0.0.1".equals(uri.getHost())
                && uri.toString().equals(site.url()) && !site.url().contains("@")
                && LLMSite.LLM_HTTP_CLIENT.followRedirects() == java.net.http.HttpClient.Redirect.NEVER
                && AIConfig.LLM_PROXY_ADDRESS.get().isBlank()
                && LLMSite.LLM_HTTP_CLIENT.proxy().map(proxy -> proxy.select(uri).equals(List.of(Proxy.NO_PROXY)))
                    .orElse(true), "unsafe_http_route");
        var manager = maid.getAiChatManager();
        require(AvailableSites.LLM_SITES.size() == 1 && AvailableSites.LLM_SITES.get(SITE) == site
                && manager.getLLMSite() == site && MODEL.equals(manager.getLLMModel()), "unexpected_model_selection");
    }

    private static void finish(String failure) {
        try {
            if (run != null) {
                run.close();
                run.report(failure);
            } else if (output != null) {
                AIConfig.LLM_ENABLED.set(false);
                SocialAccountingLocalScenario.reportSetupFailure(output, failure);
            }
        } catch (IOException | ReflectiveOperationException | RuntimeException error) {
            HuhuTalk.LOGGER.error("Social accounting fixture shutdown failed ({})", error.getClass().getSimpleName());
        } finally {
            stop = true;
        }
    }

    static void require(boolean condition, String code) {
        if (!condition) throw new FixtureFailure(code);
    }

    static final class FixtureFailure extends IllegalStateException {
        FixtureFailure(String code) { super(code); }
    }
}


