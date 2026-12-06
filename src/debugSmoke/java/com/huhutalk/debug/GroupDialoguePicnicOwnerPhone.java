package com.huhutalk.debug;

import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.back;
import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.click;
import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.clickContent;
import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.clickGroupSetting;
import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.clickSchedulingRow;
import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.field;
import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.layout;
import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.method;
import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.scroll;
import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.width;

import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.core.social.GroupActivity;
import com.huhutalk.core.social.GroupChatService.OutingPolicy;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.huhutalk.network.GroupOutingPayloads.Action;
import com.huhutalk.network.GroupOutingPayloads.Phase;
import com.huhutalk.network.GroupOutingPayloads.Plan;
import com.huhutalk.network.GroupOutingPayloads.Request;
import com.huhutalk.network.GroupOutingPayloads.Result;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.GroupChatPage;
import com.huhutalk.phone.pages.GroupOutingPage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.neoforged.neoforge.network.PacketDistributor;

final class GroupDialoguePicnicOwnerPhone {
    static final String CHECK = "group-picnic-owner-phone";
    private static final String WAITING_FRAME = "group-picnic-owner-waiting.png";
    private static final String ACTIVE_FRAME = "group-picnic-owner-active.png";

    private enum Route { OPEN, CHAT, SETTINGS, DIRECT, DRAFT, SAVE, VERIFY, MANAGE, SCHEDULE, OUTING, READY }

    private final ConcurrentLinkedQueue<Result> ownerResults = new ConcurrentLinkedQueue<>();
    private final Map<UUID, Result> peerResults = new ConcurrentHashMap<>();
    private final Map<String, Object> evidence = new LinkedHashMap<>();
    private Route route = Route.OPEN;
    private IPhonePage drawnPage;
    private Plan drawnPlan;
    private GroupChatPage groupPage;
    private GroupOutingPage directPage;
    private GroupOutingPage page;
    private Request draftSave;
    private Request peerRead, peerApproval, approve, recall;
    private Result peerReadReceipt, peerApprovalReceipt;
    private GroupActivity.Plan firstApproved;
    private boolean replayConfirmed;
    private Result recallReceipt;

    void receive(CustomPacketPayload packet) {
        if (packet instanceof Result result) peerResults.put(result.id(), result);
    }

    ChannelInboundHandlerAdapter observeOwnerResults() {
        return new ChannelInboundHandlerAdapter() {
            @Override public void channelRead(ChannelHandlerContext context, Object packet) {
                recordOwnerResult(packet);
                context.fireChannelRead(packet);
            }
        };
    }

    private void recordOwnerResult(Object packet) {
        switch (packet) {
            case ClientboundBundlePacket bundle -> bundle.subPackets().forEach(this::recordOwnerResult);
            case ClientboundCustomPayloadPacket custom when custom.payload() instanceof Result result ->
                    ownerResults.add(result);
            default -> { }
        }
    }

    private Result takeOwnerResult(Request request) {
        for (var result : ownerResults) {
            if (request.id().equals(result.id()) && ownerResults.remove(result)) return result;
        }
        return null;
    }

    void observeDraw() {
        if (!PhoneOverlay.isFloatingScreen() || PhoneOverlay.hasActiveAnimation()) return;
        drawnPage = PhoneOverlay.getCurrentPage();
        try {
            drawnPlan = drawnPage instanceof GroupOutingPage outing ? field(outing, "plan", Plan.class) : null;
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot observe the rendered outing page", failure);
        }
    }

    boolean open(Group group, OutingPolicy original, long originalVersion)
            throws ReflectiveOperationException {
        if (route == Route.READY) return true;
        if (!PhoneOverlay.isVisible()) {
            PhoneOverlay.toggle();
            return false;
        }
        if (!PhoneOverlay.isOperatingPhone() || PhoneOverlay.hasActiveAnimation()) return false;

        var current = PhoneOverlay.getCurrentPage();
        if (current != drawnPage) return false;
        switch (route) {
            case OPEN -> {
                groupPage = (GroupChatPage) method(GroupChatPage.class, "chat", Group.class).invoke(null, group);
                PhoneOverlay.pushPage(groupPage);
                route = Route.CHAT;
            }
            case CHAT -> {
                require(current == groupPage, "Wrong real group phone page");
                click(width() - layout(groupPage, "rowHeight") / 2, layout(groupPage, "topBarHeight") / 2);
                route = Route.SETTINGS;
            }
            case SETTINGS -> {
                if (!(current instanceof GroupChatPage settings) || !view(settings, "MEMBERS")
                        || !clickGroupSetting(settings, "outing_title")) return false;
                route = Route.DIRECT;
            }
            case DIRECT -> {
                if (!(current instanceof GroupOutingPage outing) || !idle(outing)) return false;
                directPage = outing;
                require(original.equals(field(outing, "saved", OutingPolicy.class)),
                        "The real phone read a different outing policy");
                if (!clickRow(outing, tr("outing_interval", original.intervalSeconds()), true)) return false;
                route = Route.DRAFT;
            }
            case DRAFT -> {
                if (!idle(directPage) || !clickRow(directPage, tr("outing_apply"), false)) return false;
                draftSave = pending(directPage);
                require(draftSave.action() == Action.SAVE && draftSave.group().equals(group.id())
                        && draftSave.version() == originalVersion
                        && draftSave.policy().equals(new OutingPolicy(original.enabled(), original.maids(),
                        original.maxParticipants(), original.maxDistance(), original.maxSeconds(),
                        original.intervalSeconds() + 10, original.pauseWork())),
                        "Wrong actual phone policy update");
                route = Route.SAVE;
            }
            case SAVE -> {
                if (!idle(directPage) || !draftSave.policy().equals(field(directPage, "saved", OutingPolicy.class)))
                    return false;
                long savedVersion = field(directPage, "version", Long.class);
                require(savedVersion > draftSave.version(), "Phone save did not advance actual policy version");
                evidence.put("directGroupSettings", Map.of("request", draftSave, "readBackVersion", savedVersion,
                        "readBack", field(directPage, "saved", OutingPolicy.class)));
                back();
                route = Route.VERIFY;
            }
            case VERIFY -> {
                if (!(current instanceof GroupChatPage settings) || !view(settings, "MEMBERS")
                        || !clickGroupSetting(settings, "manage")) return false;
                route = Route.MANAGE;
            }
            case MANAGE -> {
                if (!(current instanceof GroupChatPage settings)
                        || !"MANAGE".equals(field(settings, "settingsView", Enum.class).name())
                        || !clickGroupSetting(settings, "scheduling")) return false;
                route = Route.SCHEDULE;
            }
            case SCHEDULE -> {
                if (!(current instanceof GroupChatPage scheduling) || !view(scheduling, "SCHEDULING")
                        || !clickSchedulingRow(scheduling, 0, width() / 2)) return false;
                route = Route.OUTING;
            }
            case OUTING -> {
                if (!(current instanceof GroupOutingPage outing) || outing == directPage || !idle(outing)
                        || !draftSave.policy().equals(field(outing, "saved", OutingPolicy.class))) return false;
                page = outing;
                evidence.put("unifiedGroupScheduling", Map.of("group", group.id(), "readBack",
                        field(outing, "saved", OutingPolicy.class), "version", field(outing, "version", Long.class)));
                route = Route.READY;
            }
            case READY -> { }
        }
        return route == Route.READY;
    }

    void allowApproval(DiamondCoopLocalPlayer peer, UUID group, GroupActivity.Plan proposal, boolean waited)
            throws IOException, ReflectiveOperationException {
        if (approve != null || proposal == null || !waited) return;
        long proposedAt = proposal.outingOrigin().proposedAt();
        if (peerRead == null) {
            peerRead = new Request(UUID.randomUUID(), group, Action.READ, -1, null, null, -1);
            peerApproval = new Request(UUID.randomUUID(), group, Action.APPROVE, -1, null, proposal.id(), proposedAt);
            peer.sendPayload(peerRead);
            peer.sendPayload(peerApproval);
            return;
        }
        if (peerReadReceipt == null) peerReadReceipt = peerResults.remove(peerRead.id());
        if (peerApprovalReceipt == null) peerApprovalReceipt = peerResults.remove(peerApproval.id());
        if (peerReadReceipt == null || peerApprovalReceipt == null) return;
        require(peerReadReceipt.status() == Status.OK && group.equals(peerReadReceipt.group())
                        && peerReadReceipt.plan() == null && peerReadReceipt.policy() == null
                        && peerApprovalReceipt.status() == Status.DENIED && group.equals(peerApprovalReceipt.group()),
                "Non-owner member saw owner-only details or approved the plan");
        var plan = visiblePlan(Phase.WAITING_APPROVAL, proposal.id(), proposedAt);
        if (plan == null) return;
        require(plan.mayApprove() && plan.seconds() > 0 && !plan.mayRecall(),
                "Owner phone did not show a pending proposal with an expiry");
        capture(WAITING_FRAME);
        if (!clickRow(page, tr("outing_approve"), false)) return;
        approve = pending(page);
        requireAction(approve, Action.APPROVE, group, plan);
        evidence.put("peerRead", peerReadReceipt);
        evidence.put("peerDenied", peerApprovalReceipt);
        evidence.put("pendingFrame", WAITING_FRAME);
        evidence.put("waitingPlan", plan);
        evidence.put("approveRequest", approve);
    }

    void observeApproval(GroupActivity.Plan proposal, GroupActivity.Plan actual) {
        if (approve == null || actual == null || actual.outingOrigin().ownerApprovedAt() == null) return;
        long approvedAt = actual.outingOrigin().ownerApprovedAt();
        require(actual.id().equals(proposal.id()) && actual.outingOrigin().proposedAt() == proposal.outingOrigin().proposedAt()
                        && approvedAt > proposal.startsAt() && actual.startsAt() == approvedAt + 30
                        && actual.endsAt() - actual.startsAt() == proposal.endsAt() - proposal.startsAt(),
                "Approval did not preserve the original plan or start a fresh countdown");
        if (firstApproved != null) {
            require(firstApproved.equals(actual), "Approval replay changed the durable plan or clock");
            if (!replayConfirmed) {
                var receipt = takeOwnerResult(approve);
                if (receipt == null) return;
                verifyApprovalResult(receipt, actual);
                evidence.put("approveReplayReceipt", receipt);
                replayConfirmed = true;
            }
            return;
        }
        var first = takeOwnerResult(approve);
        if (first == null) return;
        verifyApprovalResult(first, actual);
        firstApproved = actual;
        evidence.put("approvedPlan", actual);
        evidence.put("firstApproveReceipt", first);
        PacketDistributor.sendToServer(approve);
    }

    private static void verifyApprovalResult(Result receipt, GroupActivity.Plan actual) {
        require(receipt.status() == Status.OK && receipt.group().equals(actual.groupId())
                        && receipt.plan() != null && receipt.plan().id().equals(actual.id())
                        && receipt.plan().proposedAt() == actual.outingOrigin().proposedAt()
                        && !receipt.plan().mayApprove(), "Owner approval was not acknowledged");
    }

    boolean approvedAndReplayed() { return replayConfirmed; }

    void recall(UUID group, GroupActivity.Plan actual) throws IOException, ReflectiveOperationException {
        if (recall != null) return;
        var plan = visiblePlan(Phase.ACTIVE, actual.id(), actual.outingOrigin().proposedAt());
        if (plan == null) return;
        require(plan.mayRecall() && !plan.mayApprove(), "Active outing phone affordance differs");
        capture(ACTIVE_FRAME);
        if (!clickRow(page, tr("outing_recall"), false)) return;
        recall = pending(page);
        requireAction(recall, Action.RECALL, group, plan);
        evidence.put("activeFrame", ACTIVE_FRAME);
        evidence.put("activePlan", plan);
        evidence.put("recallRequest", recall);
    }

    boolean recallSent() { return recall != null; }

    boolean verifyReturn() throws ReflectiveOperationException {
        if (recall == null || !idle(page) || drawnPage != page || drawnPlan != null
                || field(page, "plan", Plan.class) != null) return false;
        if (recallReceipt == null) recallReceipt = takeOwnerResult(recall);
        if (recallReceipt == null) return false;
        require(recallReceipt.status() == Status.OK && recallReceipt.group().equals(recall.group()),
                "Real phone recall was not acknowledged");
        evidence.put("recallReceipt", recallReceipt);
        evidence.put("returned", true);
        return true;
    }

    Map<String, Object> evidence() { return Map.copyOf(evidence); }

    private Plan visiblePlan(Phase expected, UUID id, long proposedAt) throws ReflectiveOperationException {
        if (PhoneOverlay.getCurrentPage() != page || drawnPage != page || drawnPlan == null
                || drawnPlan.phase() != expected || !idle(page) || PhoneOverlay.hasActiveAnimation()) return null;
        var live = field(page, "plan", Plan.class);
        if (live == null || live.phase() != expected || !live.id().equals(id) || live.proposedAt() != proposedAt
                || !drawnPlan.id().equals(id) || drawnPlan.proposedAt() != proposedAt) return null;
        return live;
    }

    private static void requireAction(Request request, Action action, UUID group, Plan plan) {
        require(request != null && request.action() == action && request.group().equals(group)
                        && request.plan().equals(plan.id()) && request.proposedAt() == plan.proposedAt(),
                "Phone action mismatched actual group/proposal");
    }

    private static boolean clickRow(GroupOutingPage page, String label, boolean stepRight)
            throws ReflectiveOperationException {
        var rows = (List<?>) method(GroupOutingPage.class, "rows").invoke(page);
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            if (!label.equals(method(row.getClass(), "text").invoke(row))) continue;
            int rowHeight = layout(page, "rowHeight");
            int viewHeight = layout(page, "contentViewHeight");
            int y = i * rowHeight + rowHeight / 2 - layout(page, "scrollOffset");
            if (y < 0 || y >= viewHeight) {
                scroll(page, 0, viewHeight, y < 0 ? 1 : -1);
                return false;
            }
            int x = stepRight ? width() - layout(page, "inset") - layout(page, "stepWidth") / 2 : width() / 2;
            clickContent(page, x, y);
            return true;
        }
        throw new IllegalStateException("Actual outing phone page omitted row " + label);
    }

    private static Request pending(GroupOutingPage page) throws ReflectiveOperationException {
        return field(page, "pending", Request.class);
    }

    private static boolean idle(GroupOutingPage page) throws ReflectiveOperationException {
        return Boolean.TRUE.equals(method(GroupOutingPage.class, "idle").invoke(page));
    }

    private static boolean view(GroupChatPage page, String view) throws ReflectiveOperationException {
        return view.equals(field(page, "view", Enum.class).name());
    }

    private static String tr(String key, Object... args) {
        return PhoneText.tr("gui.huhutalk.group_chat." + key, args);
    }

    private static void capture(String file) throws IOException {
        var mc = Minecraft.getInstance();
        var path = Path.of(System.getProperty("huhutalk.acceptanceOutput")).resolve(file);
        Files.createDirectories(path.getParent());
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            require(image != null, "No real rendered outing frame");
            image.writeToFile(path);
            require(Files.size(path) > 0, "Rendered outing frame is empty");
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}

