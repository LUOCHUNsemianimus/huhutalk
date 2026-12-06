package com.huhutalk.debug;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.network.SpaceInteractionTimingPayloads.Result;
import com.huhutalk.network.SpaceInteractionTimingPayloads.Status;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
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
            "d01-timing-restore-ack", "d01-timing-restored");

    private enum Step {
        OPEN, INITIAL, PRIME_ZERO, ZERO, EDIT, SAVE, ACK, CLOSE, REOPEN, READBACK,
        RESTORE, RESTORE_ACK, CLOSE_RESTORED, REOPEN_RESTORED, RESTORED, EXIT
    }

    private record Timing(int firstSeconds, int intervalSeconds) {}

    private Step step = Step.OPEN;
    private PhonePage previousPage;
    private CompletableFuture<?> response;
    private final Set<UUID> exchanges = new HashSet<>();
    private Timing original;
    private Timing edited;

    boolean tick(Minecraft mc) throws ReflectiveOperationException, IOException {
        require(PhoneOverlay.getCurrentPage() instanceof PhonePage, "Timing phone page is missing");
        var page = (PhonePage) PhoneOverlay.getCurrentPage();
        switch (step) {
            case OPEN, REOPEN, REOPEN_RESTORED -> {
                if (!GroupPhoneSpaceParticipationScenario.openTiming(page)) return false;
                step = switch (step) {
                    case OPEN -> Step.INITIAL;
                    case REOPEN -> Step.READBACK;
                    default -> Step.RESTORED;
                };
                return false;
            }
            default -> require(page.getClass().getSimpleName().equals("SpaceInteractionTimingPage"),
                    "Unexpected timing page at " + step);
        }

        String message = field(page, "message", String.class);
        require(!"failed".equals(message) && !"unavailable".equals(message), "Timing request failed at " + step);
        if (!field(page, "loaded", Boolean.class) || field(page, "pending", Object.class) != null) return false;

        Timing visible = visible(page);
        switch (step) {
            case INITIAL, READBACK, RESTORED -> {
                require(page != previousPage && message == null, "Expected freshly loaded timing at " + step);
                // The page keeps the values but discards the read receipt. Corroborate owner and values
                // with a separate read on the same connected client.
                if (response == null) {
                    response = SpaceClient.interactionTiming(false, 0, 0);
                    return false;
                }
                if (!response.isDone()) return false;
                Result read = receipt(mc, visible);
                if (step == Step.INITIAL) {
                    original = visible;
                    edited = new Timing(original.firstSeconds() == 0 ? 1 : 0,
                            original.intervalSeconds() == 60 ? 59 : original.intervalSeconds() + 1);
                    capture(page, SHOTS.get(0), details(read));
                    step = original.firstSeconds() == 0 ? Step.PRIME_ZERO : Step.ZERO;
                } else {
                    boolean restoring = step == Step.RESTORED;
                    Timing expected = restoring ? original : edited;
                    require(expected.equals(visible), "Unexpected timing after reopening: " + visible);
                    var evidence = details(read);
                    var file = world(mc.getSingleplayerServer()).resolve("huhutalk_space/space-participation.properties");
                    evidence.put("serverFile", file.toString());
                    evidence.put("persisted", persisted(file, read.owner(), expected));
                    capture(page, SHOTS.get(restoring ? 6 : 4), evidence);
                    step = restoring ? Step.EXIT : Step.RESTORE;
                }
            }
            case PRIME_ZERO -> {
                if (adjust(page, visible, new Timing(1, original.intervalSeconds()))) step = Step.ZERO;
            }
            case ZERO -> {
                if (!adjust(page, visible, new Timing(0, original.intervalSeconds()))) return false;
                var minus = rows(page).get(2);
                require(field(minus, "action", Object.class) == null, "First-delay decrement is enabled at zero");
                if (!clickRow(page, minus, false)) return false;
                require(visible.equals(visible(page)), "Disabled decrement changed timing at zero");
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
                if (!clickRow(page, rows(page).getLast(), true)) return false;
                response = field(page, "pending", CompletableFuture.class);
                require(response != null, "Timing save click did not start a request");
                step = restoring ? Step.RESTORE_ACK : Step.ACK;
            }
            case ACK, RESTORE_ACK -> {
                boolean restoring = step == Step.RESTORE_ACK;
                require("saved".equals(message) && (restoring ? original : edited).equals(visible)
                        && response.isDone(), "Expected successful timing save at " + step);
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
                && exchanges.add(read.exchange()) && expected.equals(new Timing(read.firstSeconds(), read.intervalSeconds()))) {
            return read;
        }
        throw new IllegalStateException("Unexpected timing response at " + step + ": " + value);
    }

    private Map<String, Object> details(Result read) {
        return new java.util.LinkedHashMap<>(Map.of("owner", read.owner(), "exchange", read.exchange(),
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

    private static Timing visible(PhonePage page) throws ReflectiveOperationException {
        return new Timing(field(page, "first", Integer.class), field(page, "interval", Integer.class));
    }

    private static boolean adjust(PhonePage page, Timing current, Timing target)
            throws ReflectiveOperationException {
        if (current.equals(target)) return true;
        boolean first = current.firstSeconds() != target.firstSeconds();
        int delta = first ? target.firstSeconds() - current.firstSeconds()
                : target.intervalSeconds() - current.intervalSeconds();
        int direction = Integer.signum(delta);
        var row = rows(page).get((first ? 2 : 5) + (direction > 0 ? 1 : 0));
        require(field(row, "action", Object.class) != null, "Expected an enabled timing adjustment");
        if (clickRow(page, row, true)) {
            Timing expected = first ? new Timing(current.firstSeconds() + direction, current.intervalSeconds())
                    : new Timing(current.firstSeconds(), current.intervalSeconds() + direction);
            require(expected.equals(visible(page)), "Timing adjustment did not step by one second");
        }
        return false;
    }

    private static List<?> rows(PhonePage page) throws ReflectiveOperationException {
        var layout = page.getClass().getDeclaredMethod("layout");
        layout.setAccessible(true);
        return List.class.cast(layout.invoke(page));
    }

    private static boolean clickRow(PhonePage page, Object row, boolean expectedHandled)
            throws ReflectiveOperationException {
        int x = field(row, "x", Integer.class) + field(row, "width", Integer.class) / 2;
        int y = field(row, "y", Integer.class) + field(row, "height", Integer.class) / 2;
        return clickVisible(page, x, y, expectedHandled);
    }

    static boolean clickVisible(PhonePage page, int x, int logicalY) throws ReflectiveOperationException {
        return clickVisible(page, x, logicalY, true);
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
