package com.huhutalk.debug;

import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.chat.PlayerTextMessageClient;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.space.SpaceModels.*;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.debug.MaidSpacePrivacyAcceptanceDriver.Run;
import com.huhutalk.debug.MaidSpacePrivacyFixtureServer.Scene;
import com.huhutalk.debug.SpacePrivacySettingsFixtureServer.Facts;
import com.huhutalk.debug.SpacePrivacySettingsFixtureServer.Samples;
import com.huhutalk.debug.SpacePrivacySettingsFixtureServer.Viewer;
import com.huhutalk.network.S2CSpacePacket.*;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.MainPage;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

import static com.huhutalk.debug.MaidSpacePrivacyAcceptanceDriver.*;
import static com.huhutalk.debug.MaidSpacePrivacyFixtureServer.read;
import static com.huhutalk.debug.MaidSpacePrivacyFixtureServer.require;
import static com.huhutalk.debug.MaidSpacePrivacyFixtureServer.write;
import static com.huhutalk.debug.SpacePrivacySettingsFixtureServer.friendText;
import static com.huhutalk.debug.SpacePrivacySettingsFixtureServer.playerText;

final class SpacePrivacySettingsAcceptance {
    private enum Step {
        START, DEFAULT_REOPEN, PLAYER_POST, OWNER_POSITIVE, WAIT_STRANGER, STRANGER_UI, STRANGER_WIRE,
        FRIEND_UI, FRIEND_THREAD, FRIEND_PROOF, TOPIC, TOPIC_SAVED, TOPIC_REOPEN, WITHDRAWN,
        WITHDRAWN_WIRE, FILTER_SETTINGS, MAID_SAVED, PLAYER_SAVED, FILTER_REOPEN, FILTER_UI, FILTER_WIRE, DONE
    }

    private static final PrivacySettings DEFAULT = PrivacySettings.DEFAULT;
    private static final PrivacySettings OWNER_ONLY = new PrivacySettings(MaidTopicVisibility.OWNER_ONLY,
            DEFAULT.maidFeed(), DEFAULT.playerFeed());
    private static final PrivacySettings NO_MAIDS = new PrivacySettings(DEFAULT.maidTopics(),
            MaidFeedPreference.NONE, DEFAULT.playerFeed());
    private static final PrivacySettings FILTERED = new PrivacySettings(DEFAULT.maidTopics(),
            MaidFeedPreference.NONE, PlayerFeedPreference.SELF_ONLY);

    private final Run run;
    private final Scene scene;
    private final List<String> screenshots = new ArrayList<>();
    private final Map<String, CompletableFuture<Result>> batch = new LinkedHashMap<>();
    private Step step = Step.START;
    private long enteredAt = System.nanoTime();
    private Samples samples;
    private Post topic;
    private Object previousSettings;
    private Object thread;
    private ResourceLocation topicTexture;
    private CompletableFuture<Result> wire;
    private int strangerRead;
    private Facts stranger;
    private Facts friends;
    private Facts restricted;
    private Facts filtered;
    private UUID friendRequest;

    SpacePrivacySettingsAcceptance(Run run, Scene scene) {
        this.run = run;
        this.scene = scene;
    }

    List<String> screenshots() { return List.copyOf(screenshots); }

    boolean tick(Minecraft mc) throws Exception {
        run.observations.put("sourceStep", step);
        if (samples == null) {
            Path evidence = run.sceneDir.resolve("source-samples.json");
            if (!ready(evidence)) return false;
            samples = read(evidence, Samples.class);
            topic = samples.post(MaidSource.PRIVATE_CHAT);
            run.observations.put("sourceSamples", samples);
        }
        if (step == Step.DEFAULT_REOPEN || step == Step.TOPIC_REOPEN || step == Step.FILTER_REOPEN) {
            if (!PhoneOverlay.isVisible()) {
                PhoneOverlay.toggle();
                return false;
            }
        }
        if (!settled()) return false;

        switch (step) {
            case START -> {
                if (!run.alice) {
                    advance(Step.STRANGER_UI);
                } else if (settings(DEFAULT)) {
                    capture("privacy-default.png");
                    advance(Step.DEFAULT_REOPEN);
                }
            }
            case DEFAULT_REOPEN -> {
                if (!reopen(mc, DEFAULT, "privacy-default-readback.png")) return false;
                advance(Step.PLAYER_POST);
            }
            case PLAYER_POST -> {
                if (wire == null) {
                    wire = SpaceClient.publish(SpaceClient.newDraft(), PlayerVisibility.PUBLIC, playerText(samples), null);
                } else if (wire.isDone()) {
                    Result result = wire.join();
                    require(result instanceof Published, "Player control publication failed: " + result);
                    write(run.output.resolve("source-player-post.json"), Published.class.cast(result).post());
                    advance(Step.OWNER_POSITIVE);
                }
            }
            case OWNER_POSITIVE -> {
                stranger = facts("stranger");
                if (stranger == null || !batchReady(() -> batch.put("owner-image", SpaceClient.image(topic.id(), topic.image())))) {
                    return false;
                }
                verifyImage(batch.get("owner-image").join());
                require(stranger.alice().author().containsAll(sampleIds()) && stranger.alice().privateImage()
                                && stranger.alice().settings().equals(DEFAULT)
                                && stranger.alice().feed().contains(stranger.playerPost()),
                        "Alice could not read her source samples or public player control");
                advance(Step.WAIT_STRANGER);
            }
            case WAIT_STRANGER -> {
                if (!run.peerSignal("bob", "source-stranger-checked")) return false;
                if (friendRequest == null) {
                    friendRequest = UUID.randomUUID();
                    require(PlayerTextMessageClient.send(friendRequest, scene.visitor(), friendText(samples)),
                            "Could not send the real player message");
                }
                friends = facts("friends");
                if (friends == null) return false;
                require(friends.interaction() != null && friends.interaction().sender().equals(scene.owner())
                                && friends.interaction().text().equals(friendText(samples)),
                        "Server did not record the interaction message");
                run.observations.put("interactionRequest", friendRequest);
                advance(Step.TOPIC);
            }
            case STRANGER_UI -> {
                stranger = facts("stranger");
                if (stranger == null || !feed(stranger.bob(), stranger)) return false;
                require(stranger.interaction() == null && stranger.bob().settings().equals(DEFAULT)
                                && stranger.bob().author().equals(List.of(samples.post(MaidSource.WORLD_NEWS).id()))
                                && stranger.bob().feed().contains(stranger.playerPost())
                                && !stranger.bob().privateImage(), "Invalid stranger control");
                capture("stranger-feed.png");
                advance(Step.STRANGER_WIRE);
            }
            case STRANGER_WIRE -> {
                if (!strangerWire()) return false;
                run.signal("source-stranger-checked");
                advance(Step.FRIEND_UI);
            }
            case FRIEND_UI -> {
                friends = facts("friends");
                if (friends == null) return false;
                if (!PlayerTextMessageClient.messages(scene.owner()).contains(friends.interaction())) return false;
                require(friends.bob().author().containsAll(sampleIds()) && friends.bob().privateImage()
                                && friends.bob().feed().containsAll(sampleIds()),
                        "Friends-only posts did not become readable");
                // A chat message can change the relationship without a space invalidation. Re-enter Feed.
                PhoneOverlay.popPage();
                advance(Step.FRIEND_THREAD);
            }
            case FRIEND_THREAD -> {
                if (!feed(friends.bob(), friends)) return false;
                run.openDiscussion(topic);
                thread = page();
                advance(Step.FRIEND_PROOF);
            }
            case FRIEND_PROOF -> {
                if (run.detail(topic) == null || run.textureId(topic) == null || !gap()) return false;
                if (!batchReady(() -> {
                    batch.put("friendLike", SpaceClient.like(topic.id(), true));
                    batch.put("friendComment", SpaceClient.comment(topic.id(), SpaceClient.newDraft(),
                            "Fixture interaction " + topic.id()));
                })) return false;
                Result liked = batch.get("friendLike").join();
                Result commented = batch.get("friendComment").join();
                require(liked instanceof Details details && details.view().likedByViewer()
                                && commented instanceof Commented, "Friend interaction failed");
                PostView view = run.detail(topic);
                if (!view.likedByViewer() || !list(page(), "comments").contains(Commented.class.cast(commented).comment())) {
                    return false;
                }
                topicTexture = run.textureId(topic);
                require(mc.getTextureManager().getTexture(topicTexture, null) != null,
                        "Friend attachment texture was not registered");
                run.observations.put("friendThread", view);
                run.observations.put("friendComment", commented);
                capture("friend-private-topic.png");
                advance(Step.WITHDRAWN);
            }
            case TOPIC -> {
                if (!run.peerSignal("bob", "source-friend-open") || !settings(DEFAULT)) return false;
                choose(0, MaidTopicVisibility.OWNER_ONLY, "private-topics-open.png", Step.TOPIC_SAVED);
            }
            case TOPIC_SAVED -> {
                if (!settings(OWNER_ONLY)) return false;
                captureSaved(0, "private-topics-saved.png");
                advance(Step.TOPIC_REOPEN);
            }
            case TOPIC_REOPEN -> {
                if (!reopen(mc, OWNER_ONLY, "private-topics-readback.png")) return false;
                advance(Step.FILTER_UI);
            }
            case WITHDRAWN -> {
                run.signal("source-friend-open");
                restricted = facts("restricted");
                if (restricted == null || !PhoneText.tr("gui.huhutalk.space.unavailable").equals(field(page(), "readError"))) {
                    return false;
                }
                require(page() == thread && field(page(), "post") == null && field(page(), "card") == null
                                && list(page(), "comments").isEmpty() && list(page(), "commentRows").isEmpty()
                                && number(page(), "bottomInset") == 0 && !flag(page(), "liking")
                                && !flag(page(), "sending") && run.textureId(topic) == null
                                && mc.getTextureManager().getTexture(topicTexture, null) == null,
                        "Bob retained content, interaction controls or the private topic texture");
                require(restricted.alice().settings().equals(OWNER_ONLY) && restricted.alice().privateImage()
                                && restricted.bob().settings().equals(DEFAULT) && !restricted.bob().privateImage()
                                && restricted.bob().author().size() == 3
                                && !restricted.bob().author().contains(topic.id()),
                        "The server restriction affected the wrong viewer or source");
                run.observations.put("revokedTexture", topicTexture.toString());
                capture("friend-topic-withdrawn.png");
                advance(Step.WITHDRAWN_WIRE);
            }
            case WITHDRAWN_WIRE -> {
                if (!gap() || !batchReady(() -> {
                    batch.put("image", SpaceClient.image(topic.id(), topic.image()));
                    batch.put("like", SpaceClient.like(topic.id(), false));
                    batch.put("comment", SpaceClient.comment(topic.id(), SpaceClient.newDraft(), "Rejected " + topic.id()));
                })) return false;
                for (var reply : batch.entrySet()) run.denied("source-withdrawn-" + reply.getKey(), reply.getValue().join());
                advance(Step.FILTER_SETTINGS);
            }
            case FILTER_SETTINGS -> {
                if (settings(DEFAULT)) choose(1, MaidFeedPreference.NONE, "maid-feed-open.png", Step.MAID_SAVED);
            }
            case MAID_SAVED -> {
                if (!settings(NO_MAIDS)) return false;
                if (!screenshots.contains("maid-feed-saved.png")) {
                    captureSaved(1, "maid-feed-saved.png");
                    return false;
                }
                choose(2, PlayerFeedPreference.SELF_ONLY, "player-feed-open.png", Step.PLAYER_SAVED);
            }
            case PLAYER_SAVED -> {
                if (!settings(FILTERED)) return false;
                captureSaved(2, "player-feed-saved.png");
                advance(Step.FILTER_REOPEN);
            }
            case FILTER_REOPEN -> {
                if (!reopen(mc, FILTERED, "feed-prefs-readback.png")) return false;
                run.signal("source-filtered");
                advance(Step.FILTER_UI);
            }
            case FILTER_UI -> {
                filtered = facts("filtered");
                if (filtered == null) return false;
                if (restricted == null) restricted = facts("restricted");
                if (restricted == null) return false;
                require(filtered.alice().equals(restricted.alice()) && filtered.alice().settings().equals(OWNER_ONLY)
                                && filtered.bob().settings().equals(FILTERED) && filtered.bob().feed().isEmpty()
                                && filtered.bob().author().equals(restricted.bob().author()) && !filtered.bob().privateImage(),
                        "Bob's feed filters changed author access or Alice's preferences or feed");
                if (!feed(run.alice ? filtered.alice() : filtered.bob(), filtered)) return false;
                capture(run.alice ? "owner-feed-after-bob-filters.png" : "bob-filtered-feed.png");
                advance(Step.FILTER_WIRE);
            }
            case FILTER_WIRE -> {
                if (!gap() || !batchReady(() -> {
                    batch.put("author", SpaceClient.author(samples.author(), 0, 12));
                    UUID id = run.alice ? topic.id() : filtered.playerPost();
                    batch.put("direct", SpaceClient.detail(id));
                    batch.put("image", SpaceClient.image(topic.id(), topic.image()));
                })) return false;
                Viewer viewer = run.alice ? filtered.alice() : filtered.bob();
                require(ids(batch.get("author").join()).equals(viewer.author()), "Filtered author query disagrees with server");
                require(batch.get("direct").join() instanceof Details details
                                && details.view().post().id().equals(run.alice ? topic.id() : filtered.playerPost()),
                        "A readable post was hidden on direct access");
                if (run.alice) verifyImage(batch.get("image").join());
                else run.denied("source-filtered-private-image", batch.get("image").join());
                run.observations.put("filteredWireAuthor", batch.get("author").join());
                run.observations.put("filteredWireDirect", batch.get("direct").join());
                advance(Step.DONE);
            }
            case DONE -> { return true; }
        }
        return false;
    }

    private boolean strangerWire() {
        var sources = List.of(MaidSource.PRIVATE_CHAT, MaidSource.LIFE_STATUS, MaidSource.AGENT, MaidSource.WORLD_NEWS);
        if (!gap()) return false;
        if (batch.isEmpty() && strangerRead < sources.size()) {
            Post post = samples.post(sources.get(strangerRead));
            batch.put("detail", SpaceClient.detail(post.id()));
            if (strangerRead == 0) {
                batch.put("author", SpaceClient.author(samples.author(), 0, 12));
                batch.put("feed", SpaceClient.feed(0, 12));
            }
        } else if (batch.isEmpty()) {
            batch.put("feed", SpaceClient.feed(0, 12));
        }
        if (batch.values().stream().anyMatch(request -> !request.isDone())) return false;
        if (strangerRead < sources.size()) {
            MaidSource source = sources.get(strangerRead);
            Result result = batch.get("detail").join();
            if (source == MaidSource.WORLD_NEWS) {
                require(result instanceof Details details && details.view().post().equals(samples.post(source)),
                        "Stranger could not directly open the world news post");
                run.observations.put("strangerNewsDirect", result);
            } else run.denied("source-stranger-" + source, result);
            if (strangerRead == 0) {
                require(ids(batch.get("author").join()).equals(stranger.bob().author()), "Stranger author reply disagrees with server");
                checkStrangerFeed("strangerFirstFeed");
            }
            strangerRead++;
            batch.clear();
            enteredAt = System.nanoTime();
            return false;
        }
        checkStrangerFeed("strangerSecondFeed");
        return true;
    }

    private void checkStrangerFeed(String key) {
        Result result = batch.get("feed").join();
        require(relevant(ids(result), stranger).equals(stranger.bob().feed()),
                "Stranger news recommendation changed for the same post and viewer");
        run.observations.put(key, result);
    }

    private boolean batchReady(Runnable send) {
        if (batch.isEmpty()) send.run();
        return batch.values().stream().allMatch(CompletableFuture::isDone);
    }

    private boolean feed(Viewer expected, Facts stage) throws ReflectiveOperationException {
        if (isPage("MainPage")) PhoneOverlay.openChatApp();
        else if (PhoneOverlay.isInChatApp() && !PhoneOverlay.isInSubPage() && !isPage("FeedPage")) {
            PhoneOverlay.switchTab(PhoneOverlay.Tab.FEED);
        } else if (isPage("FeedPage")) {
            if (!run.timelineReady()) return false;
            List<UUID> ids = list(page(), "posts").stream().map(PostView.class::cast)
                    .map(PostView::post).map(Post::id).toList();
            var actual = relevant(ids, stage);
            require(actual.equals(expected.feed()), "Settled phone feed disagrees with server: " + actual + " / " + expected.feed());
            run.observations.put(step + "-feed", ids);
            return true;
        } else PhoneOverlay.popPage();
        return false;
    }

    private List<UUID> relevant(List<UUID> ids, Facts stage) {
        var samplesAndPlayer = new ArrayList<>(sampleIds());
        samplesAndPlayer.add(stage.playerPost());
        return ids.stream().filter(samplesAndPlayer::contains).toList();
    }

    private List<UUID> sampleIds() {
        return samples.entries().stream().map(sample -> sample.post().id()).toList();
    }

    private static List<UUID> ids(Result result) {
        require(result instanceof Posts, "Expected a post list: " + result);
        var posts = Posts.class.cast(result).page();
        require(posts.nextCursor() == 0, "A fixture query returned an incomplete page");
        return posts.entries().stream().map(PostView::post).map(Post::id).toList();
    }

    private boolean settings(PrivacySettings expected) throws Exception {
        if (isPage("SpacePrivacySettingsPage")) {
            if (flag(page(), "pending") || flag(page(), "needsRead")) return false;
            require("".equals(field(page(), "status")), "Privacy page request failed: " + field(page(), "status"));
            require(expected.equals(field(page(), "settings")), "Unexpected privacy page readback: " + field(page(), "settings"));
            run.observations.put(step + "-settings", field(page(), "settings"));
            return true;
        }
        if (isPage("MainPage")) {
            int slot = MainPage.desktopSlots().stream().filter(app -> MainPage.KEY_SETTINGS.equals(app.key))
                    .findFirst().orElseThrow().slot;
            int[] center = MainPage.appIconCenterScreen(slot);
            click(center[0] - PhoneOverlay.getPhoneX(), center[1] - PhoneOverlay.getPhoneY(), "open Settings app");
        } else if (isPage("SettingsAppPage")) {
            int y = PhoneText.px(8) + PhoneText.height(Minecraft.getInstance().font, PhoneText.scale(0.75f))
                    + PhoneText.px(3) + PhoneText.px(6) + PhoneText.px(32) / 2;
            contentClick(midX(), y, "open Space Privacy from Settings");
        } else PhoneOverlay.popPage();
        return false;
    }

    private boolean reopen(Minecraft mc, PrivacySettings expected, String screenshot) throws Exception {
        if (previousSettings == null) {
            previousSettings = page();
            PhoneOverlay.popPage();
            PhoneOverlay.toggle();
            return false;
        }
        if (!settings(expected)) return false;
        require(page() != previousSettings && mc.player != null, "Privacy readback reused the previous page");
        previousSettings = null;
        capture(screenshot);
        return true;
    }

    private void choose(int control, Enum<?> value, String screenshot, Step next) throws ReflectiveOperationException {
        var rows = List.class.cast(invoke(page(), "layout"));
        int controlRow = 2 * control + 1;
        if (!screenshots.contains(screenshot)) {
            clickRow(rows.get(controlRow), "open " + value.getClass().getSimpleName());
            require(field(page(), "expanded") != null, "Dropdown did not open");
            capture(screenshot);
        } else {
            clickRow(rows.get(controlRow + 1 + value.ordinal()), "select " + value);
            advance(next);
        }
    }

    private void captureSaved(int control, String file) throws ReflectiveOperationException {
        require(field(page(), "expanded") == null, "Saved dropdown stayed open");
        Object row = List.class.cast(invoke(page(), "layout")).get(control * 2 + 1);
        reveal(rowMiddle(row), file);
        capture(file);
    }

    private static void clickRow(Object row, String action) throws ReflectiveOperationException {
        contentClick(midX(), rowMiddle(row), action);
    }

    private static double rowMiddle(Object row) throws ReflectiveOperationException {
        return number(row, "top") + number(row, "height") / 2.0;
    }

    private void verifyImage(Result result) {
        require(result instanceof ImageData data && topic.image().sha256().equals(VoiceUploadProtocol.sha256Hex(data.png()))
                        && data.png().length == topic.image().byteSize(), "Private topic attachment did not match the source");
        run.observations.put(step + "-attachment", topic.image());
    }

    private Facts facts(String name) throws Exception {
        Path file = run.sceneDir.resolve("source-" + name + ".json");
        if (!ready(file)) return null;
        Facts facts = read(file, Facts.class);
        run.observations.put(name + "-server", facts);
        return facts;
    }

    private void capture(String file) {
        screenshots.add(file);
        run.capture(file);
    }

    private boolean gap() { return System.nanoTime() - enteredAt >= Duration.ofMillis(425).toNanos(); }

    private void advance(Step next) {
        step = next;
        enteredAt = System.nanoTime();
        batch.clear();
        wire = null;
    }
}
