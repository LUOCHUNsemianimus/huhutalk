package com.huhutalk.debug;

import com.google.gson.JsonObject;
import com.huhutalk.HuhuTalk;
import com.huhutalk.api.phone.ui.PhoneList;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.ArchiveHistoryClient;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.core.archive.ArchiveEventKind;
import com.huhutalk.core.archive.ArchiveHistoryStatus;
import com.huhutalk.core.archive.ArchiveSource;
import com.huhutalk.client.MaidOutingClient;
import com.huhutalk.client.social.SocialSettingsClient;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.chat.PlayerImageMessageProtocol.ErrorCode;
import com.huhutalk.common.space.SpaceModels.MaidVisibility;
import com.huhutalk.common.space.SpaceModels.MaidVisibilityChange;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.common.space.SpaceModels.PostView;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.debug.MaidSpacePrivacyFixtureServer.Narrowing;
import com.huhutalk.debug.MaidSpacePrivacyFixtureServer.Scene;
import com.huhutalk.event.ClientModEvents;
import com.huhutalk.network.S2CMaidListPacket.MaidDisplayInfo;
import com.huhutalk.network.S2CSpacePacket.Commented;
import com.huhutalk.network.S2CSpacePacket.Details;
import com.huhutalk.network.S2CSpacePacket.Failure;
import com.huhutalk.network.S2CSpacePacket.Forwarded;
import com.huhutalk.network.S2CSpacePacket.ImageData;
import com.huhutalk.network.S2CSpacePacket.Posts;
import com.huhutalk.network.S2CSpacePacket.Published;
import com.huhutalk.network.S2CSpacePacket.Result;
import com.huhutalk.network.SocialSettingsPayloads;
import com.huhutalk.network.SocialSettingsPayloads.Receipt;
import com.huhutalk.network.SocialSettingsPayloads.Status;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.FeedPage;
import com.huhutalk.phone.pages.MaidInfoPage;
import com.huhutalk.phone.pages.MainPage;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static com.huhutalk.debug.MaidSpacePrivacyFixtureServer.*;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class MaidSpacePrivacyAcceptanceDriver {
    private static final boolean ENABLED = PROFILE.equals(System.getProperty("huhutalk.playerChatSmokeProfile"));
    private static final long REQUEST_GAP = Duration.ofMillis(400).toNanos();
    private static Run run;
    private static boolean finished;

    private MaidSpacePrivacyAcceptanceDriver() {}

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post event) {
        if (!ENABLED || finished) return;
        Minecraft mc = Minecraft.getInstance();
        try {
            if (run == null) run = new Run();
            run.tick(mc);
        } catch (Exception failure) {
            fail(mc, failure);
        }
    }

    @SubscribeEvent
    public static void onFrame(RenderFrameEvent.Post event) {
        if (!ENABLED || finished || run == null || run.screenshot == null) return;
        Minecraft mc = Minecraft.getInstance();
        try {
            run.saveScreenshot(mc, run.screenshot);
            run.screenshot = null;
        } catch (Exception failure) {
            fail(mc, failure);
        }
    }

    private static void fail(Minecraft mc, Exception failure) {
        HuhuTalk.LOGGER.error("Maid space privacy client fixture failed", failure);
        finished = true;
        try {
            if (run != null) {
                run.observations.put("failure", Map.of("step", run.step, "page", pageName(),
                        "reason", failure.toString()));
                run.finish(mc, false);
            }
        } catch (IOException evidenceFailure) {
            HuhuTalk.LOGGER.error("Could not save maid space client failure", evidenceFailure);
        } finally {
            mc.stop();
        }
    }

    private enum Step {
        JOIN, OPEN, TALK, FEED,
        OWNER_LIST, OWNER_CONTACTS, OWNER_CONTACT_INFO, OWNER_CONTACT_SETTINGS, OWNER_CONTACT_RETURN,
        OWNER_DEFAULT, OWNER_PUBLIC, OWNER_FIRST_POST, OWNER_OPEN, OWNER_NARROW,
        OWNER_REOPEN, OWNER_NEW_POLICY, OWNER_FUTURE, OWNER_HISTORY, OWNER_HISTORY_REPLY, OWNER_DONE,
        VISITOR_DEFAULT, VISITOR_FIRST_POST, VISITOR_OPEN, VISITOR_INTERACTIONS, VISITOR_IMAGE,
        VISITOR_PUBLIC, VISITOR_RACE, VISITOR_NARROW, VISITOR_DENIED, VISITOR_FUTURE,
        VISITOR_FUTURE_DENIED, VISITOR_HISTORY, VISITOR_HISTORY_DETAIL, VISITOR_HISTORY_IMAGE,
        AUTO_COMMENT, COMMENT, FORWARD, OWNER_FORWARD_PUBLISH, OWNER_FORWARD,
        MISSING_FORWARD, FORWARD_FINISH, SETTINGS, HOME_OUTING
    }

    static final class Run {
        private final String role = System.getProperty("huhutalk.playerChatSmokeRole");
        private final String prefix;
        final boolean alice;
        final Path output = output("huhutalk.playerChatSmokeOutput");
        final Path sceneDir = output.resolveSibling("scene");
        final Map<String, Object> observations = new LinkedHashMap<>();
        private final Map<String, Object> checks = new LinkedHashMap<>();
        private final Map<String, CompletableFuture<Result>> requests = new LinkedHashMap<>();
        private final long joinStartedAt = System.nanoTime();
        private final long joinBudget = Duration.ofSeconds(360).toNanos();
        private final long businessBudgetSeconds = SocialHomeOutingFixture.ENABLED ? 360 : 240;
        private long businessDeadline;

        private Step step = Step.JOIN;
        private long enteredAt = System.nanoTime();
        private Scene scene;
        private Post oldPost;
        private Post newPost;
        private String screenshot;
        private Object openedDetail;
        private Object ownerContactInfo;
        private ResourceLocation originalTexture;
        private SpaceClient.Subscription updates;
        private int invalidations;
        private int invalidationsBeforeNarrow;
        private long invalidatedAtMillis;
        private long sentAtMillis;
        private MaidSpaceCommentAcceptance comment;
        private MaidAutoCommentAcceptance automatic;
        private SpacePrivacySettingsAcceptance settings;
        private CompletableFuture<Result> forward;
        private Post ownerPost;
        private UUID missingPost;
        private List<ChatHistoryStorage.ChatMessageEntry> beforeDenied;
        private boolean archiveRequested;
        private SocialHomeOutingFixture.Subject outingSubject;
        private CompletableFuture<Receipt> socialRequest;
        private final Map<String, Receipt> socialReceipts = new LinkedHashMap<>();
        private ChatPage outingChat;
        private boolean outingCaptured;
        private CompletableFuture<Result> lifePostDetail;

        Run() {
            require("Alice".equals(role) || "Bob".equals(role), "Unexpected fixture role " + role);
            prefix = role.toLowerCase(Locale.ROOT);
            alice = "Alice".equals(role);
            observations.put("role", role);
            observations.put("pid", ProcessHandle.current().pid());
            observations.put("tlmVersion", tlmVersion());
        }

        void tick(Minecraft mc) throws Exception {
            long now = System.nanoTime();
            if (step == Step.JOIN) {
                require(now - joinStartedAt < joinBudget,
                        "Client JOIN timed out waiting for the dedicated scene and both space clients");
            } else {
                require(now - businessDeadline < 0, "Client business window timed out in " + step + " on " + pageName());
            }
            require(!ready(sceneDir.resolve("failure.json")), "Dedicated fixture failed. See scene/failure.json.");
            Path peer = output.resolveSibling(alice ? "bob" : "alice").resolve("acceptance.json");
            if (ready(peer)) {
                require(read(peer, JsonObject.class).get("completed").getAsBoolean(),
                        "Peer fixture failed. See its observations.");
            }
            if (screenshot != null) return;
            if (step != Step.JOIN) {
                require(mc.player != null && SpaceClient.available(), "Space connection lost in " + step);
            }
            switch (step) {
                case JOIN -> {
                    if (mc.player == null || mc.screen != null || !SpaceClient.available()) return;
                    Path file = sceneDir.resolve("scene.json");
                    if (!ready(file)) return;
                    scene = read(file, Scene.class);
                    var own = mc.player.getGameProfile();
                    var other = mc.getConnection().getPlayerInfo(alice ? scene.visitor() : scene.owner());
                    if (other == null) return;
                    require(own.getName().equals("Huhu" + role) && own.getId().equals(alice ? scene.owner() : scene.visitor())
                                    && other.getProfile().getName().equals(alice ? "HuhuBob" : "HuhuAlice"),
                            "Connected players do not match the dedicated fixture identities");
                    require(scene.tlmVersion().equals(observations.get("tlmVersion")), "Client and server TLM versions differ");
                    long businessStartedAt = System.nanoTime();
                    long joinElapsed = businessStartedAt - joinStartedAt;
                    require(joinElapsed < joinBudget, "Client JOIN timed out verifying the dedicated scene");
                    observations.put("joinElapsedMillis", Duration.ofNanos(joinElapsed).toMillis());
                    observations.put("businessBudgetSeconds", businessBudgetSeconds);
                    businessDeadline = businessStartedAt + Duration.ofSeconds(businessBudgetSeconds).toNanos();
                    observations.put("scene", scene);
                    observations.put("spaceChannelReady", true);
                    updates = SpaceClient.observe(update -> {
                        if (update == SpaceClient.Update.INVALIDATED) {
                            invalidations++;
                            invalidatedAtMillis = System.currentTimeMillis();
                        }
                    });
                    if (!PhoneOverlay.isFloatingScreen()) KeyMapping.click(ClientModEvents.TOGGLE_PHONE.getKey());
                    advance(Step.OPEN);
                }
                case OPEN -> {
                    if (!settled() || !(page() instanceof MainPage)) return;
                    PhoneOverlay.openChatApp();
                    advance(Step.TALK);
                }
                case TALK -> {
                    if (!settled() || !PhoneOverlay.isInChatApp()) return;
                    PhoneOverlay.switchTab(PhoneOverlay.Tab.FEED);
                    advance(Step.FEED);
                }
                case FEED -> {
                    if (!(page() instanceof FeedPage) || !timelineReady()) return;
                    require(list(page(), "posts").isEmpty(), "Initial feed is not empty");
                    if (alice) {
                        contentClick(2 * pad(), number(page(), "maidSpacesTop")
                                + number(page(), "controlHeight") / 2.0, "open maid spaces");
                        advance(Step.OWNER_LIST);
                    } else {
                        advance(Step.VISITOR_DEFAULT);
                        requests.put("author", SpaceClient.author(scene.author(), 0, 12));
                        requests.put("policy", SpaceClient.maidVisibility(scene.author()));
                    }
                }
                case OWNER_LIST -> {
                    if (!settled() || !isPage("SpaceMaidListPage")) return;
                    var maids = list(page(), "maids");
                    for (int i = 0; i < maids.size(); i++) {
                        var maid = MaidDisplayInfo.class.cast(maids.get(i));
                        if (!scene.stableId().equals(maid.stableId())) continue;
                        require(MAID_NAME.equals(maid.name()), "Wrong contact name for the fixture maid");
                        observations.put("maidContact", maid);
                        PhoneOverlay.switchTab(PhoneOverlay.Tab.CONTACT);
                        advance(Step.OWNER_CONTACTS);
                        return;
                    }
                }
                case OWNER_CONTACTS -> {
                    if (!settled() || !isPage("ContactListPage")) return;
                    var rows = list(page(), "rows");
                    var contacts = PhoneList.class.cast(field(page(), "list"));
                    for (int i = 0; i < rows.size(); i++) {
                        if (invoke(rows.get(i), "maid") instanceof MaidDisplayInfo maid
                                && scene.stableId().equals(maid.stableId())) {
                            contentClick(PhoneText.px(10), contacts.itemY(i) + 2, "open maid contact info");
                            advance(Step.OWNER_CONTACT_INFO);
                            return;
                        }
                    }
                }
                case OWNER_CONTACT_INFO -> {
                    if (!settled()) return;
                    requireOwnerPage("ContactInfoPage");
                    require(MAID_NAME.equals(invoke(page(), "name")), "Contact info showed the wrong maid name");
                    require(scene.author().equals(field(page(), "contact")), "Opened a different maid contact");
                    if (!ready(output.resolve("maid-contact-info.png"))) {
                        capture("maid-contact-info.png");
                        return;
                    }
                    ownerContactInfo = page();
                    click(number(page(), "gearX") + 2, PhoneOverlay.getStatusBarHeight() + 2, "open maid contact settings");
                    advance(Step.OWNER_CONTACT_SETTINGS);
                }
                case OWNER_CONTACT_SETTINGS -> {
                    if (!settled()) return;
                    requireOwnerPage("MaidInfoPage");
                    require(page() instanceof MaidInfoPage info && scene.stableId().equals(info.getStableId()),
                            "Contact settings opened a different maid");
                    if (!ready(output.resolve("maid-contact-settings.png"))) {
                        capture("maid-contact-settings.png");
                        return;
                    }
                    click(2, PhoneOverlay.getStatusBarHeight() + 2, "return to maid contact info");
                    advance(Step.OWNER_CONTACT_RETURN);
                }
                case OWNER_CONTACT_RETURN -> {
                    if (!settled()) return;
                    requireOwnerPage("ContactInfoPage");
                    require(page() == ownerContactInfo, "Back did not restore the original maid contact page");
                    contentClick(midX(), number(page(), "spaceTop") + 2, "open maid space from contact preview");
                    advance(Step.OWNER_DEFAULT);
                }
                case OWNER_DEFAULT -> {
                    if (!settled()) return;
                    requireOwnerPage("AuthorSpacePage");
                    if (!ownerPolicy(null) || !timelineReady()) return;
                    require(list(page(), "posts").isEmpty(), "The owner's initial space is not empty");
                    if (!peerSignal("bob", "private-checked")) return;
                    observations.put("ownerDefault", "source default (no explicit policy)");
                    capture("owner-default.png", Step.OWNER_PUBLIC);
                }
                case OWNER_PUBLIC -> {
                    if (!settled()) return;
                    requireOwnerPage("AuthorSpacePage");
                    if (ownerPolicy(null)) choosePolicy(MaidVisibilityChange.PUBLIC_NEW_POSTS);
                    else if (ownerPolicy(MaidVisibility.PUBLIC) && timelineReady()) {
                        observations.put("ownerInitialPublic", field(page(), "visibility"));
                        capture("owner-initial-public.png", Step.OWNER_FIRST_POST);
                    }
                }
                case OWNER_FIRST_POST -> {
                    signal("initial-public");
                    if (!loadOldPost() || timelinePost(oldPost) == null) return;
                    openDiscussion(oldPost);
                    advance(Step.OWNER_OPEN);
                }
                case OWNER_OPEN -> {
                    PostView view = detail(oldPost);
                    if (view == null || textureId(oldPost) == null) return;
                    observations.put("ownerBeforeNarrow", view);
                    capture("owner-public-post.png", Step.OWNER_NARROW);
                }
                case OWNER_NARROW -> {
                    signal("owner-open");
                    if (!ready(sceneDir.resolve("narrowed.json")) || invalidations <= invalidationsBeforeNarrow) return;
                    PostView view = detail(oldPost);
                    if (view == null || textureId(oldPost) == null) return;
                    require(page() == openedDetail, "Owner left the original detail page");
                    Narrowing toolReceipt = read(sceneDir.resolve("narrowed.json"), Narrowing.class);
                    require("owner_only".equals(toolReceipt.choice()), "Fixture did not request owner-only visibility");
                    observations.put("toolReceipt", toolReceipt);
                    observations.put("ownerAfterNarrow", view);
                    capture("owner-restricted-post.png", Step.OWNER_REOPEN);
                }
                case OWNER_REOPEN -> {
                    pass("owner", "owner-default.png", "owner-initial-public.png", "owner-public-post.png");
                    pass("narrow", "owner-restricted-post.png");
                    PhoneOverlay.popPage();
                    advance(Step.OWNER_NEW_POLICY);
                }
                case OWNER_NEW_POLICY -> {
                    if (!peerSignal("bob", "narrow-checked")) return;
                    if (ownerPolicy(MaidVisibility.OWNER_ONLY)) {
                        observations.put("ownerRestrictedPolicy", field(page(), "visibility"));
                        choosePolicy(MaidVisibilityChange.PUBLIC_NEW_POSTS);
                    } else if (ownerPolicy(MaidVisibility.PUBLIC)) {
                        capture("owner-future-policy.png", Step.OWNER_FUTURE);
                    }
                }
                case OWNER_FUTURE -> {
                    signal("future-public");
                    if (!loadNewPost() || timelinePost(newPost) == null || timelinePost(oldPost) == null) return;
                    if (!peerSignal("bob", "future-checked")) return;
                    observations.put("ownerFutureReadback", List.of(timelinePost(newPost), timelinePost(oldPost)));
                    advance(Step.OWNER_HISTORY);
                }
                case OWNER_HISTORY -> {
                    if (ownerPolicy(MaidVisibility.PUBLIC) && choosePolicy(MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY)) {
                        advance(Step.OWNER_HISTORY_REPLY);
                    }
                }
                case OWNER_HISTORY_REPLY -> {
                    if (!ownerPolicy(MaidVisibility.PUBLIC)) return;
                    require(!flag(page(), "choosing"), "History choice failed: " + field(page(), "policyStatus"));
                    observations.put("ownerHistoryPolicy", field(page(), "visibility"));
                    capture("owner-history-policy.png", Step.OWNER_DONE);
                }
                case OWNER_DONE -> {
                    if (!peerSignal("bob", "history-checked")) return;
                    pass("widen", "owner-future-policy.png", "owner-history-policy.png");
                    signal("privacy-checked");
                    if (MaidAutoCommentFixtureServer.ENABLED || MaidSpaceCommentFixtureServer.ENABLED) {
                        advance(MaidAutoCommentFixtureServer.ENABLED ? Step.AUTO_COMMENT : Step.COMMENT);
                    } else completeBaseline(mc);
                }
                case AUTO_COMMENT -> {
                    if (automatic == null) automatic = new MaidAutoCommentAcceptance(this, scene);
                    if (automatic.tick(mc)) {
                        addCheck(prefix + "-maid-auto-comment", automatic.screenshots());
                        if (MaidSpaceCommentFixtureServer.ENABLED) advance(Step.COMMENT);
                        else completeBaseline(mc);
                    }
                }
                case COMMENT -> {
                    if (comment == null) comment = new MaidSpaceCommentAcceptance(this, scene);
                    if (comment.tick(mc)) {
                        addCheck(prefix + "-maid-space-comment", comment.screenshots());
                        if (alice) addCheck("alice-d02-private-post-selector", List.of("d02-attachment-scope.png"));
                        completeBaseline(mc);
                    }
                }
                case FORWARD -> checkForward();
                case OWNER_FORWARD_PUBLISH -> publishOwnerPost();
                case OWNER_FORWARD -> checkOwnerForward();
                case MISSING_FORWARD -> checkMissingForward();
                case FORWARD_FINISH -> finishForward(mc);
                case SETTINGS -> {
                    if (settings == null) settings = new SpacePrivacySettingsAcceptance(this, scene);
                    if (settings.tick(mc)) {
                        addCheck(alice ? "alice-space-privacy-settings" : "bob-space-privacy-feed",
                                settings.screenshots());
                        afterSettings(mc);
                    }
                }
                case HOME_OUTING -> checkHomeOuting(mc);
                default -> visitorTick(mc);
            }
        }


        private void visitorTick(Minecraft mc) throws ReflectiveOperationException, IOException {
            switch (step) {
                case VISITOR_DEFAULT -> {
                    if (!repliesReady()) return;
                    Result author = reply("author");
                    require(author instanceof Posts posts && posts.page().entries().isEmpty()
                                    && posts.page().nextCursor() == 0,
                            "Bob's initial author query was not empty");
                    observations.put("visitorDefaultAuthor", author);
                    denied("visitorDefaultPolicy", reply("policy"));
                    signal("private-checked");
                    advance(Step.VISITOR_FIRST_POST);
                }
                case VISITOR_FIRST_POST -> {
                    if (!loadOldPost() || timelinePost(oldPost) == null) return;
                    observations.put("visitorPublicFeed", timelinePost(oldPost));
                    openDiscussion(oldPost);
                    advance(Step.VISITOR_OPEN);
                }
                case VISITOR_OPEN -> {
                    if (detail(oldPost) == null || textureId(oldPost) == null) return;
                    advance(Step.VISITOR_INTERACTIONS);
                    requests.put("like", SpaceClient.like(oldPost.id(), true));
                    requests.put("comment", SpaceClient.comment(oldPost.id(), SpaceClient.newDraft(), PUBLIC_COMMENT));
                }
                case VISITOR_INTERACTIONS -> {
                    if (!repliesReady()) return;
                    require(reply("like") instanceof Details liked && liked.view().likedByViewer(),
                            "Bob could not like the public post: " + reply("like"));
                    require(reply("comment") instanceof Commented commented
                                    && commented.comment().author().equals(SpaceSubject.player(scene.visitor()))
                                    && commented.comment().text().equals(PUBLIC_COMMENT),
                            "Bob could not comment on the public post: " + reply("comment"));
                    PostView view = detail(oldPost);
                    if (view == null || !view.likedByViewer() || view.likeCount() != 1 || view.commentCount() != 1
                            || !list(page(), "comments").contains(Commented.class.cast(reply("comment")).comment())
                            || !gap()) return;
                    originalTexture = textureId(oldPost);
                    if (originalTexture == null
                            || System.nanoTime() < Long.class.cast(field(field(page(), "cards"), "imageAt"))) return;
                    require(mc.getTextureManager().getTexture(originalTexture, null) != null,
                            "Public attachment texture is missing from the texture manager");
                    observations.put("visitorPublicDetail", view);
                    observations.put("visitorPublicComment", reply("comment"));
                    observations.put("visitorPublicTexture", originalTexture.toString());
                    capture("visitor-public-post.png", Step.VISITOR_IMAGE);
                    requests.put("image", SpaceClient.image(oldPost.id(), oldPost.image()));
                }
                case VISITOR_IMAGE -> {
                    if (!repliesReady()) return;
                    imageReadback("visitorPublicImage", reply("image"));
                    pass("public", "visitor-public-post.png");
                    signal("public-open");
                    advance(Step.VISITOR_PUBLIC);
                }
                case VISITOR_PUBLIC -> {
                    if (!ready(sceneDir.resolve("narrow-armed.json"))) return;
                    require(page() == openedDetail && detail(oldPost) != null && originalTexture.equals(textureId(oldPost)),
                            "Bob did not keep his original public detail and texture open");
                    invalidationsBeforeNarrow = invalidations;
                    advance(Step.VISITOR_RACE);
                    requests.put("inFlightDetail", SpaceClient.detail(oldPost.id()));
                    requests.put("inFlightImage", SpaceClient.image(oldPost.id(), oldPost.image()));
                    require(requests.values().stream().noneMatch(CompletableFuture::isDone),
                            "The in-flight requests must still be pending when the tool is released");
                    sentAtMillis = System.currentTimeMillis();
                    signal("requests-sent");
                }
                case VISITOR_RACE -> {
                    if (invalidations <= invalidationsBeforeNarrow) return;
                    require(requests.values().stream().allMatch(CompletableFuture::isCancelled),
                            "Invalidation left an in-flight space request as a usable reply");
                    requireWithdrawn(mc);
                    observations.put("visitorInvalidation", Map.of("requestsCancelled", List.copyOf(requests.keySet()),
                            "sentAtMillis", sentAtMillis, "receivedAtMillis", invalidatedAtMillis,
                            "oldTexture", originalTexture.toString(), "textureStillRegistered", false,
                            "samePage", true, "bodyCleared", true, "interactionsCleared", true));
                    capture("visitor-revoked.png", Step.VISITOR_NARROW);
                }
                case VISITOR_NARROW -> {
                    requireWithdrawn(mc);
                    if (!PhoneText.tr("gui.huhutalk.space.unavailable").equals(field(page(), "readError")) || !gap()) return;
                    observations.put("visitorRevokedPage", field(page(), "readError"));
                    capture("visitor-denied.png", Step.VISITOR_DENIED);
                    requests.put("image", SpaceClient.image(oldPost.id(), oldPost.image()));
                    requests.put("like", SpaceClient.like(oldPost.id(), false));
                    requests.put("comment", SpaceClient.comment(oldPost.id(), SpaceClient.newDraft(), "Rejected comment"));
                }
                case VISITOR_DENIED -> {
                    requireWithdrawn(mc);
                    if (!repliesReady()) return;
                    requests.forEach((operation, response) -> denied("narrow-" + operation, response.join()));
                    pass("narrow", "visitor-revoked.png", "visitor-denied.png");
                    signal("narrow-checked");
                    PhoneOverlay.popPage();
                    advance(Step.VISITOR_FUTURE);
                }
                case VISITOR_FUTURE -> {
                    if (!(page() instanceof FeedPage) || !loadNewPost() || timelinePost(newPost) == null || !gap()) return;
                    require(timelinePost(oldPost) == null, "Future-only publication exposed the historical post");
                    require(Long.valueOf(0).equals(field(page(), "nextCursor")), "Fixture feed unexpectedly has more pages");
                    observations.put("visitorFutureFeed", List.copyOf(list(page(), "posts")));
                    capture("visitor-future-feed.png", Step.VISITOR_FUTURE_DENIED);
                    requests.put("detail", SpaceClient.detail(oldPost.id()));
                    requests.put("image", SpaceClient.image(oldPost.id(), oldPost.image()));
                }
                case VISITOR_FUTURE_DENIED -> {
                    if (!repliesReady()) return;
                    requests.forEach((operation, response) -> denied("future-" + operation, response.join()));
                    signal("future-checked");
                    advance(Step.VISITOR_HISTORY);
                }
                case VISITOR_HISTORY -> {
                    if (timelinePost(oldPost) == null || timelinePost(newPost) == null) return;
                    observations.put("visitorHistoricalFeed", List.copyOf(list(page(), "posts")));
                    openDiscussion(oldPost);
                    advance(Step.VISITOR_HISTORY_DETAIL);
                }
                case VISITOR_HISTORY_DETAIL -> {
                    PostView view = detail(oldPost);
                    ResourceLocation texture = textureId(oldPost);
                    if (view == null || texture == null || !gap() || list(page(), "comments").isEmpty()
                            || System.nanoTime() < Long.class.cast(field(field(page(), "cards"), "imageAt"))) return;
                    require(!texture.equals(originalTexture), "Bob reused his revoked texture");
                    require(view.likeCount() == 1 && view.likedByViewer() && view.commentCount() == 1
                                    && list(page(), "comments").equals(List.of(
                                            Commented.class.cast(observations.get("visitorPublicComment")).comment())),
                            "Rejected interactions changed the original discussion");
                    observations.put("visitorHistoricalDetail", view);
                    observations.put("visitorHistoricalTexture", texture.toString());
                    capture("visitor-historical-post.png", Step.VISITOR_HISTORY_IMAGE);
                    requests.put("image", SpaceClient.image(oldPost.id(), oldPost.image()));
                }
                case VISITOR_HISTORY_IMAGE -> {
                    if (!repliesReady()) return;
                    imageReadback("visitorHistoricalImage", reply("image"));
                    pass("history", "visitor-future-feed.png", "visitor-historical-post.png");
                    signal("history-checked");
                    if (MaidAutoCommentFixtureServer.ENABLED || MaidSpaceCommentFixtureServer.ENABLED) {
                        advance(MaidAutoCommentFixtureServer.ENABLED ? Step.AUTO_COMMENT : Step.COMMENT);
                    } else {
                        completeBaseline(mc);
                    }
                }
                default -> throw new IllegalStateException("Unexpected visitor step " + step);
            }
        }

        private void completeBaseline(Minecraft mc) throws IOException {
            advance(Step.FORWARD);
        }

        private void checkForward() throws IOException {
            if (!ready(sceneDir.resolve("forward-ready.json")) || !loadNewPost()) return;
            if (forward == null) {
                if (!alice) beforeDenied = List.copyOf(ChatHistoryStorage.getMessages(scene.stableId()));
                forward = SpaceClient.forward(newPost.id(), scene.author());
                return;
            }
            if (!forward.isDone()) return;
            if (alice) {
                if (!verifyForward(newPost, MaidSpaceForwardFixture.REPLY, "forward-server.json", "privateForward")) return;
                pass("forward");
                advance(Step.OWNER_FORWARD_PUBLISH);
            } else {
                denied("foreignMaidForwardRejected", forward.join());
                observations.put("foreignMaidForwardPostId", newPost.id());
                signal("forward-checked");
                advance(Step.FORWARD_FINISH);
            }
        }

        private void publishOwnerPost() throws IOException {
            if (!gap()) return;
            if (!requests.containsKey("publish")) {
                requests.put("publish", SpaceClient.publish(SpaceClient.newDraft(), MaidSpaceForwardFixture.OWNER_TEXT, null));
                return;
            }
            if (!repliesReady()) return;
            if (!(reply("publish") instanceof Published published)) {
                throw new IllegalStateException("Owner post publication failed: " + reply("publish"));
            }
            ownerPost = published.post();
            require(ownerPost.author().equals(SpaceSubject.player(scene.owner()))
                    && MaidSpaceForwardFixture.OWNER_TEXT.equals(ownerPost.text()), "Unexpected player publication");
            observations.put("ownerPublication", published);
            write(output.resolve("owner-forward-publication.json"), ownerPost);
            forward = null;
            advance(Step.OWNER_FORWARD);
        }

        private void checkOwnerForward() throws IOException {
            if (!ready(sceneDir.resolve("owner-forward-ready.json")) || !gap()) return;
            if (forward == null) {
                forward = SpaceClient.forward(ownerPost.id(), scene.author());
                return;
            }
            if (!forward.isDone()
                    || !verifyForward(ownerPost, MaidSpaceForwardFixture.OWNER_REPLY, "owner-forward-server.json",
                    "d04-owner-post-forward-model")) return;
            addCheck("alice-d04-owner-post-forward-model", List.of());
            beforeDenied = List.copyOf(ChatHistoryStorage.getMessages(scene.stableId()));
            missingPost = UUID.randomUUID();
            advance(Step.MISSING_FORWARD);
        }

        private boolean verifyForward(Post post, String replyText, String receiptFile, String label) throws IOException {
            require(forward.join() instanceof Forwarded, "Owner could not send the private forward: " + forward.join());
            var history = ChatHistoryStorage.getMessages(scene.stableId());
            var replies = history.stream().filter(entry -> replyText.equals(entry.text())).toList();
            Path receiptPath = sceneDir.resolve(receiptFile);
            if (replies.isEmpty() || !ready(receiptPath)) return false;
            var receipt = read(receiptPath, MaidSpaceForwardFixture.Receipt.class);
            var references = history.stream().filter(entry -> post.id().equals(entry.postId())).toList();
            require(post.id().toString().equals(receipt.postId()) && references.size() == 1
                    && references.getFirst().isPlayer() && references.getFirst().text().isEmpty()
                    && replies.size() == 1 && !replies.getFirst().isPlayer()
                    && history.stream().noneMatch(entry -> entry.text().contains(post.text())),
                    "Client did not record one typed reference and private reaction for " + post.id());
            if (!archiveRequested) {
                ArchiveHistoryClient.open(scene.stableId());
                archiveRequested = true;
                return false;
            }
            if (ArchiveHistoryClient.isLoading()) return false;
            require(ArchiveHistoryClient.status() == ArchiveHistoryStatus.OK, "Could not read the client's archive");
            var archive = ArchiveHistoryClient.records();
            var quotes = archive.stream().filter(record -> record.event() != null
                    && post.id().equals(record.event().postId())).toList();
            var reactions = archive.stream().filter(record -> replyText.equals(record.text())).toList();
            require(quotes.size() == 1 && reactions.size() == 1, "Client archive did not contain one forward pair");
            var quote = quotes.getFirst();
            var reaction = reactions.getFirst();
            require(quote.event().kind() == ArchiveEventKind.SPACE_POST_FORWARDED && quote.isPlayer()
                    && quote.text().isEmpty() && quote.source() == ArchiveSource.ONLINE_PHONE_SPACE_FORWARD
                    && reaction.isMaid() && reaction.source() == ArchiveSource.ONLINE_PHONE_SPACE_FORWARD
                    && receipt.referenceId().equals(quote.messageId()) && receipt.replyId().equals(reaction.messageId())
                    && quote.messageId().equals(reaction.relatedMessageId()), "Client and server archive pairs differ");
            observations.put(label, Map.of("post", post, "recipient", scene.author(), "forwardReceipt", forward.join(),
                    "serverReceipt", receipt, "clientQuote", quote, "clientReply", reaction,
                    "chatReference", references.getFirst(), "chatReply", replies.getFirst()));
            ArchiveHistoryClient.close(scene.stableId());
            archiveRequested = false;
            return true;
        }

        private void checkMissingForward() throws IOException {
            if (!gap()) return;
            if (!requests.containsKey("detail")) {
                requests.put("detail", SpaceClient.detail(missingPost));
                requests.put("forward", SpaceClient.forward(missingPost, scene.author()));
                return;
            }
            if (!repliesReady()) return;
            denied("missingPostDetail", reply("detail"));
            denied("missingPostForward", reply("forward"));
            observations.put("missingPostId", missingPost);
            write(output.resolve("missing-forward-checked.json"), new MissingPost(missingPost));
            advance(Step.FORWARD_FINISH);
        }

        private void finishForward(Minecraft mc) throws IOException {
            if (!ready(sceneDir.resolve("forward-finished.json"))) return;
            require(beforeDenied.equals(ChatHistoryStorage.getMessages(scene.stableId())),
                    "A denied forward changed client private history");
            if (alice) {
                observations.put("missingPostServer", read(sceneDir.resolve("forward-denied-server.json"), JsonObject.class));
                addCheck("alice-d04-missing-post-forward-denied", List.of());
            } else {
                pass("forward");
            }
            if (Boolean.getBoolean("huhutalk.spacePrivacySettingsFixture")) advance(Step.SETTINGS);
            else afterSettings(mc);
        }

        private void afterSettings(Minecraft mc) throws IOException {
            if (SocialHomeOutingFixture.ENABLED) advance(Step.HOME_OUTING);
            else finish(mc, true);
        }

        private void checkHomeOuting(Minecraft mc) throws ReflectiveOperationException, IOException {
            if (outingSubject == null) {
                Path file = sceneDir.resolve("social-outing-subject.json");
                if (!ready(file)) return;
                outingSubject = read(file, SocialHomeOutingFixture.Subject.class);
                require(outingSubject.owner().equals(scene.owner()) && outingSubject.visitor().equals(scene.visitor())
                                && !outingSubject.stableId().equals(scene.stableId()),
                    "Life fixture did not isolate a maid for the original players");
            }
            String maidId = outingSubject.stableId();
            if (alice) {
                if (!ownerOutingTick()) return;
            } else {
                require(ChatHistoryStorage.getMessages(maidId).isEmpty(), "Bob received private life history");
                if (socialReceipt("foreign-read", maidId, SocialSettingsPayloads.Field.READ, 0, Status.UNAVAILABLE) == null
                        || socialReceipt("foreign-write", maidId, SocialSettingsPayloads.Field.PRIVATE_CHAT, 1, Status.UNAVAILABLE) == null
                        || socialReceipt("world-write", "", SocialSettingsPayloads.Field.DAILY_LIMIT, 0, Status.FORBIDDEN) == null) return;
            }
            Path postFile = sceneDir.resolve("social-life-post.json");
            if (!ready(postFile)) return;
            UUID post = read(postFile, SocialHomeOutingFixture.Delivered.class).id();
            if (lifePostDetail == null) lifePostDetail = SpaceClient.detail(post);
            if (!lifePostDetail.isDone()) return;
            var result = lifePostDetail.join();
            if (alice) {
                require(result instanceof Details details && details.view().post().id().equals(post)
                        && SocialHomeOutingFixture.SPACE_BODY.equals(details.view().post().text()),
                        "Alice could not read the autonomous life post");
                signal("social-outing-visible");
            } else {
                denied("autonomous-life-post", result);
                signal("social-outing-checked");
            }
            if (!ready(sceneDir.resolve("social-outing-server.json"))) return;
            observations.put("socialOuting", Map.of("subject", outingSubject, "settingsReceipts", socialReceipts,
                    "receivedPrivateEntries", ChatHistoryStorage.getMessages(maidId)));
            addCheck(prefix + "-social-home-outing", alice ? List.of(SocialHomeOutingFixture.SCREENSHOT) : List.of());
            finish(mc, true);
        }

        private boolean ownerOutingTick() throws ReflectiveOperationException, IOException {
            String maidId = outingSubject.stableId();
            var initial = socialReceipt("owner-maid-read", maidId, SocialSettingsPayloads.Field.READ, 0, Status.OK);
            if (initial == null) return false;
            require(initial.snapshot().effective().social() && !initial.snapshot().effective().privateChat(),
                    "Alice's real settings did not reflect the closed private scope");
            if (outingChat == null) {
                if (!settled()) return false;
                outingChat = new ChatPage(maidId, SocialHomeOutingFixture.NAME);
                PhoneOverlay.pushPage(outingChat);
            }
            if (!ready(sceneDir.resolve("social-outing-candidate.json"))) return false;
            var enabled = socialReceipt("owner-enable-private", "", SocialSettingsPayloads.Field.PRIVATE_CHAT, 1, Status.OK);
            if (enabled == null) return false;
            require(enabled.snapshot().effective().privateChat(), "Alice could not reopen her own private initiative");

            Path delivered = sceneDir.resolve("social-outing-delivered.json");
            if (!ready(delivered)) return false;
            UUID episode = read(delivered, SocialHomeOutingFixture.Delivered.class).id();
            var history = ChatHistoryStorage.getMessages(maidId);
            var invites = history.stream().filter(entry -> episode.equals(entry.outingId())).toList();
            if (invites.isEmpty()) return false;
            require(invites.size() == 1 && SocialHomeOutingFixture.PRIVATE_BODY.equals(invites.getFirst().text()),
                    "Alice did not receive exactly one private message with the server batch ID");
            if (!outingCaptured) {
                require(history.size() == 1 && !invites.getFirst().isPlayer(), "A player spoke before the maid message");
                if (page() != outingChat || !settled()) return false;
                String expected = MaidOutingClient.display(SocialHomeOutingFixture.PRIVATE_BODY);
                boolean displayed = false;
                for (Object message : list(outingChat, "messages")) {
                    if (expected.equals(invoke(message, "text"))) displayed = true;
                }
                require(displayed, "The real phone chat did not render the maid-initiated message");
                capture(SocialHomeOutingFixture.SCREENSHOT);
                outingCaptured = true;
                return false;
            }
            return true;
        }

        private Receipt socialReceipt(String name, String maidId, SocialSettingsPayloads.Field field, int value, Status status) {
            var previous = socialReceipts.get(name);
            if (previous != null) return previous;
            if (socialRequest == null) {
                socialRequest = SocialSettingsClient.request(SocialSettingsClient.Session.current(), maidId, field, value);
                return null;
            }
            if (!socialRequest.isDone()) return null;
            Receipt receipt = socialRequest.join();
            socialRequest = null;
            require(receipt.status() == status && (receipt.snapshot() != null) == (status == Status.OK),
                    "Unexpected social settings receipt for " + name + ": " + receipt.status());
            socialReceipts.put(name, receipt);
            return receipt;
        }

        private boolean loadOldPost() throws IOException {
            if (oldPost == null && ready(sceneDir.resolve("old-post.json"))) {
                oldPost = read(sceneDir.resolve("old-post.json"), Post.class);
                require(oldPost.author().equals(scene.author()) && oldPost.text().equals(OLD_TEXT) && oldPost.image() != null,
                        "Fixture supplied an unexpected first post");
            }
            return oldPost != null;
        }

        private boolean loadNewPost() throws IOException {
            if (newPost == null && ready(sceneDir.resolve("new-post.json"))) {
                newPost = read(sceneDir.resolve("new-post.json"), Post.class);
                require(newPost.author().equals(scene.author()) && newPost.text().equals(NEW_TEXT)
                                && newPost.sequence() > oldPost.sequence(),
                        "Fixture supplied an unexpected future post");
            }
            return newPost != null;
        }

        private void requireOwnerPage(String expected) {
            observations.put(step.name(), pageName());
            require(isPage(expected), step + " expected " + expected + " but found " + pageName());
        }

        private boolean ownerPolicy(MaidVisibility visibility) throws ReflectiveOperationException {
            if (!settled() || !isPage("AuthorSpacePage")) return false;
            require(scene.author().equals(field(page(), "author")), "Opened a different author space");
            String status = String.class.cast(field(page(), "policyStatus"));
            require(status.isEmpty(), "Owner policy write failed: " + status);
            return flag(page(), "sourceAware") && field(page(), "visibility") == visibility
                    && !flag(page(), "policyPending");
        }

        private boolean choosePolicy(MaidVisibilityChange change) throws ReflectiveOperationException {
            if (!flag(page(), "choosing")) {
                contentClick(midX(), pad() + 2, "open visibility menu");
                return false;
            }
            int row = List.class.cast(invoke(page(), "choices")).indexOf(change);
            require(row >= 0, "Missing author policy choice " + change);
            int y = pad() + (row + 1) * (number(page(), "controlHeight") + pad())
                    + number(page(), "explanationHeight");
            contentClick(midX(), y + 2, change.name());
            return true;
        }

        void openDiscussion(Post post) throws ReflectiveOperationException {
            Object timeline = page();
            int padding = pad();
            int top = number(timeline, "listHeaderHeight") + padding;
            for (Object row : List.class.cast(invoke(timeline, "rows"))) {
                PostView view = PostView.class.cast(invoke(row, "view"));
                if (view.post().equals(post)) {
                    var bounds = invoke(invoke(row, "actions"), "comments");
                    contentClick(padding + number(bounds, "center"), top + number(row, "actionTop") + 2, "open discussion");
                    require(isPage("SpacePostPage"), "Discussion click did not open the post page");
                    openedDetail = page();
                    invalidationsBeforeNarrow = invalidations;
                    return;
                }
                top += number(row, "height") + padding;
            }
            throw new IllegalStateException("No discussion row for " + post.id());
        }

        boolean timelineReady() throws ReflectiveOperationException {
            return settled() && Integer.class.cast(field(page(), "loadedPages")) > 0
                    && !flag(page(), "loading") && !flag(page(), "refreshing") && !flag(page(), "refresh");
        }

        PostView timelinePost(Post expected) throws ReflectiveOperationException {
            if (!timelineReady()) return null;
            for (Object entry : list(page(), "posts")) {
                PostView found = PostView.class.cast(entry);
                if (!found.post().id().equals(expected.id())) continue;
                require(found.post().equals(expected), "Timeline post differs from its publication");
                return found;
            }
            return null;
        }

        PostView detail(Post expected) throws ReflectiveOperationException {
            if (!settled() || !isPage("SpacePostPage")) return null;
            PostView view = PostView.class.cast(field(page(), "post"));
            if (view == null) return null;
            require(view.post().equals(expected), "Detail post differs from its publication");
            return view;
        }

        ResourceLocation textureId(Post post) throws ReflectiveOperationException {
            if (!isPage("SpacePostPage")) return null;
            for (var entry : map(field(page(), "cards"), "textures").entrySet()) {
                Object key = entry.getKey();
                if (post.id().equals(invoke(key, "postId")) && post.image().sha256().equals(invoke(key, "hash"))) {
                    return ResourceLocation.class.cast(invoke(entry.getValue(), "id"));
                }
            }
            return null;
        }

        private void requireWithdrawn(Minecraft mc) throws ReflectiveOperationException {
            require(isPage("SpacePostPage") && openedDetail == page() && field(page(), "post") == null
                            && field(page(), "card") == null && list(page(), "comments").isEmpty()
                            && list(page(), "commentRows").isEmpty() && number(page(), "bottomInset") == 0
                            && !flag(page(), "liking") && !flag(page(), "sending")
                            && textureId(oldPost) == null
                            && mc.getTextureManager().getTexture(originalTexture, null) == null,
                    "Bob's open page retained revoked content, controls, or the registered texture");
        }

        private void imageReadback(String label, Result result) {
            require(result instanceof ImageData, "Expected attachment bytes for " + label + ", got " + result);
            byte[] png = ImageData.class.cast(result).png();
            String digest = VoiceUploadProtocol.sha256Hex(png);
            require(oldPost.image().sha256().equals(digest) && oldPost.image().byteSize() == png.length,
                    "Attachment bytes do not match the original photo for " + label);
            observations.put(label, Map.of("post", oldPost.id(), "sha256", digest, "bytes", png.length));
        }

        void denied(String label, Result result) {
            observations.put(label, result);
            require(result instanceof Failure failure && failure.code() == ErrorCode.NOT_FOUND,
                    label + " expected NOT_FOUND, got " + result);
        }

        private Result reply(String request) { return requests.get(request).join(); }

        private boolean repliesReady() {
            return requests.values().stream().allMatch(CompletableFuture::isDone);
        }

        private boolean gap() { return System.nanoTime() - enteredAt >= REQUEST_GAP; }

        private void advance(Step next) {
            requests.clear();
            step = next;
            enteredAt = System.nanoTime();
        }

        private void capture(String name, Step next) {
            screenshot = name;
            advance(next);
        }

        void capture(String name) {
            screenshot = name;
        }

        void signal(String name) throws IOException {
            Path file = output.resolve(name + ".json");
            if (!ready(file)) write(file, Map.of("role", role, "step", step, "atMillis", System.currentTimeMillis()));
        }

        boolean peerSignal(String peer, String name) {
            return ready(output.resolveSibling(peer).resolve(name + ".json"));
        }

        private void pass(String name, String... screenshots) {
            addCheck(prefix + "-space-" + name, List.of(screenshots));
        }

        private void addCheck(String id, List<String> screenshots) {
            var files = new ArrayList<>(screenshots);
            files.forEach(file -> require(ready(output.resolve(file)), "Missing screenshot " + file));
            files.add("observations.json");
            checks.put(id, Map.of("status", "passed", "evidence", files));
        }

        private void saveScreenshot(Minecraft mc, String file) throws IOException {
            Files.createDirectories(output);
            try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                require(image != null, "Screenshot is unavailable: " + file);
                Path path = output.resolve(file);
                image.writeToFile(path);
                require(Files.size(path) > 0, "Empty screenshot " + file);
                observations.put(file, Map.of("page", pageName(), "phone", PhoneOverlay.getRenderMode().name(),
                        "width", image.getWidth(), "height", image.getHeight(), "guiScale", mc.getWindow().getGuiScale()));
            }
        }

        private void finish(Minecraft mc, boolean success) throws IOException {
            if (updates != null) updates.close();
            if (!success) {
                try {
                    saveScreenshot(mc, "failure.png");
                } catch (Exception captureFailure) {
                    observations.put("failureScreenshotError", captureFailure.toString());
                }
            }
            observations.put("lastStep", step);
            write(output.resolve("observations.json"), observations);
            write(output.resolve("acceptance.json"), Map.of("schema", 1, "profile", PROFILE,
                    "completed", success, "checks", checks));
            if (success) {
                finished = true;
                mc.stop();
            }
        }
    }


    static boolean ready(Path path) { return Files.isRegularFile(path); }
    static Object page() { return PhoneOverlay.getCurrentPage(); }
    private static String pageName() { return page() == null ? "none" : page().getClass().getSimpleName(); }
    static boolean isPage(String name) { return name.equals(pageName()); }
    static double midX() { return PhoneOverlay.getPhoneWidth() / 2.0; }
    private static int pad() throws ReflectiveOperationException { return number(page(), "pad"); }

    static boolean settled() throws ReflectiveOperationException {
        return PhoneOverlay.isFloatingScreen() && staticField(PhoneOverlay.class, "transTween") == null
                && !Boolean.TRUE.equals(staticField(PhoneOverlay.class, "launchActive"))
                && "IDLE".equals(staticField(PhoneOverlay.class, "containerAnim").toString());
    }

    static void contentClick(double x, double logicalY, String action) throws ReflectiveOperationException {
        click(x, reveal(logicalY, action), action);
    }

    static double reveal(double logicalY, String action) throws ReflectiveOperationException {
        Object current = page();
        int view = number(current, "contentViewHeight");
        int contentTop = PhoneOverlay.getStatusBarHeight() + number(current, "contentTop");
        double y = logicalY - number(current, "scrollOffset");
        if (y < 0 || y >= view) {
            double speed = Double.class.cast(invoke(current, "scrollSpeed"));
            int renderedTop = Integer.class.cast(staticField(PhoneOverlay.class, "renderedPhoneY"));
            PhoneOverlay.handleMouseScroll(PhoneOverlay.getPhoneX() + midX(), renderedTop + contentTop + 2,
                    (view / 2.0 - y) / speed);
            y = logicalY - number(current, "scrollOffset");
        }
        require(y >= 0 && y < view, "Control outside the phone viewport: " + action);
        return contentTop + y;
    }

    static void click(double x, double y, String action) {
        require(PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS),
                "Phone did not accept " + action);
        PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_RELEASE);
    }

    private static Map<?, ?> map(Object target, String name) throws ReflectiveOperationException {
        return Map.class.cast(field(target, name));
    }

    static List<?> list(Object target, String name) throws ReflectiveOperationException {
        return List.class.cast(field(target, name));
    }

    static boolean flag(Object target, String name) throws ReflectiveOperationException {
        return Boolean.class.cast(field(target, name));
    }

    static int number(Object target, String methodName) throws ReflectiveOperationException {
        return Integer.class.cast(invoke(target, methodName));
    }

    static Object field(Object target, String name) throws ReflectiveOperationException {
        return findField(target.getClass(), name).get(target);
    }

    private static Object staticField(Class<?> type, String name) throws ReflectiveOperationException {
        return findField(type, name).get(null);
    }

    // Page snapshots are read-only. Clicks and wire requests use the product entry points above.
    private static Field findField(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            for (Field field : current.getDeclaredFields()) {
                if (!field.getName().equals(name)) continue;
                field.setAccessible(true);
                return field;
            }
        }
        throw new NoSuchFieldException(type.getName() + "." + name);
    }

    static Object invoke(Object target, String name) throws ReflectiveOperationException {
        for (Class<?> current = target.getClass(); current != null; current = current.getSuperclass()) {
            for (var method : current.getDeclaredMethods()) {
                if (!method.getName().equals(name) || method.getParameterCount() != 0) continue;
                method.setAccessible(true);
                return method.invoke(target);
            }
        }
        throw new NoSuchMethodException(target.getClass().getName() + "." + name);
    }
}

