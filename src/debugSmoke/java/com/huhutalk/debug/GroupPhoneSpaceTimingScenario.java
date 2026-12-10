package com.huhutalk.debug;

import com.huhutalk.api.phone.ui.PhoneDropdown;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneWidget;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.network.SpaceInteractionTimingPayloads.Result;
import com.huhutalk.network.SpaceInteractionTimingPayloads.Status;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.*;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;

final class GroupPhoneSpaceTimingScenario {
    static final String CHECK = "d01-space-interaction-timing";
    static final List<String> SHOTS = List.of("d01-timing-initial", "d01-timing-zero",
            "d01-timing-edited", "d01-timing-saved", "d01-timing-reopened",
            "d01-timing-restore-ack", "d01-timing-restored",
            "d01-timing-scrolled", "d01-timing-cancel-draft", "d01-timing-cancel-reopened");

    private enum Step {
        OPEN, INITIAL, SCROLL_SETUP, SCROLL_DOWN, SCROLL_LAST, SCROLL_RESTORE, SCROLL_UP,
        CANCEL_EDIT, CANCEL_CLICK, CANCEL_OPEN, CANCEL_READ,
        PRIME_ZERO, ZERO, EDIT, SAVE, ACK, CLOSE, REOPEN, READBACK,
        RESTORE, RESTORE_ACK, CLOSE_RESTORED, REOPEN_RESTORED, RESTORED, EXIT
    }

    private record Timing(int firstSeconds, int intervalSeconds) {}

    /** 服务端文件里两个原始节奏属性的原样文本；路径/键缺失时为 null，不以默认值冒充已保存。 */
    private record FileTiming(String first, String interval) {}

    private Step step = Step.OPEN;
    private PhonePage previousPage;
    private CompletableFuture<?> response;
    private final Set<UUID> exchanges = new HashSet<>();
    private Timing original;
    private Timing edited;
    /** 取消前读到的服务端原始节奏属性；退出重开后必须与它完全一致。 */
    private FileTiming fileBefore;
    /** 滚动检查临时使用的隔离 UI 缩放；离开该段时恢复成这两个原始值。 */
    private float originalFontScale;
    private float originalPhoneSize;
    /** 窄屏滚动证据：末个真实控件几何、实际增减一格的草稿与恢复后的原值。 */
    private final Map<String, Object> scrollEvidence = new LinkedHashMap<>();

    boolean tick(Minecraft mc) throws ReflectiveOperationException, IOException {
        require(PhoneOverlay.getCurrentPage() instanceof PhonePage, "Timing phone page is missing");
        var page = (PhonePage) PhoneOverlay.getCurrentPage();
        switch (step) {
            case OPEN, REOPEN, REOPEN_RESTORED, CANCEL_OPEN -> {
                if (!GroupPhoneSpaceParticipationScenario.openTiming(page)) return false;
                step = switch (step) {
                    case OPEN -> Step.INITIAL;
                    case REOPEN -> Step.READBACK;
                    case CANCEL_OPEN -> Step.CANCEL_READ;
                    default -> Step.RESTORED;
                };
                return false;
            }
            default -> require(page.getClass().getSimpleName().equals("SpaceInteractionTimingPage"),
                    "Unexpected timing page at " + step);
        }

        String readError = field(page, "readError", String.class);
        require(readError == null, "Timing read failed at " + step + ": " + readError);
        if (!field(page, "loaded", Boolean.class) || field(page, "pending", Object.class) != null) return false;

        Timing visible = visible(page);
        switch (step) {
            case INITIAL -> {
                require(page != previousPage, "Expected freshly loaded timing at " + step);
                require(field(page, "status", String.class) == null, "Fresh timing page shows a save status");
                // 页面自己不留读取回执；用同一已连接客户端的独立读取核对 owner 与数值。
                if (response == null) {
                    response = SpaceClient.interactionTiming(false, 0, 0);
                    return false;
                }
                if (!response.isDone()) return false;
                Result read = receipt(mc, visible);
                original = visible;
                edited = new Timing(original.firstSeconds() == 0 ? 1 : 0,
                        original.intervalSeconds() == 60 ? 59 : original.intervalSeconds() + 1);
                capture(page, SHOTS.get(0), details(read));
                step = Step.SCROLL_SETUP;
            }
            case SCROLL_SETUP -> {
                originalFontScale = HuhuTalkClientSettings.getUiFontScale();
                originalPhoneSize = HuhuTalkClientSettings.getPhoneSize();
                // 仅本场景临时收窄手机并放大字号，制造真实可滚动视口；离开该段立即恢复。
                HuhuTalkClientSettings.setUiFontScale(2.0f);
                HuhuTalkClientSettings.setPhoneSize(0.5f);
                step = Step.SCROLL_DOWN;
            }
            case SCROLL_DOWN -> {
                int view = layout(page, "contentViewHeight");
                int content = layout(page, "contentHeight");
                int max = Math.max(0, content - view);
                int offset = layout(page, "scrollOffset");
                if (offset < max) {
                    // 先滚到真实底部；下一 tick 用新几何重算。
                    scroll(page, 0, view, -1);
                    require(layout(page, "scrollOffset") > offset,
                            "Cannot scroll the timing page: " + offset + "/" + max);
                    return false;
                }
                step = Step.SCROLL_LAST;
            }
            case SCROLL_LAST -> {
                int view = layout(page, "contentViewHeight");
                int max = Math.max(0, layout(page, "contentHeight") - view);
                // 末项取最后一个真实可操作控件（间隔步进器），不是它之后的说明行。
                var lastControl = controlRow(page, false);
                var widget = field(lastControl, "widget", PhoneWidget.class);
                int top = widget.y();
                int bottom = top + widget.height();
                int offset = layout(page, "scrollOffset");
                if (top < 0 || bottom > view) {
                    // 控件还没完整进入视口：本 tick 只滚动，下一 tick 用新几何重算。
                    scroll(page, 0, view, top < 0 ? 1 : -1);
                    require(layout(page, "scrollOffset") != offset,
                            "Cannot reveal the last timing stepper: top=" + top
                                    + ", bottom=" + bottom + ", view=" + view);
                    return false;
                }
                var actions = GroupPhoneSpaceSettingsControls.fixedActions(page);
                int actionsTop = layout(actions, "y");
                require(actionsTop >= view, "Fixed action bar overlaps the timing viewport: "
                        + actionsTop + " < " + view);
                require(bottom <= view, "Last timing control is behind the fixed action bar: "
                        + bottom + " > " + view);
                boolean increase = original.intervalSeconds() < 60;
                scrollEvidence.clear();
                scrollEvidence.put("width", width());
                scrollEvidence.put("height", PhoneOverlay.getPhoneHeight());
                scrollEvidence.put("guiScale", mc.getWindow().getGuiScale());
                scrollEvidence.put("uiFontScale", HuhuTalkClientSettings.getUiFontScale());
                scrollEvidence.put("phoneSize", HuhuTalkClientSettings.getPhoneSize());
                scrollEvidence.put("contentHeight", layout(page, "contentHeight"));
                scrollEvidence.put("viewHeight", view);
                scrollEvidence.put("maxScroll", max);
                scrollEvidence.put("scrollNeeded", max > 0);
                scrollEvidence.put("scrollOffset", offset);
                scrollEvidence.put("scrolledToBottom", offset == max);
                scrollEvidence.put("lastControlTop", top);
                scrollEvidence.put("lastControlBottom", bottom);
                scrollEvidence.put("lastControlX", widget.x());
                scrollEvidence.put("lastControlWidth", widget.width());
                scrollEvidence.put("lastControlHeight", widget.height());
                scrollEvidence.put("actionsTop", actionsTop);
                scrollEvidence.put("actionsHeight", layout(actions, "height"));
                scrollEvidence.put("direction", increase ? "increase" : "decrease");
                scrollEvidence.put("original", original);
                // 完整可见才点；点击后必须严格等于原值增减一格，否则末项并不可操作。
                if (!clickStepper(page, lastControl, increase)) return false;
                Timing stepped = new Timing(original.firstSeconds(),
                        original.intervalSeconds() + (increase ? 1 : -1));
                require(stepped.equals(visible(page)),
                        "Last timing stepper did not step by one second: " + visible(page));
                scrollEvidence.put("stepped", stepped);
                step = Step.SCROLL_RESTORE;
            }
            case SCROLL_RESTORE -> {
                // 再点反向一格，把草稿恢复成原值；需要滚动时下一 tick 重取几何。
                if (!clickStepper(page, controlRow(page, false), original.intervalSeconds() >= 60)) {
                    return false;
                }
                require(original.equals(visible(page)),
                        "Narrow viewport stepper did not restore the timing draft: " + visible(page));
                scrollEvidence.put("restored", visible(page));
                capture(page, SHOTS.get(7), scrollEvidence);
                step = Step.SCROLL_UP;
            }
            case SCROLL_UP -> {
                int view = layout(page, "contentViewHeight");
                if (layout(page, "scrollOffset") > 0) {
                    scroll(page, 0, view, 1);
                    return false;
                }
                HuhuTalkClientSettings.setUiFontScale(originalFontScale);
                HuhuTalkClientSettings.setPhoneSize(originalPhoneSize);
                require(HuhuTalkClientSettings.getUiFontScale() == originalFontScale
                                && HuhuTalkClientSettings.getPhoneSize() == originalPhoneSize,
                        "Timing UI scale was not restored");
                require(original.equals(visible(page)),
                        "Scrolling or UI scaling changed the timing draft: " + visible(page));
                step = Step.CANCEL_EDIT;
                return false;
            }
            case CANCEL_EDIT -> {
                if (!adjust(page, visible, edited)) return false;
                // 取消前记录服务端文件的原始节奏属性：路径或键都可能不存在，按原样记录。
                var file = timingFile(mc);
                fileBefore = fileTiming(file, mc.player.getUUID());
                capture(page, SHOTS.get(8), Map.of("owner", mc.player.getUUID(),
                        "draft", edited, "original", original,
                        "serverFile", file.toString(), "fileBefore", fileBefore,
                        "uiFontScale", HuhuTalkClientSettings.getUiFontScale()));
                step = Step.CANCEL_CLICK;
            }
            case CANCEL_CLICK -> {
                require(edited.equals(visible(page)), "Timing cancel draft changed before clicking cancel");
                GroupPhoneSpaceSettingsControls.clickFixedAction(page, false);
                step = Step.CANCEL_OPEN;
            }
            case CANCEL_READ -> {
                if (response == null) {
                    response = SpaceClient.interactionTiming(false, 0, 0);
                    return false;
                }
                if (!response.isDone()) return false;
                Timing actual = visible(page);
                Result read = receipt(mc, actual);
                require(original.equals(actual), "Cancel did not discard the timing draft: " + actual);
                var evidence = details(read);
                var file = timingFile(mc);
                var fileAfter = fileTiming(file, read.owner());
                require(fileBefore != null, "Timing cancel evidence was not captured before cancelling");
                // 取消不是保存：路径/键缺失也如实保留，只要求与取消前完全相同。
                require(fileBefore.equals(fileAfter), "Cancel changed the server timing properties for "
                        + read.owner() + ": " + fileBefore + " -> " + fileAfter);
                evidence.put("serverFile", file.toString());
                evidence.put("fileBefore", fileBefore);
                evidence.put("fileAfter", fileAfter);
                evidence.put("reopened", actual);
                evidence.put("original", original);
                capture(page, SHOTS.get(9), evidence);
                step = original.firstSeconds() == 0 ? Step.PRIME_ZERO : Step.ZERO;
            }
            case READBACK, RESTORED -> {
                boolean restoring = step == Step.RESTORED;
                Timing expected = restoring ? original : edited;
                require(page != previousPage, "Expected freshly loaded timing at " + step);
                require(field(page, "status", String.class) == null, "Fresh timing page shows a save status");
                // 页面自己不留读取回执；用同一已连接客户端的独立读取核对 owner、exchange 与读回值。
                if (response == null) {
                    response = SpaceClient.interactionTiming(false, 0, 0);
                    return false;
                }
                if (!response.isDone()) return false;
                Result read = receipt(mc, visible);
                require(expected.equals(visible), "Unexpected timing after reopening: " + visible);
                var evidence = details(read);
                var file = world(mc.getSingleplayerServer())
                        .resolve("huhutalk_space/space-participation.properties");
                evidence.put("serverFile", file.toString());
                evidence.put("persisted", persisted(file, read.owner(), expected));
                evidence.put("restoring", restoring);
                capture(page, SHOTS.get(restoring ? 6 : 4), evidence);
                step = restoring ? Step.EXIT : Step.RESTORE;
            }
            case PRIME_ZERO -> {
                if (adjust(page, visible, new Timing(1, original.intervalSeconds()))) step = Step.ZERO;
            }
            case ZERO -> {
                if (!adjust(page, visible, new Timing(0, original.intervalSeconds()))) return false;
                // 已在 0 秒：点真实下箭头验证禁用；需要滚动时本 tick 只滚动，下一 tick 重取几何。
                if (!clickStepper(page, controlRow(page, true), false)) return false;
                require(visible.equals(visible(page)), "Decrement at zero changed timing");
                capture(page, SHOTS.get(1), Map.of("owner", mc.player.getUUID(), "timing", visible,
                        "decrementEnabled", false, "unchangedAfterClick", true));
                step = Step.EDIT;
            }
            case EDIT -> {
                if (!adjust(page, visible, edited)) return false;
                capture(page, SHOTS.get(2), Map.of("owner", mc.player.getUUID(), "timing", visible));
                step = Step.SAVE;
            }
            case SAVE, RESTORE -> {
                boolean restoring = step == Step.RESTORE;
                if (!adjust(page, visible, restoring ? original : edited)) return false;
                GroupPhoneSpaceSettingsControls.clickFixedAction(page, true);
                response = field(page, "pending", CompletableFuture.class);
                require(response != null, "Timing save click did not start a request");
                step = restoring ? Step.RESTORE_ACK : Step.ACK;
            }
            case ACK, RESTORE_ACK -> {
                boolean restoring = step == Step.RESTORE_ACK;
                require("saved".equals(field(page, "status", String.class))
                                && (restoring ? original : edited).equals(visible)
                                && response.isDone(),
                        "Expected successful timing save at " + step);
                capture(page, SHOTS.get(restoring ? 5 : 3), details(receipt(mc, visible)));
                step = restoring ? Step.CLOSE_RESTORED : Step.CLOSE;
            }
            case CLOSE, CLOSE_RESTORED -> {
                previousPage = page;
                back();
                step = step == Step.CLOSE ? Step.REOPEN : Step.REOPEN_RESTORED;
            }
            case EXIT -> {
                back();
                return true;
            }
            default -> throw new IllegalStateException(step.name());
        }
        return false;
    }

    private Result receipt(Minecraft mc, Timing expected) {
        Object value = response.join();
        response = null;
        if (value instanceof Result read && read.status() == Status.OK && read.owner().equals(mc.player.getUUID())
                && exchanges.add(read.exchange())
                && expected.equals(new Timing(read.firstSeconds(), read.intervalSeconds()))) {
            return read;
        }
        throw new IllegalStateException("Unexpected timing response at " + step + ": " + value);
    }

    private Map<String, Object> details(Result read) {
        return new LinkedHashMap<>(Map.of("owner", read.owner(), "exchange", read.exchange(),
                "status", read.status(), "timing", new Timing(read.firstSeconds(), read.intervalSeconds())));
    }

    private static Timing persisted(Path file, UUID owner, Timing expected) throws IOException {
        var properties = new Properties();
        try (var reader = Files.newBufferedReader(file)) {
            properties.load(reader);
        }
        var actual = new Timing(Integer.parseInt(properties.getProperty("timing.first." + owner)),
                Integer.parseInt(properties.getProperty("timing.interval." + owner)));
        require(expected.equals(actual), "Server file timing differs from readback for " + owner + ": " + actual);
        return actual;
    }

    private static Path timingFile(Minecraft mc) {
        return world(mc.getSingleplayerServer()).resolve("huhutalk_space/space-participation.properties");
    }

    /**
     * 直接读服务端文件里的两个原始节奏属性；文件或键缺失时对应值为 null。
     *
     * <p>取消前后只比较这份原始文本，避免把生产默认值（4/2）当成已写盘值；真正保存后仍由
     * {@link #persisted} 要求存在正确键。
     */
    private static FileTiming fileTiming(Path file, UUID owner) throws IOException {
        var properties = new Properties();
        if (Files.exists(file)) {
            try (var reader = Files.newBufferedReader(file)) {
                properties.load(reader);
            }
        }
        return new FileTiming(properties.getProperty("timing.first." + owner),
                properties.getProperty("timing.interval." + owner));
    }

    private static Timing visible(PhonePage page) throws ReflectiveOperationException {
        return new Timing(field(page, "first", Integer.class), field(page, "interval", Integer.class));
    }

    /** 单步点击真实步进器箭头；需要滚动时返回 false，调用方下一 tick 重新取几何。 */
    private static boolean adjust(PhonePage page, Timing current, Timing target)
            throws ReflectiveOperationException {
        if (current.equals(target)) return true;
        boolean first = current.firstSeconds() != target.firstSeconds();
        int delta = first ? target.firstSeconds() - current.firstSeconds()
                : target.intervalSeconds() - current.intervalSeconds();
        int direction = Integer.signum(delta);
        // 箭头不在可视区内时只滚动、不改值：本 tick 返回等待，下一 tick 用新几何重算再点。
        if (!clickStepper(page, controlRow(page, first), direction > 0)) return false;
        Timing expected = first ? new Timing(current.firstSeconds() + direction, current.intervalSeconds())
                : new Timing(current.firstSeconds(), current.intervalSeconds() + direction);
        require(expected.equals(visible(page)), "Timing adjustment did not step by one second");
        return false;
    }

    /** 读取本页 layout().rows()；行 y 已含滚动偏移，仍是内容坐标。 */
    private static List<?> rows(PhonePage page) throws ReflectiveOperationException {
        var layout = method(page.getClass(), "layout").invoke(page);
        return (List<?>) method(layout.getClass(), "rows").invoke(layout);
    }

    /** 两个可编辑控件按页面构造顺序排列：第 1 个是首次延迟，第 2 个是间隔。 */
    private static Object controlRow(PhonePage page, boolean first) throws ReflectiveOperationException {
        var controls = new ArrayList<Object>();
        for (var row : rows(page)) {
            if (field(row, "widget", PhoneWidget.class) != null) controls.add(row);
        }
        require(controls.size() >= (first ? 1 : 2), "Timing page is missing stepper rows: " + controls.size());
        return controls.get(first ? 0 : 1);
    }

    /**
     * 点实际步进器控件的上/下箭头：用 layout 产出的控件 bounds，整个控件在可视区才点，
     * 否则用真实滚轮滚动并返回 false。上/下分区与控件自身的 hit 判定一致。
     */
    private static boolean clickStepper(PhonePage page, Object row, boolean increase)
            throws ReflectiveOperationException {
        var widget = field(row, "widget", PhoneWidget.class);
        int top = widget.y();
        int view = layout(page, "contentViewHeight");
        if (top < 0 || top + widget.height() > view) {
            int offset = layout(page, "scrollOffset");
            scroll(page, 0, view, top < 0 ? 1 : -1);
            require(layout(page, "scrollOffset") != offset, "Cannot reveal timing stepper at " + top);
            return false;
        }
        int x = widget.x() + widget.width() / 2;
        int y = top + (increase ? widget.height() / 4 : widget.height() - widget.height() / 4);
        clickContent(page, x, y);
        return true;
    }

    static boolean clickVisible(PhonePage page, int x, int logicalY) throws ReflectiveOperationException {
        return clickVisible(page, x, logicalY, true);
    }

    static boolean chooseDropdown(PhonePage page, PhoneDropdown menu, int x, int logicalTop, int height, int option)
            throws ReflectiveOperationException {
        if (!menu.expanded()) {
            if (clickVisible(page, x, logicalTop + height / 2)) menu.finishExpansion();
            return false;
        }
        return clickVisible(page, x, logicalTop + height + option * menu.rowHeight() + menu.rowHeight() / 2);
    }

    private static boolean clickVisible(PhonePage page, int x, int logicalY, boolean expectedHandled)
            throws ReflectiveOperationException {
        int offset = layout(page, "scrollOffset");
        int y = logicalY - offset;
        int height = layout(page, "contentViewHeight");
        if (y < 0 || y >= height) {
            scroll(page, 0, height, y < 0 ? 1 : -1);
            require(layout(page, "scrollOffset") != offset, "Cannot reveal timing control");
            return false;
        }
        clickContent(page, x, y, expectedHandled);
        return true;
    }
}
