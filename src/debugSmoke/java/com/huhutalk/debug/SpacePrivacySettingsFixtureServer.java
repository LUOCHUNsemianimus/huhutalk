package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.PlayerTextMessage;
import com.huhutalk.common.space.SpaceModels.MaidSource;
import com.huhutalk.common.space.SpaceModels.MaidTopicVisibility;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.common.space.SpaceModels.PostView;
import com.huhutalk.common.space.SpaceModels.PrivacySettings;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.core.chat.PlayerTextMessageStore;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.core.space.SpaceStore;
import com.huhutalk.init.HuhuTalkItems;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.huhutalk.debug.MaidSpacePrivacyFixtureServer.*;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.DEDICATED_SERVER)
public final class SpacePrivacySettingsFixtureServer {
    static final boolean ENABLED = Boolean.getBoolean("huhutalk.spacePrivacySettingsFixture");
    private static final String MAID = "Amber Lantern";
    private static Path manualOutput;

    record Sample(MaidSource source, Post post) {}
    record Samples(SpaceSubject author, List<Sample> entries) {
        Post post(MaidSource source) {
            return entries.stream().filter(sample -> sample.source() == source).findFirst().orElseThrow().post();
        }
    }
    record Viewer(PrivacySettings settings, List<UUID> feed, List<UUID> author, boolean privateImage) {}
    record Facts(Viewer alice, Viewer bob, UUID playerPost, PlayerTextMessage interaction) {}

    private final Path output;
    private final Samples samples;
    private final SpaceStore store;
    private final PlayerTextMessageStore messages;
    private Post playerPost;
    private PlayerTextMessage interaction;
    private boolean restricted;

    SpacePrivacySettingsFixtureServer(MinecraftServer server, Path output, ServerPlayer alice, ServerPlayer bob)
            throws IOException {
        this.output = output;
        var root = server.getWorldPath(LevelResource.ROOT);
        messages = new PlayerTextMessageStore(root);
        require(!messages.hasConversation(alice.getUUID(), bob.getUUID()), "Alice and Bob must start as strangers");
        require(PrivacySettings.DEFAULT.equals(SpaceService.privacySettings(alice))
                        && PrivacySettings.DEFAULT.equals(SpaceService.privacySettings(bob)), "Expected default privacy settings");
        EntityMaid maid = spawnMaid(alice, MAID, true);
        samples = publish(server, maid);
        store = new SpaceStore(root, id -> id.equals(samples.author().id()) ? alice.getUUID() : null);
        write(output.resolve("source-samples.json"), samples);
    }

    boolean tick(ServerPlayer alice, ServerPlayer bob) throws IOException {
        require(SpaceService.explicitMaidVisibility(alice, samples.author()).isEmpty(),
                "Source samples require no explicit maid override");
        Path receipt = output.resolveSibling("alice").resolve("source-player-post.json");
        if (playerPost == null) {
            if (!Files.isRegularFile(receipt)) return false;
            Post candidate = read(receipt, Post.class);
            var author = SpaceSubject.player(alice.getUUID());
            require(author.equals(candidate.author()) && candidate.text().equals(playerText(samples))
                            && store.detail(author, candidate.id()).orElseThrow().post().equals(candidate),
                    "Client publication receipt does not match the server post");
            playerPost = candidate;
            snapshot("stranger", alice, bob);
        }
        if (interaction == null) {
            var sent = messages.history(alice.getUUID(), bob.getUUID(), 0, 10);
            if (sent.isEmpty()) return false;
            require(sent.size() == 1 && sent.getFirst().sender().equals(alice.getUUID())
                            && sent.getFirst().text().equals(friendText(samples))
                            && messages.hasConversation(alice.getUUID(), bob.getUUID())
                            && messages.hasConversation(bob.getUUID(), alice.getUUID()),
                    "Expected one real player message establishing both interaction contacts");
            interaction = sent.getFirst();
            snapshot("friends", alice, bob);
        }
        if (!restricted) {
            if (SpaceService.privacySettings(alice).maidTopics() != MaidTopicVisibility.OWNER_ONLY) return false;
            snapshot("restricted", alice, bob);
            restricted = true;
        }
        if (!Files.isRegularFile(output.resolveSibling("bob").resolve("source-filtered.json"))) return false;
        snapshot("filtered", alice, bob);
        return true;
    }

    private void snapshot(String stage, ServerPlayer alice, ServerPlayer bob) throws IOException {
        write(output.resolve("source-" + stage + ".json"), new Facts(view(alice), view(bob), playerPost.id(), interaction));
    }

    private Viewer view(ServerPlayer player) throws IOException {
        var viewer = SpaceSubject.player(player.getUUID());
        Post topic = samples.post(MaidSource.PRIVATE_CHAT);
        var sampleIds = new ArrayList<>(samples.entries().stream().map(sample -> sample.post().id()).toList());
        sampleIds.add(playerPost.id());
        return new Viewer(SpaceService.privacySettings(player),
                store.feed(viewer, 0, 100).entries().stream().map(PostView::post).map(Post::id)
                        .filter(sampleIds::contains).toList(),
                store.authorSpace(viewer, samples.author(), 0, 100).entries().stream().map(PostView::post)
                        .map(Post::id).toList(),
                store.readImage(viewer, topic.id(), topic.image().sha256()).isPresent());
    }

    static String playerText(Samples samples) { return "Public player control " + samples.author().id(); }
    static String friendText(Samples samples) { return "Interaction contact " + samples.author().id(); }

    private static Samples publish(MinecraftServer server, EntityMaid maid) throws IOException {
        var author = SpaceSubject.maid(MaidStableIdHelper.getOrCreateStableId(maid));
        var entries = new ArrayList<Sample>();
        for (MaidSource source : List.of(MaidSource.PRIVATE_CHAT, MaidSource.LIFE_STATUS, MaidSource.AGENT, MaidSource.WORLD_NEWS)) {
            UUID marker = UUID.randomUUID();
            Post post = SpaceService.publishMaid(server, maid, marker, source, MAID + " / " + source + " / " + marker,
                    source == MaidSource.PRIVATE_CHAT ? photograph() : null);
            require(author.equals(post.author()) && post.text().contains(marker.toString()), "Unexpected source publication");
            entries.add(new Sample(source, post));
        }
        return new Samples(author, List.copyOf(entries));
    }

    @SubscribeEvent
    public static void onStarted(ServerStartedEvent event) {
        if (Boolean.getBoolean("huhutalk.spacePrivacyManualFixture") && !ENABLED
                && !Boolean.getBoolean("huhutalk.maidSpacePrivacyFixture")
                && "127.0.0.1".equals(event.getServer().getLocalIp())) {
            manualOutput = output("huhutalk.maidSpaceFixtureOutput");
        }
    }

    @SubscribeEvent
    public static void onStopping(ServerStoppingEvent event) {
        manualOutput = null;
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post event) {
        if (manualOutput == null) return;
        var server = event.getServer();
        var alice = server.getPlayerList().getPlayerByName("HuhuAlice");
        var bob = server.getPlayerList().getPlayerByName("HuhuBob");
        if (!local(alice) || !local(bob) || alice.getUUID().equals(bob.getUUID())) return;
        Path report = manualOutput.resolve("manual-scene.json");
        manualOutput = null;
        try {
            if (Files.isRegularFile(report)) return;
            var maid = spawnMaid(alice, MAID, true);
            require(alice.getInventory().add(new ItemStack(HuhuTalkItems.PHONE_SMART.get()))
                            && bob.getInventory().add(new ItemStack(HuhuTalkItems.PHONE_SMART.get())),
                    "Could not give both players a phone");
            write(report, Map.of("maid", MAID, "maidUuid", maid.getUUID(),
                    "owner", Map.of("name", alice.getGameProfile().getName(), "uuid", alice.getUUID()),
                    "visitor", Map.of("name", bob.getGameProfile().getName(), "uuid", bob.getUUID()),
                    "location", Map.of("dimension", maid.level().dimension().location().toString(),
                            "x", maid.getX(), "y", maid.getY(), "z", maid.getZ()),
                    "examples", publish(server, maid)));
        } catch (Exception failure) {
            HuhuTalk.LOGGER.error("Could not prepare the manual space scene", failure);
            try {
                write(report.resolveSibling("failure.json"), Map.of("reason", failure.toString()));
            } catch (IOException evidenceFailure) {
                HuhuTalk.LOGGER.error("Could not save manual space scene failure", evidenceFailure);
            }
        }
    }

    private static boolean local(ServerPlayer player) {
        return player != null && player.connection.getConnection().getRemoteAddress() instanceof InetSocketAddress address
                && address.getAddress() != null && address.getAddress().isLoopbackAddress();
    }
}
