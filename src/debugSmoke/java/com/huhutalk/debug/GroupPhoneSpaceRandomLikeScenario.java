package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.api.phone.ui.PhoneDropdown;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneSlider;
import com.huhutalk.api.phone.ui.PhoneStepper;
import com.huhutalk.api.phone.ui.PhoneSwitch;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneWidget;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.space.SpaceModels.ParticipationMode;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.network.SpaceLikeSettingsPayloads;
import com.huhutalk.network.SpaceLikeSettingsPayloads.Result;
import com.huhutalk.network.SpaceLikeSettingsPayloads.Status;
import com.huhutalk.network.SpaceParticipationPayloads;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.MainPage;
import com.huhutalk.phone.pages.SettingsAppPage;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.*;

/**
 * 随机点赞验收：按改版后的真实入口、控件和固定动作条驱动。
 *
 * <p>入口从空间动态参与主页面真实的「随机点赞」导航行进入；开关、范围、概率滑块和等待步进器
 * 都先取页面自己产出的 {@code layout().rows()} 控件矩形（{@code y} 已含滚动偏移，不再二次扣减），
 * 需要时用真实滚轮把控件滚进视口后再下一 tick 重取几何，然后用真实触摸点/拖动/滚轮操作。
 * 开关的计数、概率、范围和等待秒数只读页面状态字段，保存与取消走底部固定动作条的同一份
 * {@code SpaceSettingsLayout.actions} 矩形。
 *
 * <p>首试验前额外做一次真实草稿修改 → 真实取消 → 重开读回：用独立只读回执比较初始已保存状态，
 * 确认取消没有写盘；之后仍执行原来的四组真实保存、发布、调度 tick、回放和业务断言。
 */
final class GroupPhoneSpaceRandomLikeScenario {
    static final String CHECK = "d03-random-like-tick";
    static final List<String> SHOTS = List.of("d03-disabled", "d03-zero", "d03-selected-scope", "d03-all-tick",
            "d03-cancel-draft", "d03-cancel-reopened");

    private static final int DELAY = 5;
    private enum Phase { ISOLATE, DESKTOP, SETTINGS, AUTONOMOUS, PARTICIPATION, INITIAL, DRAFT, CANCEL,
        CANCEL_OPEN, CANCEL_READ, EDIT, SAVED, BACK, REOPEN, READBACK, PUBLISHED, OBSERVE, REPLAY,
        FINAL_READ, DONE }
    private record Trial(boolean enabled, int probability, int scope) {}
    /** 页面草稿/已保存读回的四个可见字段。 */
    private record Settings(boolean enabled, int probability, int delay, int scope) {}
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
    /** 首试验前独立只读回执与取消前后比较用的初始状态。 */
    private CompletableFuture<Result> likeRead;
    private UUID initialExchange;
    private Settings initial;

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
            case PARTICIPATION, CANCEL_OPEN, REOPEN -> {
                require(current != null && current.getClass().getSimpleName().equals("SpaceParticipationSettingsPage"),
                        "D03 participation page missing");
                if (GroupPhoneSpaceSettingsControls.clickLikeEntry(page)) {
                    phase = switch (phase) {
                        case PARTICIPATION -> Phase.INITIAL;
                        case CANCEL_OPEN -> Phase.CANCEL_READ;
                        default -> Phase.READBACK;
                    };
                }
            }
            default -> {
                require(current != null && current.getClass().getSimpleName().equals("SpaceLikeSettingsPage"),
                        "D03 random like page missing at " + phase);
                var readError = field(page, "readError", String.class);
                require(readError == null, "D03 random like read failed at " + phase + ": " + readError);
                if (!field(page, "loaded", Boolean.class) || field(page, "pending", Object.class) != null) return false;
                switch (phase) {
                    case INITIAL -> {
                        // 首试验前先用独立只读回执记下真实已保存状态，再与页面读回比较。
                        if (likeRead == null) {
                            likeRead = SpaceClient.randomLikeSettings(false, false, 0, 0, SpaceLikeSettingsPayloads.ALL);
                            return false;
                        }
                        if (!likeRead.isDone()) return false;
                        initial = settings(page);
                        initialExchange = receipt(mc, initial, null).exchange();
                        phase = Phase.DRAFT;
                    }
                    case DRAFT -> {
                        require(initial != null, "D03 initial random like state was not captured");
                        if (field(page, "enabled", Boolean.class) == initial.enabled()) {
                            if (!clickToggle(page)) return false;
                        }
                        require(field(page, "enabled", Boolean.class) != initial.enabled(),
                                "D03 draft switch did not change the saved enabled state");
                        capture(page, SHOTS.get(4), Map.of("owner", mc.player.getUUID(), "initial", initial,
                                "draft", settings(page), "control", "toggle", "exchange", initialExchange));
                        phase = Phase.CANCEL;
                    }
                    case CANCEL -> {
                        require(initial != null && !settings(page).equals(initial),
                                "D03 cancel draft does not differ from the saved state: " + settings(page));
                        GroupPhoneSpaceSettingsControls.clickFixedAction(page, false);
                        phase = Phase.CANCEL_OPEN;
                    }
                    case CANCEL_READ -> {
                        if (likeRead == null) {
                            likeRead = SpaceClient.randomLikeSettings(false, false, 0, 0, SpaceLikeSettingsPayloads.ALL);
                            return false;
                        }
                        if (!likeRead.isDone()) return false;
                        Settings actual = settings(page);
                        require(initial != null && initial.equals(actual),
                                "D03 cancel changed the reopened random like state: " + actual);
                        // 新回执 + 页面读回都必须等于取消前的已保存状态，草稿不得写盘。
                        Result read = receipt(mc, actual, initialExchange);
                        capture(page, SHOTS.get(5), Map.of("owner", mc.player.getUUID(),
                                "exchange", read.exchange(), "initial", initial, "reopened", actual,
                                "discardedDraft", true));
                        phase = Phase.EDIT;
                    }
                    case EDIT -> {
                        if (field(page, "enabled", Boolean.class) != trial.enabled()) {
                            clickToggle(page);
                            return false;
                        }
                        if (field(page, "scope", Integer.class) != trial.scope()) {
                            chooseScope(page, trial.scope());
                            return false;
                        }
                        if (field(page, "probability", Integer.class) != trial.probability()) {
                            slideProbability(page, trial.probability());
                            return false;
                        }
                        if (field(page, "delay", Integer.class) != DELAY) {
                            stepDelay(page, DELAY);
                            return false;
                        }
                        GroupPhoneSpaceSettingsControls.clickFixedAction(page, true);
                        phase = Phase.SAVED;
                    }
                    case SAVED -> {
                        require("saved".equals(field(page, "status", String.class)),
                                "D03 settings did not save: " + field(page, "status", String.class));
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
                                        && field(page, "scope", Integer.class) == trial.scope()
                                        && field(page, "delay", Integer.class) == DELAY,
                                "D03 settings did not survive reopening: " + trial + " / " + settings(page));
                        // 页面当前渲染的百分比文案走 percent 键；0% 与 100% 都必须完整格式化。
                        String percent = PhoneText.tr("gui.huhutalk.space.random_like.percent", trial.probability());
                        require(percent.equals(trial.probability() + "%") && !percent.contains("Format error"),
                                "D03 phone text did not format: " + percent);
                        // 说明中的 0% 也不得二次转义，且键本身必须能正常格式化。
                        String help = PhoneText.tr("gui.huhutalk.space.random_like.help");
                        require(help.contains("0%") && !help.contains("0%%") && !help.contains("Format error"),
                                "D03 random like help text did not format: " + help);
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

    private Result receipt(Minecraft mc, Settings expected, UUID previousExchange) {
        Object value = likeRead.join();
        likeRead = null;
        if (value instanceof Result result && result.status() == Status.OK
                && result.owner().equals(mc.player.getUUID())
                && (previousExchange == null || !previousExchange.equals(result.exchange()))
                && expected.equals(new Settings(result.enabled(), result.probability(),
                result.delaySeconds(), result.scope()))) {
            return result;
        }
        throw new IllegalStateException("Unexpected random like response at " + phase + ": " + value);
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

    // ==================== 改版页面的真实控件 ====================

    private static List<?> rows(PhonePage page) throws ReflectiveOperationException {
        var layout = method(page.getClass(), "layout").invoke(page);
        return (List<?>) method(layout.getClass(), "rows").invoke(layout);
    }

    private static Settings settings(PhonePage page) throws ReflectiveOperationException {
        return new Settings(field(page, "enabled", Boolean.class), field(page, "probability", Integer.class),
                field(page, "delay", Integer.class), field(page, "scope", Integer.class));
    }

    /** 按真实控件类型定位行控件；不使用固定行号，说明行/状态行变化不影响。 */
    private static <T extends PhoneWidget> T control(PhonePage page, Class<T> type)
            throws ReflectiveOperationException {
        for (var row : rows(page)) {
            var widget = field(row, "widget", PhoneWidget.class);
            if (type.isInstance(widget)) return type.cast(widget);
        }
        throw new IllegalStateException("Random like page is missing " + type.getSimpleName());
    }

    /** 控件整个矩形不在可视区时只用真实滚轮滚动，返回 false 由调用方下一 tick 重取几何。 */
    private static boolean reveal(PhonePage page, PhoneWidget control) throws ReflectiveOperationException {
        int view = layout(page, "contentViewHeight");
        int top = control.y();
        int bottom = top + control.height();
        if (top >= 0 && bottom <= view) return true;
        int offset = layout(page, "scrollOffset");
        scroll(page, 0, view, top < 0 ? 1 : -1);
        require(layout(page, "scrollOffset") != offset,
                "Cannot reveal random like control: " + top + ".." + bottom + " in " + view);
        return false;
    }

    private static boolean clickToggle(PhonePage page) throws ReflectiveOperationException {
        var toggle = control(page, PhoneSwitch.class);
        if (!reveal(page, toggle)) return false;
        clickContent(page, toggle.x() + toggle.width() / 2, toggle.y() + toggle.height() / 2);
        return true;
    }

    /** 范围下拉：真实点开（并按既有节奏页做法结束开合动画），下一 tick 再点真实选项行。 */
    private static boolean chooseScope(PhonePage page, int scope) throws ReflectiveOperationException {
        var menu = control(page, PhoneDropdown.class);
        int option = scope == SpaceLikeSettingsPayloads.ALL ? 0 : 1;
        if (!menu.expanded()) {
            if (!reveal(page, menu)) return false;
            clickContent(page, menu.x() + menu.width() / 2, menu.y() + menu.height() / 2);
            menu.finishExpansion();
            return false;
        }
        int rowHeight = menu.rowHeight();
        int y = menu.y() + menu.height() + option * rowHeight + rowHeight / 2;
        int view = layout(page, "contentViewHeight");
        if (y < 0 || y >= view) {
            int offset = layout(page, "scrollOffset");
            scroll(page, 0, view, y < 0 ? 1 : -1);
            require(layout(page, "scrollOffset") != offset,
                    "Cannot reveal the random like scope option at " + y + " in " + view);
            return false;
        }
        clickContent(page, menu.x() + menu.width() / 2, y);
        require(field(page, "scope", Integer.class) == scope,
                "Random like scope dropdown did not select " + scope);
        return true;
    }

    /** 概率滑块：从真实把手位置按下，真实拖动几段后松手。 */
    private static boolean slideProbability(PhonePage page, int target) throws ReflectiveOperationException {
        var slider = control(page, PhoneSlider.class);
        if (!reveal(page, slider)) return false;
        int span = Math.max(1, slider.width());
        int y = slider.y() + slider.height() / 2;
        int pageY = layout(page, "contentTop") + y;
        int phoneY = PhoneOverlay.getStatusBarHeight() + pageY;
        int startX = slider.x() + (int) Math.round(slider.value() * span);
        startX = Math.max(slider.x(), Math.min(startX, slider.x() + span - 1));
        require(PhoneOverlay.handlePhoneLocalMouse(startX, phoneY, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS),
                "Random like slider did not capture the pointer");
        int dragX = slider.x() + Math.round(span * target / 100f);
        for (int step = 1; step <= 4; step++) {
            page.mouseMoved(startX + (dragX - startX) * step / 4, pageY);
        }
        PhoneOverlay.handlePhoneLocalMouse(dragX, phoneY, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_RELEASE);
        require(field(page, "probability", Integer.class) == target, "Random like slider missed its endpoint");
        return true;
    }

    /** 等待步进器：点真实箭头上/下半个区域，一次一格，直到目标秒数。 */
    private static boolean stepDelay(PhonePage page, int target) throws ReflectiveOperationException {
        var stepper = control(page, PhoneStepper.class);
        if (!reveal(page, stepper)) return false;
        int value = field(page, "delay", Integer.class);
        require(value != target, "Random like delay stepper is already at " + target);
        boolean increase = value < target;
        int y = stepper.y() + (increase ? stepper.height() / 4 : stepper.height() - stepper.height() / 4);
        clickContent(page, stepper.x() + stepper.width() / 2, y);
        int next = field(page, "delay", Integer.class);
        require(next == value + (increase ? 1 : -1),
                "Random like delay stepper did not step by one second: " + value + " -> " + next);
        return next == target;
    }
}
