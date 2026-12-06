package com.huhutalk.debug;

import com.google.gson.JsonObject;
import com.huhutalk.api.phone.ui.PhoneTextArea;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.chat.PlayerImageMessageProtocol.ErrorCode;
import com.huhutalk.common.space.SpaceModels.PlayerVisibility;
import com.huhutalk.common.space.SpaceModels.PostView;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.debug.MaidAutoCommentFixtureServer.Receipt;
import com.huhutalk.debug.MaidAutoCommentFixtureServer.Scenario;
import com.huhutalk.debug.MaidSpacePrivacyAcceptanceDriver.Run;
import com.huhutalk.debug.MaidSpacePrivacyFixtureServer.Scene;
import com.huhutalk.network.S2CSpacePacket.Failure;
import com.huhutalk.network.S2CSpacePacket.Published;
import com.huhutalk.network.S2CSpacePacket.Result;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.PhoneTextCaptureScreen;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static com.huhutalk.debug.MaidSpacePrivacyAcceptanceDriver.*;
import static com.huhutalk.debug.MaidSpacePrivacyFixtureServer.read;
import static com.huhutalk.debug.MaidSpacePrivacyFixtureServer.require;

final class MaidAutoCommentAcceptance {
    private static void editorClick(String part, String action) throws ReflectiveOperationException {
        Object box = invoke(invoke(page(), "editorLayout"), part);
        contentClick(number(box, "x") + number(box, "width") / 2.0,
                number(box, "y") + number(box, "height") / 2.0, action);
    }

    private enum Step {
        START, COMPOSE, EDIT, SUBMIT, OWNER_DISCUSSION, WAIT_BOB, OPEN, READ, CLOSE_DISCUSSION, PRIVATE_REPLY,
        REPLAY, REPLAY_REPLY, WAIT_REPLAY, FINAL
    }

    private final Run run;
    private final Scene scene;
    private final List<String> screenshots = new ArrayList<>();
    private final Map<Scenario, SpaceClient.Draft> drafts = new EnumMap<>(Scenario.class);
    private final Map<Scenario, Receipt> receipts = new EnumMap<>(Scenario.class);
    private Step step = Step.START;
    private Scenario scenario = Scenario.COMMENT;
    private long lastPublishAt;
    private CompletableFuture<Result> pending;
    private CompletableFuture<Result> privateComments;
    private boolean replay;

    MaidAutoCommentAcceptance(Run run, Scene scene) {
        this.run = run;
        this.scene = scene;
    }

    List<String> screenshots() { return List.copyOf(screenshots); }

    boolean tick(Minecraft mc) throws Exception {
        run.observations.put("automaticStep", step + "/" + scenario);
        if (!settled()) return false;
        switch (step) {
            case START -> {
                var file = run.sceneDir.resolve("auto-ready.json");
                if (!ready(file)) return false;
                run.observations.put("automaticModel", read(file, JsonObject.class));
                PhoneOverlay.switchTab(PhoneOverlay.Tab.FEED);
                step = run.alice ? Step.COMPOSE : Step.OPEN;
            }
            case COMPOSE -> {
                require(isPage("FeedPage"), "Expected the phone feed before composing " + scenario);
                int half = number(page(), "headerButtonWidth");
                contentClick(2 * number(page(), "pad") + 1.5 * half,
                        number(page(), "composeTop") + number(page(), "controlHeight") / 2.0,
                        "compose automatic comment fixture post");
                step = Step.EDIT;
            }
            case EDIT -> {
                require(isPage("ComposePostPage") && field(page(), "visibility") == PlayerVisibility.PUBLIC,
                        "Expected a new phone draft with public visibility");
                editorClick("body", "edit the fixture post");
                require(mc.screen instanceof PhoneTextCaptureScreen, "Phone post editor did not accept text input");
                var input = mc.screen;
                for (char ch : scenario.body.toCharArray()) require(input.charTyped(ch, 0), "Phone rejected fixture text");
                require(input.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0) && mc.screen == null
                                && PhoneTextArea.class.cast(field(page(), "body")).value().equals(scenario.body),
                        "Fixture text was not committed to the phone draft");
                if (scenario == Scenario.PRIVATE) {
                    editorClick("visibility", "set private post visibility");
                }
                capture(scenario.file() + "-compose.png");
                step = Step.SUBMIT;
            }
            case SUBMIT -> {
                Object composer = page();
                require(isPage("ComposePostPage") && field(composer, "visibility") == scenario.visibility,
                        "Composer visibility did not match " + scenario);
                click(PhoneOverlay.getPhoneWidth() - number(composer, "pad"),
                        PhoneOverlay.getStatusBarHeight() + number(composer, "contentTop") / 2.0,
                        "publish the fixture post");
                require(flag(composer, "publishing"), "Phone editor did not send the publication");
                var draft = SpaceClient.Draft.class.cast(invoke(field(composer, "attempt"), "draft"));
                drafts.put(scenario, draft);
                lastPublishAt = System.nanoTime();
                run.observations.put(scenario.file() + "-draft", field(draft, "id"));
                step = Step.OWNER_DISCUSSION;
            }
            case OWNER_DISCUSSION -> {
                if (isPage("ComposePostPage")) {
                    require(flag(page(), "publishing"), "Publication failed: " + field(page(), "status"));
                    return false;
                }
                Receipt receipt = receipt();
                if (receipt == null) return false;
                require(receipt.requestId().equals(UUID.class.cast(field(drafts.get(scenario), "id"))),
                        "Saved publication did not match Alice's editor draft");
                if (!isPage("FeedPage") || run.timelinePost(receipt.post()) == null) return false;
                if (scenario == Scenario.PRIVATE) {
                    run.openDiscussion(receipt.post());
                    step = Step.READ;
                } else {
                    step = Step.WAIT_BOB;
                }
            }
            case WAIT_BOB -> {
                if (!run.peerSignal("bob", scenario.file() + "-read")) return false;
                next(Step.COMPOSE);
            }
            case OPEN -> {
                Receipt receipt = receipt();
                if (receipt == null || !isPage("FeedPage") || !run.timelineReady()) return false;
                var post = receipt.post();
                if (scenario == Scenario.PRIVATE) {
                    require(run.timelinePost(post) == null, "Bob's phone feed exposed Alice's private post");
                    pending = SpaceClient.detail(post.id());
                    privateComments = SpaceClient.comments(post.id(), 0, 12);
                    step = Step.PRIVATE_REPLY;
                } else if (run.timelinePost(post) != null) {
                    run.openDiscussion(post);
                    step = Step.READ;
                }
            }
            case READ -> {
                var receipt = receipts.get(scenario);
                PostView view = run.detail(receipt.post());
                if (view == null || field(page(), "card") == null || flag(page(), "readComments")
                        || flag(page(), "loadingComments") || flag(page(), "loadingDetail")) return false;
                var comments = List.copyOf(list(page(), "comments"));
                require(view.commentCount() == receipt.comments().size() && comments.equals(receipt.comments())
                                && Long.valueOf(0).equals(field(page(), "nextCursor")),
                        "Phone discussion disagreed with persisted " + scenario + " receipt: " + comments);
                int top = number(page(), "discussionTop");
                if (!comments.isEmpty()) {
                    top += number(page(), "controlHeight") + number(page(), "pad") + number(page(), "topBarLineHeight");
                }
                reveal(top + 2, "show the discussion");
                String evidence = scenario.file() + (replay ? "-replay" : "") + "-discussion";
                run.observations.put(evidence, Map.of("reader", run.alice ? scene.owner() : scene.visitor(),
                        "post", view, "comments", comments));
                capture(evidence + ".png");
                step = Step.CLOSE_DISCUSSION;
            }
            case CLOSE_DISCUSSION -> {
                PhoneOverlay.popPage();
                if (run.alice) {
                    step = Step.WAIT_BOB;
                } else if (!replay) {
                    run.signal(scenario.file() + "-read");
                    next(Step.OPEN);
                } else if (scenario == Scenario.SKIP) {
                    run.signal("auto-readback");
                    step = Step.FINAL;
                } else {
                    next(Step.OPEN);
                }
            }
            case PRIVATE_REPLY -> {
                if (!pending.isDone() || !privateComments.isDone()) return false;
                require(denied(pending.join()) && denied(privateComments.join()),
                        "Bob's network reads of the private post should both return NOT_FOUND");
                run.observations.put("automaticPrivateDenial", Map.of("reader", scene.visitor(),
                        "postId", receipts.get(scenario).post().id(), "detail", pending.join(),
                        "comments", privateComments.join(), "presentInFeed", false));
                run.signal(scenario.file() + "-read");
                step = Step.WAIT_REPLAY;
            }
            case REPLAY -> {
                if (System.nanoTime() - lastPublishAt < Duration.ofMillis(400).toNanos()) return false;
                var receipt = receipts.get(scenario);
                pending = SpaceClient.publish(drafts.get(scenario), scenario.visibility, scenario.body, null);
                lastPublishAt = System.nanoTime();
                run.observations.put(scenario.file() + "-replay-request", receipt.requestId());
                step = Step.REPLAY_REPLY;
            }
            case REPLAY_REPLY -> {
                if (!pending.isDone()) return false;
                Result result = pending.join();
                require(result instanceof Published published && published.post().equals(receipts.get(scenario).post()),
                        "Replay did not return the original publication: " + result);
                run.observations.put(scenario.file() + "-replay-published", result);
                if (scenario == Scenario.COMMENT) {
                    scenario = Scenario.SKIP;
                    step = Step.REPLAY;
                } else {
                    run.signal("auto-replayed");
                    step = Step.FINAL;
                }
            }
            case WAIT_REPLAY -> {
                if (!ready(run.sceneDir.resolve("auto-replay-verified.json"))) return false;
                replay = true;
                scenario = Scenario.COMMENT;
                step = Step.OPEN;
            }
            case FINAL -> {
                var file = run.sceneDir.resolve("auto-final.json");
                if (!ready(file)) return false;
                run.observations.put("automaticServerProof", read(file, JsonObject.class));
                return true;
            }
        }
        return false;
    }

    private Receipt receipt() throws IOException {
        if (receipts.containsKey(scenario)) return receipts.get(scenario);
        var file = run.sceneDir.resolve(scenario.file() + ".json");
        if (!ready(file)) return null;
        var receipt = read(file, Receipt.class);
        require(receipt.post().author().equals(SpaceSubject.player(scene.owner()))
                        && receipt.post().text().equals(scenario.body)
                        && receipt.post().playerVisibility() == scenario.visibility,
                "Unexpected server receipt for " + scenario);
        receipts.put(scenario, receipt);
        run.observations.put(scenario.file() + "-receipt", receipt);
        return receipt;
    }

    private void next(Step nextScenario) {
        if (scenario == Scenario.PRIVATE) {
            scenario = Scenario.COMMENT;
            step = Step.REPLAY;
        } else {
            scenario = scenario == Scenario.COMMENT ? Scenario.SKIP : Scenario.PRIVATE;
            step = nextScenario;
        }
    }

    private static boolean denied(Result result) {
        return result instanceof Failure failure && failure.code() == ErrorCode.NOT_FOUND;
    }

    private void capture(String file) {
        screenshots.add(file);
        run.capture(file);
    }
}
