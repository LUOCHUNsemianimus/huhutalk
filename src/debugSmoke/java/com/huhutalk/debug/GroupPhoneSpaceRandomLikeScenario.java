package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.space.SpaceModels.ParticipationMode;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.network.SpaceLikeSettingsPayloads;
import com.huhutalk.network.SpaceParticipationPayloads;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.MainPage;
import com.huhutalk.phone.pages.SettingsAppPage;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.*;

final class GroupPhoneSpaceRandomLikeScenario {
    static final String CHECK = "d03-random-like-tick";
    static final List<String> SHOTS = List.of("d03-disabled", "d03-zero", "d03-selected-scope", "d03-all-tick");

    private static final int DELAY = 5;
    private enum Phase { ISOLATE, DESKTOP, SETTINGS, AUTONOMOUS, PARTICIPATION, EDIT, SAVED, BACK,
        REOPEN, READBACK, PUBLISHED, OBSERVE, REPLAY, FINAL_READ, DONE }
    private record Trial(boolean enabled, int probability, int scope) {}
    private static final List<Trial> TRIALS = List.of(
            new Trial(false, 100, SpaceLikeSettingsPayloads.ALL),
            new Trial(true, 0, SpaceLikeSettingsPayloads.ALL),
            new Trial(true, 100, SpaceLikeSettingsPayloads.SELECTED),
            new Trial(true, 100, SpaceLikeSettingsPayloads.ALL));

    private final GroupPhoneSpaceParticipationFixtureServer fixture;
    private final List<GroupPhoneSpaceParticipationFixtureServer.Receipt> commented;
    private final List<EntityMaid> maids;
    private final List<Post> negatives = new ArrayList<>();
    private final List<GroupPhoneSpaceParticipationFixtureServer.Receipt> observations = new ArrayList<>();
    private final int modelCalls;
    private Phase phase = Phase.ISOLATE;
    private int index;
    private boolean reopening;
    private String excluded;
    private Set<String> eligible;
    private CompletableFuture<SpaceParticipationPayloads.Result> off;
    private CompletableFuture<String> exclusion;
    private CompletableFuture<S2CSpacePacket.Result> publication;
    private CompletableFuture<GroupPhoneSpaceParticipationFixtureServer.Receipt> disk;
    private CompletableFuture<List<GroupPhoneSpaceParticipationFixtureServer.Receipt>> finalRead;
    private SpaceClient.Draft draft;
    private String body;
    private Post post;
    private long due;
    private long settledAt;
    private long gameTickAtSettlement;

    GroupPhoneSpaceRandomLikeScenario(GroupPhoneSpaceParticipationFixtureServer fixture,
            List<GroupPhoneSpaceParticipationFixtureServer.Receipt> commented, List<EntityMaid> maids) {
        this.fixture = fixture;
        this.commented = commented;
        this.maids = maids;
        modelCalls = fixture.calls().size();
    }

    boolean tick(Minecraft mc) throws ReflectiveOperationException {
        require(fixture.calls().size() == modelCalls, "D03 caused a model request");
        var current = PhoneOverlay.getCurrentPage();
        var page = current instanceof PhonePage phone ? phone : null;
        var trial = TRIALS.get(index);
        var server = mc.getSingleplayerServer();
        switch (phase) {
            case ISOLATE -> {
                if (off == null) {
                    off = SpaceClient.participation(SpaceParticipationPayloads.Action.SAVE, ParticipationMode.OFF, List.of());
                    exclusion = server.submit(() -> fixture.excludeLast(maids));
                    return false;
                }
                if (!off.isDone() || !exclusion.isDone()) return false;
                var saved = off.join();
                require(saved.status() == SpaceParticipationPayloads.Status.OK
                                && saved.owner().equals(mc.player.getUUID()) && saved.settings().mode() == ParticipationMode.OFF,
                        "D03 could not isolate automatic comments");
                excluded = exclusion.join();
                var ids = new HashSet<>(fixture.ids());
                require(ids.remove(excluded), "D03 excluded maid missing from D02");
                eligible = Set.copyOf(ids);
                require(commented.size() == 2, "D03 needs the two completed D02 publications");
                for (var receipt : commented) {
                    require(receipt.likes().equals(receipt.plan()), "Comment did not add one like per maid: " + receipt);
                }
                phase = Phase.DESKTOP;
            }
            case DESKTOP -> {
                if (!(current instanceof MainPage)) {
                    back();
                    return false;
                }
                var slot = MainPage.desktopSlots().stream().filter(s -> MainPage.KEY_SETTINGS.equals(s.key))
                        .findFirst().orElseThrow();
                var icon = MainPage.appIconCenterScreen(slot.slot);
                clickLocal(icon[0] - PhoneOverlay.getPhoneX(), icon[1] - PhoneOverlay.getPhoneY());
                phase = Phase.SETTINGS;
            }
            case SETTINGS, AUTONOMOUS -> {
                require(current instanceof SettingsAppPage, "D03 settings navigation failed");
                boolean desktop = phase == Phase.SETTINGS;
                GroupPhoneSpaceParticipationScenario.settingsRow(page, mc.font, desktop ? 1 : 0, desktop ? 0 : 1);
                phase = desktop ? Phase.AUTONOMOUS : Phase.PARTICIPATION;
            }
            case PARTICIPATION, REOPEN -> {
                require(current != null && current.getClass().getSimpleName().equals("SpaceParticipationSettingsPage"),
                        "D03 participation page missing");
                var rows = rows(page);
                var row = rows.get(rows.size() - 2);
                int center = layout(row, "top") + layout(row, "height") / 2;
                if (GroupPhoneSpaceTimingScenario.clickVisible(page, width() / 2, center)) {
                    phase = reopening ? Phase.READBACK : Phase.EDIT;
                }
            }
            default -> {
                require(current != null && current.getClass().getSimpleName().equals("SpaceLikeSettingsPage"),
                        "D03 random like page missing at " + phase);
                if (!field(page, "loaded", Boolean.class) || field(page, "pending", Object.class) != null) return false;
                switch (phase) {
                    case EDIT -> {
                        if (field(page, "enabled", Boolean.class) != trial.enabled()) {
                            click(page, 1);
                        } else if (field(page, "scope", Integer.class) != trial.scope()) {
                            click(page, 2);
                        } else if (field(page, "probability", Integer.class) != trial.probability()) {
                            adjust(page, "probability", trial.probability(), 4);
                        } else if (field(page, "delay", Integer.class) != DELAY) {
                            adjust(page, "delay", DELAY, 7);
                        } else if (click(page, rows(page).size() - 1)) {
                            phase = Phase.SAVED;
                        }
                    }
                    case SAVED -> {
                        require("saved".equals(field(page, "message", String.class)), "D03 settings did not save");
                        phase = Phase.BACK;
                    }
                    case BACK -> {
                        back();
                        reopening = true;
                        phase = Phase.REOPEN;
                    }
                    case READBACK -> {
                        require(field(page, "enabled", Boolean.class) == trial.enabled()
                                        && field(page, "probability", Integer.class) == trial.probability()
                                        && field(page, "scope", Integer.class) == trial.scope() && field(page, "delay", Integer.class) == DELAY,
                                "D03 settings did not survive reopening: " + trial);
                        String help = PhoneText.tr("gui.huhutalk.space.random_like.help");
                        String chance = PhoneText.tr("gui.huhutalk.space.random_like.probability", trial.probability());
                        require(help.contains("0%") && !help.contains("0%%") && !help.contains("Format error")
                                        && chance.contains(trial.probability() + "%") && !chance.contains("Format error"),
                                "D03 phone text did not format: " + help + " / " + chance);
                        observations.clear();
                        draft = SpaceClient.newDraft();
                        body = "D03 " + SHOTS.get(index) + " " + UUID.randomUUID();
                        publication = SpaceClient.publish(draft, body, null);
                        phase = Phase.PUBLISHED;
                    }
                    case PUBLISHED -> {
                        if (!publication.isDone()) return false;
                        post = published();
                        require(post.author().id().equals(mc.player.getUUID().toString()) && post.text().equals(body),
                                "D03 publication does not match the owner or body");
                        phase = Phase.OBSERVE;
                    }
                    case OBSERVE -> {
                        if (disk == null) {
                            disk = server.submit(() -> fixture.read(post));
                            return false;
                        }
                        if (!disk.isDone()) return false;
                        var receipt = disk.join();
                        disk = null;
                        verifyNoComments(receipt);
                        if (index < TRIALS.size() - 1) {
                            verifyLikes(receipt, Set.of());
                            negatives.add(post);
                            captureTrial(page, trial, List.of(receipt));
                            index++;
                            reopening = false;
                            phase = Phase.EDIT;
                        } else if (due == 0) {
                            require(receipt.likePlan().keySet().equals(eligible) && receipt.likes().isEmpty(),
                                    "D03 initial plan contains an ineligible maid or wrote early: " + receipt);
                            due = receipt.likePlan().values().iterator().next();
                            require(receipt.observedAt() < due && due >= post.createdAtMillis() + DELAY * 1000L
                                            && receipt.likePlan().values().stream().allMatch(time -> time == due),
                                    "D03 due time differs from the configured seconds: " + receipt);
                            observations.add(receipt);
                        } else if (receipt.likes().isEmpty()) {
                            require(receipt.likePlan().equals(observations.getFirst().likePlan()),
                                    "D03 lost the scheduled likes before writing them");
                        } else {
                            require(receipt.observedAt() >= due, "D03 wrote a like before its due time");
                            verifyLikes(receipt, eligible);
                            observations.add(receipt);
                            settledAt = receipt.observedAt();
                            gameTickAtSettlement = server.getTickCount();
                            publication = SpaceClient.publish(draft, body, null);
                            phase = Phase.REPLAY;
                        }
                    }
                    case REPLAY -> {
                        if (!publication.isDone()) return false;
                        require(published().equals(post), "D03 replay did not return the original post");
                        phase = Phase.FINAL_READ;
                    }
                    case FINAL_READ -> {
                        if (server.getTickCount() < gameTickAtSettlement + 20) return false;
                        if (finalRead == null) {
                            finalRead = server.submit(() -> {
                                var receipts = new ArrayList<GroupPhoneSpaceParticipationFixtureServer.Receipt>();
                                for (var negative : negatives) receipts.add(fixture.read(negative));
                                receipts.add(fixture.read(post));
                                for (var previous : commented) receipts.add(fixture.read(previous.post()));
                                return receipts;
                            });
                            return false;
                        }
                        if (!finalRead.isDone()) return false;
                        var receipts = finalRead.join();
                        for (int i = 0; i < negatives.size(); i++) {
                            verifyNoComments(receipts.get(i));
                            verifyLikes(receipts.get(i), Set.of());
                        }
                        var success = receipts.get(negatives.size());
                        verifyNoComments(success);
                        verifyLikes(success, eligible);
                        for (int i = 0; i < commented.size(); i++) {
                            var previous = commented.get(i);
                            var reopened = receipts.get(negatives.size() + 1 + i);
                            verifyLikes(reopened, previous.plan());
                            require(reopened.comments().equals(previous.comments()), "D03 changed a D02 comment");
                        }
                        observations.addAll(receipts);
                        captureTrial(page, trial, observations);
                        phase = Phase.DONE;
                    }
                    case DONE -> { return true; }
                    default -> throw new IllegalStateException(phase.name());
                }
            }
        }
        return false;
    }

    private Post published() {
        var result = publication.join();
        require(result instanceof S2CSpacePacket.Published, "D03 publish failed: " + result);
        return S2CSpacePacket.Published.class.cast(result).post();
    }

    private void captureTrial(PhonePage page, Trial trial, List<GroupPhoneSpaceParticipationFixtureServer.Receipt> receipts) {
        capture(page, SHOTS.get(index), Map.of("settings", trial, "delaySeconds", DELAY, "postId", post.id(),
                "excluded", excluded, "modelCallsBefore", modelCalls, "modelCallsAfter", fixture.calls().size(),
                "due", due, "firstObservedWrite", settledAt, "reads", List.copyOf(receipts)));
    }

    private static void verifyNoComments(GroupPhoneSpaceParticipationFixtureServer.Receipt receipt) {
        require(receipt.plan().isEmpty() && receipt.comments().isEmpty(), "D03 random post entered comment flow: " + receipt);
    }

    private static void verifyLikes(GroupPhoneSpaceParticipationFixtureServer.Receipt receipt, Set<String> ids) {
        require(receipt.likes().equals(ids) && receipt.likePlan().isEmpty(), "D03 persisted likes differ: " + receipt);
    }

    private static List<?> rows(PhonePage page) throws ReflectiveOperationException {
        return (List<?>) method(page.getClass(), "layout").invoke(page);
    }

    private static boolean click(PhonePage page, int index) throws ReflectiveOperationException {
        var row = rows(page).get(index);
        return GroupPhoneSpaceTimingScenario.clickVisible(page,
                layout(row, "x") + layout(row, "width") / 2, layout(row, "y") + layout(row, "height") / 2);
    }

    private static void adjust(PhonePage page, String field, int target, int minus) throws ReflectiveOperationException {
        int value = field(page, field, Integer.class);
        int row = value > target ? minus : minus + 1;
        while (value != target && click(page, row)) {
            int next = field(page, field, Integer.class);
            require(Math.abs(next - target) < Math.abs(value - target), "D03 adjustment did not change " + field);
            value = next;
        }
    }
}
