package com.huhutalk.debug;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupPayerSmokeAccess;
import com.huhutalk.core.social.groupdialogue.GroupPayerSmokePayments;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Slot;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextSource;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState;
import com.huhutalk.network.GroupDialoguePaymentPayloads.Receipt;
import com.huhutalk.network.GroupDialoguePaymentPayloads.Result;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.PhoneTextCaptureScreen;
import com.huhutalk.phone.pages.GroupChatPage;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.client.Minecraft;
import net.minecraft.server.level.ServerPlayer;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.*;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;

final class GroupPhoneSponsorSourceScenario {
    static final String CHECK = "s03-group-sponsor-source-settings";
    private static final String PAYMENT = "gui.huhutalk.group_payment.";
    private static final String SOURCE = "gui.huhutalk.group_chat.sponsor_source_";
    private static final int LIMIT = 3;
    private static final TextSource DISABLED = new TextSource(TextState.SPONSOR_DISABLED, null, null);
    private static final TextSource READY = new TextSource(TextState.READY, "dashscope-llm", "qwen-plus");

    private enum Stage { MANAGEMENT, OPEN, DISABLED, LIMIT, BUDGET, CONFIRM, READY, BACK, RETURNED }

    private final Group group;
    private final Fixture fixture;
    private final List<String> receipts = new ArrayList<>();
    private Stage stage = Stage.MANAGEMENT;
    private GroupChatPage origin;
    private Receipt before;
    private boolean pickerDisabled;
    private boolean managementReady;
    private CompletableFuture<Void> cleanup;
    private GroupChatPage cleanupOrigin;
    private boolean cleanupPaymentOpened;
    private boolean cleanupReturned;

    GroupPhoneSponsorSourceScenario(Group group, Fixture fixture) {
        this.group = group;
        this.fixture = fixture;
    }

    List<String> receipts() {
        return List.copyOf(receipts);
    }

    boolean observeDisabledPicker(Minecraft mc, GroupChatPage page) throws ReflectiveOperationException {
        if (pickerDisabled) return true;
        pickerDisabled = observe(mc, page, false, "autonomous-disabled");
        return false;
    }

    boolean configure(Minecraft mc, IPhonePage current) throws ReflectiveOperationException {
        switch (stage) {
            case MANAGEMENT -> {
                origin = GroupChatPage.class.cast(current);
                if (observe(mc, origin, false, "management-disabled")) stage = Stage.OPEN;
            }
            case OPEN -> {
                if (openPayment(origin)) stage = Stage.DISABLED;
            }
            case DISABLED -> {
                var page = paymentPage(mc, current);
                var receipt = field(page, "state", Receipt.class);
                if (receipt == null) return false;
                require(receipt.result() == Result.OK && receipt.token() != null && receipt.sponsor() != null
                                && receipt.sponsor().version() == 0 && receipt.sponsor().mayEnable()
                                && DISABLED.equals(receipt.sponsor().textSource()),
                        "New group lacks an authenticated, unconfigured sponsor receipt");
                before = receipt;
                paymentShot(page, "payment-disabled", receipt);
                stage = Stage.LIMIT;
            }
            case LIMIT -> {
                if (clickPaymentRow(paymentPage(mc, current), PhoneText.tr(PAYMENT + "this_group_cap")))
                    stage = Stage.BUDGET;
            }
            case BUDGET -> {
                if (clickPaymentRow(paymentPage(mc, current), PhoneText.tr(PAYMENT + "enter_limit"))) {
                    require(mc.screen instanceof PhoneTextCaptureScreen, "Payment limit editor did not open");
                    stage = Stage.CONFIRM;
                }
            }
            case CONFIRM -> {
                String confirm = PhoneText.tr(PAYMENT + "confirm_cap", PhoneText.tr(PAYMENT + "count", LIMIT));
                if (clickPaymentRow(paymentPage(mc, current), confirm)) stage = Stage.READY;
            }
            case READY -> {
                var page = paymentPage(mc, current);
                var receipt = field(page, "state", Receipt.class);
                if (receipt == null || receipt == before) return false;
                require(receipt.result() == Result.OK && receipt.token() != null && receipt.sponsor() != null
                                && receipt.sponsor().own() && receipt.sponsor().enabled()
                                && receipt.sponsor().dailyLimit() == LIMIT && READY.equals(receipt.sponsor().textSource())
                                && receipt.sponsor().used() == 0,
                        "Payment did not save the synthetic sponsor with zero use");
                paymentShot(page, "payment-ready", receipt);
                stage = Stage.BACK;
            }
            case BACK -> {
                paymentPage(mc, current);
                back();
                stage = Stage.RETURNED;
            }
            case RETURNED -> {
                require(current == origin, "Payment back did not return to the original scheduling page");
                return observe(mc, origin, true, "management-returned-ready");
            }
        }
        return false;
    }

    void enterLimit(Minecraft mc) {
        require(stage == Stage.CONFIRM && mc.screen instanceof PhoneTextCaptureScreen,
                "Unexpected screen during sponsorship setup");
        var editor = mc.screen;
        require(editor.charTyped(Character.forDigit(LIMIT, 10), 0), "Payment editor rejected the limit");
        editor.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0);
        require(mc.screen == null, "Payment limit editor did not commit");
    }

    boolean restore(Minecraft mc, IPhonePage current) throws ReflectiveOperationException {
        if (!managementReady) {
            cleanupOrigin = GroupChatPage.class.cast(current);
            managementReady = observe(mc, cleanupOrigin, true, "management-refreshed-ready");
            return false;
        }
        if (cleanup == null) {
            cleanup = CompletableFuture.runAsync(() -> fixture.restore(group.id()), fixture.owner.server);
            return false;
        }
        if (!cleanup.isDone()) return false;
        cleanup.join();
        require(fixture.requests.get() == 0, "Unexpected loopback payment traffic during source acceptance");
        if (!cleanupPaymentOpened) {
            cleanupPaymentOpened = openPayment(cleanupOrigin);
            return false;
        }
        if (!cleanupReturned) {
            var page = paymentPage(mc, current);
            var receipt = field(page, "state", Receipt.class);
            if (receipt == null) return false;
            require(receipt.result() == Result.OK && receipt.token() != null && receipt.sponsor() != null
                            && DISABLED.equals(receipt.sponsor().textSource()) && receipt.sponsor().used() == 0,
                    "Payment page did not read back the restored state");
            back();
            cleanupReturned = true;
            return false;
        }
        require(current == cleanupOrigin, "Cleanup did not return to management scheduling");
        if (!observe(mc, cleanupOrigin, false, "management-restored-disabled")) return false;
        return true;
    }

    boolean observe(Minecraft mc, GroupChatPage page, boolean ready, String name)
            throws ReflectiveOperationException {
        require(group.id().equals(field(page, "group", Group.class).id())
                        && "SCHEDULING".equals(field(page, "view", Enum.class).name())
                        && mc.getConnection() != null && mc.getConnection() == field(page, "session", Object.class),
                "Scheduling route lost the exact group or integrated client session");
        var source = field(page, "sponsorSource", TextSource.class);
        if (source == null) return false;
        require((ready ? READY : DISABLED).equals(source), "Unexpected sponsor source at " + name + ": " + source);
        require(fixture.requests.get() == 0, "Sponsor status read generated loopback traffic");
        var labels = List.of("title", "personal", "group", "group_scope", "configure").stream()
                .map(key -> PhoneText.tr(SOURCE + key)).toList();
        require(labels.stream().noneMatch(label -> label.isBlank() || label.startsWith(SOURCE)),
                "Sponsor attribution or configuration label missing");
        String status = String.class.cast(method(page.getClass(), "sponsorStatusText").invoke(page));
        require(status.equals(PhoneText.tr(GroupChatScheduler.textStateKey(source.state()))),
                "Scheduling and trigger status must reflect the observed source");
        int first = sourceFirst(page);
        int height = layout(page, "rowHeight");
        int start = layout(page, "rowsTop");
        int bottom = layout(page, "contentViewHeight");
        int offset = layout(page, "scrollOffset");
        int trigger = start + 11 * height - offset;
        int top = start + first * height - offset;
        // Each observation captures the same product status at its two render sites.
        String triggerFile = CHECK + "-" + name + "-trigger";
        if (!receipts.contains(triggerFile)) {
            if (!positionScheduling(page, 11)) return false;
            require(layout(page, "autonomyRows") > 11 && trigger >= start && trigger + height <= bottom,
                    "Trigger status row is clipped");
            capture(page, triggerFile, Map.of("group", group.id(), "route", name, "state", source.state(),
                    "status", status, "triggerRowY", trigger, "sessionMatched", true));
            receipts.add(triggerFile);
            return false;
        }
        if (!positionScheduling(page, first)) return false;
        require(top >= start && top + sourceRows(page) * height <= bottom, "Sponsor section is clipped");
        String file = CHECK + "-" + name;
        var details = new java.util.LinkedHashMap<String, Object>(Map.of("group", group.id(), "route", name,
                "source", source, "status", status, "labels", labels, "sectionY", top,
                "sessionMatched", true, "loopbackRequests", 0));
        if (cleanupReturned) {
            details.put("groupLedgerEntries", 0);
            details.put("syntheticCredentialsCleared", true);
            details.put("routeTrace", receipts());
        }
        capture(page, file, details);
        receipts.add(file);
        return true;
    }

    private static boolean openPayment(GroupChatPage page) throws ReflectiveOperationException {
        return clickSchedulingRow(page, sourceFirst(page) + sourceRows(page) - 1,
                layout(page, "pad") + layout(page, "rowWidth") / 2);
    }

    private static int sourceFirst(GroupChatPage page) throws ReflectiveOperationException {
        return layout(page, "rowCount") - layout(page, "idleQuotaRows") - sourceRows(page);
    }

    private static int sourceRows(GroupChatPage page) throws ReflectiveOperationException {
        return field(page.getClass(), null, "SPONSOR_SOURCE_ROWS", Integer.class);
    }

    private PhonePage paymentPage(Minecraft mc, IPhonePage current) throws ReflectiveOperationException {
        require(current != null && current.getClass().getName().equals(
                        "com.huhutalk.phone.pages.GroupDialoguePaymentPage")
                        && group.id().equals(field(current, "group", UUID.class))
                        && mc.getConnection() != null
                        && mc.getConnection() == field(current, "connection", Object.class),
                "Source configuration did not open the existing payment page for this group and session");
        return PhonePage.class.cast(current);
    }

    private void paymentShot(PhonePage page, String name, Receipt receipt) throws ReflectiveOperationException {
        var sponsor = receipt.sponsor();
        String file = CHECK + "-" + name;
        capture(page, file, Map.of("group", group.id(), "sessionMatched", true, "exchange", receipt.exchange(),
                "source", sponsor.textSource(), "sponsorVersion", sponsor.version(), "enabled", sponsor.enabled(),
                "limit", sponsor.dailyLimit(), "used", sponsor.used()));
        receipts.add(file);
    }

    private static boolean clickPaymentRow(PhonePage page, String label) throws ReflectiveOperationException {
        var formLayout = method(page.getClass(), "sponsorLayout").invoke(page);
        var rows = (List<?>) method(formLayout.getClass(), "rows").invoke(formLayout);
        Object target = null;
        for (Object row : rows) {
            if (!label.equals(field(row, "label", java.util.function.Supplier.class).get())) continue;
            if (method(row.getClass(), "action").invoke(row) == null
                    || !(boolean) method(row.getClass(), "enabled").invoke(row)) continue;
            target = row;
        }
        require(target != null, "Payment page is missing action " + label);
        int y = layout(target, "y") + layout(target, "height") / 2;
        int bottom = layout(page, "contentViewHeight");
        if (y < 0 || y >= bottom) {
            int before = layout(page, "scrollOffset");
            scroll(page, 0, bottom, y < 0 ? 1 : -1);
            require(layout(page, "scrollOffset") != before, "Unable to reveal payment action " + label);
            return false;
        }
        clickContent(page, width() / 2, y);
        return true;
    }

    static final class Fixture {
        private final ServerPlayer owner;
        private final HttpServer listener;
        private final AtomicInteger requests = new AtomicInteger();

        private Fixture(ServerPlayer owner, HttpServer listener) {
            this.owner = owner;
            this.listener = listener;
        }

        static Fixture install(ServerPlayer owner) throws IOException {
            require(GroupChatScheduler.paymentConnection(owner), "Fixture needs the authenticated integrated owner");
            var storage = world(owner.server).resolve("s03-synthetic-payments-" + UUID.randomUUID());
            var listener = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            var fixture = new Fixture(owner, listener);
            try {
                listener.createContext("/", exchange -> {
                    fixture.requests.incrementAndGet();
                    try (exchange) {
                        exchange.sendResponseHeaders(503, -1);
                    }
                });
                listener.start();
                var endpoint = URI.create("http://127.0.0.1:" + listener.getAddress().getPort());
                GroupPayerSmokeAccess.install(owner.server, new GroupPayerSmokePayments(storage, owner, endpoint));
                return fixture;
            } catch (IOException | RuntimeException failure) {
                fixture.close();
                throw failure;
            }
        }

        void restore(UUID group) {
            try {
                var payments = GroupChatScheduler.payments(owner.server);
                boolean member = GroupChatScheduler.paymentGroupMember(owner, group);
                require(member, "Integrated owner left the sponsor fixture group");
                var sponsor = payments.sponsorStatus(owner, group, member);
                require(sponsor.enabled() && sponsor.own() && sponsor.dailyLimit() == LIMIT
                                && READY.equals(sponsor.textSource()), "Fixture sponsor changed before cleanup");
                require(payments.ledger().stream().noneMatch(entry -> group.equals(entry.group())),
                        "Sponsor status acceptance produced group ledger entries");
                require(payments.changeLegacySponsor(owner, group, member, sponsor.version(), 0),
                        "Could not clear the isolated sponsor binding");
                payments.clear(owner, Slot.LLM);
                payments.clear(owner, Slot.TTS);
                var restored = payments.sponsorStatus(owner, group, member);
                require(DISABLED.equals(restored.textSource()) && !restored.enabled() && !restored.paused(),
                        "Isolated sponsor source was not restored");
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }

        void close() {
            listener.stop(0);
        }
    }
}
