package com.huhutalk.debug;

import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.space.SpaceModels.ParticipationMode;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.space.SpaceService.AutomaticSource;
import com.huhutalk.core.space.SpaceService.SourceStatus;
import com.huhutalk.network.SocialSettingsPayloads.SourceReceipt;
import com.huhutalk.network.SocialSettingsPayloads.SourceRequest;
import com.huhutalk.network.SpaceInteractionTimingPayloads;
import com.huhutalk.network.SpaceParticipationPayloads;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.MaidInfoPage;
import com.huhutalk.api.phone.ui.PhonePage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;

import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.*;

final class GroupPhoneSpaceModelSourceScenario implements AutoCloseable {
    static final String CHECK = "s03-space-model-source";
    static final List<String> SHOTS = List.of("s03-source-configured", "s03-source-disabled", "s03-source-missing");
    private static final int WINDOW = 5;
    private enum Step { OPEN, OPEN_SETTINGS, AVAILABLE, PEER, CONFIGURE, PUBLISH, WAIT, UNAVAILABLE, REOPEN_SETTINGS, UNAVAILABLE_PUBLISH,
        UNAVAILABLE_WAIT, RESTORE, DONE }

    private final GroupPhoneSpaceParticipationFixtureServer fixture;
    private final String maid;
    private final String name;
    private final String model;
    private final String body = "S03 source " + UUID.randomUUID();
    private final ConcurrentLinkedQueue<SourceReceipt> receipts = new ConcurrentLinkedQueue<>();
    private Step step = Step.OPEN;
    private DiamondCoopLocalPlayer peer;
    private SourceRequest peerRequest;
    private SourceRequest wrongDimension;
    private SourceReceipt denied;
    private SourceReceipt wrongDimensionReceipt;
    private MaidInfoPage info;
    private PhonePage page;
    private CompletableFuture<?> pending;
    private CompletableFuture<?> publication;
    private SpaceParticipationPayloads.Result previousMode;
    private SpaceInteractionTimingPayloads.Result previousTiming;
    private AutomaticSource available;
    private boolean sourceRemoved;
    private Post post;
    private long windowUntil;
    private List<GroupPhoneSpaceParticipationFixtureServer.Call> calls;
    private List<SocialPolicyStore.Request> requests;

    GroupPhoneSpaceModelSourceScenario(GroupPhoneSpaceParticipationFixtureServer fixture) {
        this.fixture = fixture;
        var selected = fixture.firstMaid();
        maid = MaidStableIdHelper.getOrCreateStableId(selected);
        name = selected.getName().getString();
        model = "d02-" + maid;
    }

    boolean tick(Minecraft mc) throws ReflectiveOperationException, java.io.IOException {
        var server = mc.getSingleplayerServer();
        switch (step) {
            case OPEN -> {
                baseline();
                info = new MaidInfoPage(maid, name);
                PhoneOverlay.pushPage(info);
                peer = new DiamondCoopLocalPlayer(server, "S03SourcePeer", packet -> {
                    if (packet instanceof SourceReceipt receipt) receipts.add(receipt);
                });
                step = Step.OPEN_SETTINGS;
            }
            case OPEN_SETTINGS -> {
                if (!openSettings()) return false;
                step = Step.AVAILABLE;
            }
            case AVAILABLE -> {
                available = source();
                if (available == null) return false;
                require(available.equals(new AutomaticSource(SourceStatus.AVAILABLE, model, model)),
                        "S03 owner source mismatch: " + available);
                unchanged();
                captureSource(0, available, "source_configured", model, model);
                step = Step.PEER;
            }
            case PEER -> {
                if (peerRequest == null) {
                    var joined = peer.joinedPlayer();
                    if (joined == null || !peer.hasPlayChannel(SourceRequest.TYPE.id())) return false;
                    require(!joined.getUUID().equals(mc.player.getUUID()), "S03 peer is the owner");
                    peerRequest = new SourceRequest(UUID.randomUUID(), joined.level().dimension().location(), maid);
                    var other = joined.level().dimension().equals(net.minecraft.world.level.Level.NETHER)
                            ? net.minecraft.world.level.Level.OVERWORLD : net.minecraft.world.level.Level.NETHER;
                    wrongDimension = new SourceRequest(UUID.randomUUID(), other.location(), maid);
                    peer.sendPayload(peerRequest);
                    peer.sendPayload(wrongDimension);
                }
                for (SourceReceipt receipt; (receipt = receipts.poll()) != null;) {
                    require(receipt.source().equals(AutomaticSource.unavailable(SourceStatus.MAID_UNAVAILABLE)),
                            "S03 peer learned source details: " + receipt);
                    if (receipt.request().equals(peerRequest)) denied = receipt;
                    else {
                        require(receipt.request().equals(wrongDimension), "S03 peer receipt association mismatch");
                        wrongDimensionReceipt = receipt;
                    }
                }
                if (denied == null || wrongDimensionReceipt == null) return false;
                unchanged();
                pending = mode(SpaceParticipationPayloads.Action.READ, ParticipationMode.OFF, List.of())
                        .thenCompose(result -> {
                            previousMode = result;
                            return timing(false, 0, 0);
                        }).thenCompose(result -> {
                            previousTiming = result;
                            return timing(true, WINDOW, result.intervalSeconds());
                        }).thenCompose(result -> {
                            require(result.firstSeconds() == WINDOW, "S03 window did not save");
                            return mode(SpaceParticipationPayloads.Action.SAVE, ParticipationMode.SELECTED, List.of(maid));
                        }).thenAccept(result -> require(result.settings().mode() == ParticipationMode.SELECTED
                                && result.settings().selected().equals(List.of(maid)), "S03 selected mode did not save"));
                step = Step.CONFIGURE;
            }
            case CONFIGURE -> {
                if (!pending.isDone()) return false;
                pending.join();
                fixture.armSource(body);
                publication = SpaceClient.publish(SpaceClient.newDraft(), body, null);
                step = Step.PUBLISH;
            }
            case PUBLISH -> {
                if (!publication.isDone()) return false;
                post = published();
                step = Step.WAIT;
            }
            case WAIT -> {
                var disk = fixture.read(post);
                if (disk.comments().isEmpty()) return false;
                var observed = fixture.calls().stream().filter(call -> body.equals(call.body())).toList();
                var charged = fixture.requests().stream().filter(request -> !requests.contains(request)
                        && request.stage() == SocialPolicyStore.Stage.SPACE_COMMENT).toList();
                if (charged.stream().noneMatch(request -> new SocialPolicyStore.Usage(15).equals(request.usage()))) return false;
                require(observed.size() == 1 && observed.getFirst().maid().equals(maid)
                        && observed.getFirst().model().equals(available.model())
                        && disk.comments().size() == 1
                        && disk.comments().getFirst().author().id().equals(maid)
                        && disk.comments().getFirst().text().equals(GroupPhoneSpaceParticipationFixtureServer.response(maid))
                        && charged.size() == 1 && charged.getFirst().scope().maidId().equals(maid),
                        "S03 selected publication did not match the displayed source");
                write("s03-source-routing.json", Map.of("post", post, "http", observed, "usage", charged,
                        "peer", denied, "wrongDimension", wrongDimensionReceipt));
                pending = server.submit(() -> fixture.disableSource(model));
                step = Step.UNAVAILABLE;
            }
            case UNAVAILABLE -> {
                if (!pending.isDone() || !phoneInteractive()) return false;
                pending.join();
                baseline();
                require(PhoneOverlay.getCurrentPage() == page, "S03 owner settings page closed before return");
                PhoneOverlay.popPage();
                page = null;
                step = Step.REOPEN_SETTINGS;
            }
            case REOPEN_SETTINGS -> {
                if (!openSettings()) return false;
                step = Step.UNAVAILABLE_PUBLISH;
            }
            case UNAVAILABLE_PUBLISH -> {
                var unavailable = source();
                if (unavailable == null) return false;
                var status = sourceRemoved ? SourceStatus.SITE_MISSING : SourceStatus.SITE_DISABLED;
                require(unavailable.equals(AutomaticSource.unavailable(status)),
                        "S03 expected " + status + " but received " + unavailable);
                unchanged();
                captureSource(sourceRemoved ? 2 : 1, unavailable,
                        sourceRemoved ? "source_site_missing" : "source_site_disabled");
                publication = SpaceClient.publish(SpaceClient.newDraft(), body + (sourceRemoved ? " missing" : " disabled"), null);
                post = null;
                step = Step.UNAVAILABLE_WAIT;
            }
            case UNAVAILABLE_WAIT -> {
                if (!publication.isDone()) return false;
                if (post == null) {
                    post = published();
                    windowUntil = System.nanoTime() + java.time.Duration.ofSeconds(WINDOW + 2).toNanos();
                }
                unchanged();
                var disk = fixture.read(post);
                require(disk.comments().isEmpty(), "S03 unavailable site wrote comments");
                if (System.nanoTime() < windowUntil) return false;
                write(sourceRemoved ? "s03-source-missing-window.json" : "s03-source-disabled-window.json", Map.of("post", post, "windowSeconds", WINDOW,
                        "httpDelta", 0, "usageDelta", 0, "comments", disk.comments()));
                if (!sourceRemoved) {
                    pending = server.submit(fixture::removeSource);
                    sourceRemoved = true;
                    step = Step.UNAVAILABLE;
                    return false;
                }
                pending = mode(SpaceParticipationPayloads.Action.SAVE, previousMode.settings().mode(),
                        previousMode.settings().selected()).thenCompose(result -> {
                            require(result.settings().equals(previousMode.settings()), "S03 mode restoration failed");
                            return timing(true, previousTiming.firstSeconds(), previousTiming.intervalSeconds());
                        }).thenCompose(result -> {
                            require(result.firstSeconds() == previousTiming.firstSeconds()
                                    && result.intervalSeconds() == previousTiming.intervalSeconds(),
                                    "S03 timing restoration failed");
                            return server.submit(fixture::restoreSource);
                        });
                step = Step.RESTORE;
            }
            case RESTORE -> {
                if (!pending.isDone()) return false;
                pending.join();
                step = Step.DONE;
                return true;
            }
            case DONE -> { return true; }
        }
        return false;
    }

    private static boolean phoneInteractive() {
        return PhoneOverlay.isOperatingPhone() && !PhoneOverlay.hasActiveAnimation();
    }

    private boolean openSettings() throws ReflectiveOperationException {
        if (!phoneInteractive()) return false;
        require(PhoneOverlay.getCurrentPage() == info && maid.equals(info.getStableId()),
                "S03 original maid info page is not current");
        var layout = method(info.getClass(), "layout").invoke(info);
        int top = field(layout, "cardY", int[].class)[7];
        method(PhonePage.class, "setScrollOffset", int.class).invoke(info, Math.max(0, top - 24));
        int y = Integer.class.cast(method(PhonePage.class, "scrollY", int.class).invoke(info, top));
        int height = Integer.class.cast(method(MaidInfoPage.class, "cardH").invoke(null));
        int visibleTop = Math.max(0, y);
        int visibleBottom = Math.min(layout(info, "contentViewHeight"), y + height);
        require(visibleTop < visibleBottom, "S03 social settings card is outside the viewport");
        clickContent(info, width() / 2, visibleTop + (visibleBottom - visibleTop) / 2);
        return true;
    }

    private AutomaticSource source() throws ReflectiveOperationException {
        if (!phoneInteractive()) return null;
        var current = PhoneOverlay.getCurrentPage();
        if (!(current instanceof PhonePage settings)
                || !settings.getClass().getSimpleName().equals("SocialSettingsPage")
                || !maid.equals(field(settings, "maidId", String.class))) {
            throw new IllegalStateException("S03 maid info did not open social settings for the selected maid");
        }
        require(page == null || page == settings, "S03 owner settings page changed");
        page = settings;
        return field(page, "automaticSource", AutomaticSource.class);
    }

    private void captureSource(int index, AutomaticSource source, String key, Object... args)
            throws ReflectiveOperationException {
        var label = (String) method(page.getClass(), "sourceLabel").invoke(page);
        require(label.equals(I18n.get("gui.huhutalk.social." + key, args)), "S03 source label mismatch: " + label);
        var rows = (List<?>) method(page.getClass(), "layout").invoke(page);
        int pad = layout(page, "pad");
        var font = Font.class.cast(method(PhonePage.class, "font").invoke(page));
        float scale = Float.class.cast(method(PhonePage.class, "topBarTextScale").invoke(page));
        int wrapWidth = Math.max(1, (int) ((layout(page, "width") - 4 * pad) / scale));
        var expected = font.split(Component.literal(label), wrapWidth).stream()
                .map(GroupPhoneSpaceModelSourceScenario::visibleText).toList();
        Object sourceRow = null;
        for (var row : rows) {
            var lines = field(row, "lines", List.class);
            if (lines.size() != expected.size()) continue;
            boolean matches = true;
            for (int i = 0; i < lines.size(); i++) {
                var line = FormattedCharSequence.class.cast(lines.get(i));
                if (!visibleText(line).equals(expected.get(i))) {
                    matches = false;
                    break;
                }
            }
            if (matches) {
                require(sourceRow == null, "S03 source label appears in multiple layout rows");
                sourceRow = row;
            }
        }
        require(sourceRow != null, "S03 source label is missing from the page layout");
        int top = field(sourceRow, "top", Integer.class);
        int height = field(sourceRow, "height", Integer.class);
        int viewport = layout(page, "contentViewHeight");
        int inset = Math.min(24, Math.max(0, viewport - height));
        method(PhonePage.class, "setScrollOffset", int.class).invoke(page, Math.max(0, top - inset));
        int visibleTop = Integer.class.cast(method(PhonePage.class, "scrollY", int.class).invoke(page, top));
        require(visibleTop >= 0 && visibleTop + height <= viewport,
                "S03 source row is clipped by the settings viewport");
        capture(page, SHOTS.get(index), Map.of("maid", maid, "source", source, "label", label,
                "httpCount", calls.size(), "policyCount", requests.size()));
    }

    private static String visibleText(FormattedCharSequence line) {
        var text = new StringBuilder();
        line.accept((index, style, codePoint) -> {
            text.appendCodePoint(codePoint);
            return true;
        });
        return text.toString();
    }

    private Post published() {
        require(publication.join() instanceof com.huhutalk.network.S2CSpacePacket.Published,
                "S03 publication failed: " + publication.join());
        return ((com.huhutalk.network.S2CSpacePacket.Published) publication.join()).post();
    }

    private void baseline() throws java.io.IOException {
        calls = fixture.calls();
        requests = fixture.requests();
    }

    private void unchanged() throws java.io.IOException {
        require(calls.equals(fixture.calls()) && requests.equals(fixture.requests()),
                "S03 read or unavailable publication changed model calls or policy accounting");
    }

    private static CompletableFuture<SpaceParticipationPayloads.Result> mode(
            SpaceParticipationPayloads.Action action, ParticipationMode mode, List<String> selected) {
        return SpaceClient.participation(action, mode, selected).thenApply(result -> {
            require(result.status() == SpaceParticipationPayloads.Status.OK, "S03 participation: " + result);
            return result;
        });
    }

    private static CompletableFuture<SpaceInteractionTimingPayloads.Result> timing(boolean save, int first, int interval) {
        return SpaceClient.interactionTiming(save, first, interval).thenApply(result -> {
            require(result.status() == SpaceInteractionTimingPayloads.Status.OK, "S03 timing: " + result);
            return result;
        });
    }

    @Override public void close() {
        if (peer != null) peer.close();
    }
}
