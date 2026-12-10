package com.huhutalk.debug;

import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.*;

import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.TextProfileSnapshot;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.GroupPayerSmokeAccess;
import com.huhutalk.core.social.SocialPolicyStore.WorldPolicy;
import com.huhutalk.core.social.SocialSettingsService;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.SponsorStatus;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.network.GroupAutonomyPayloads.CadenceRequest;
import com.huhutalk.network.GroupAutonomyPayloads.CadenceSnapshot;
import com.huhutalk.network.GroupAutonomyPayloads.HighRequest;
import com.huhutalk.network.GroupTextSchedulingPayloads;
import com.huhutalk.network.GroupAutonomyPayloads.HighSnapshot;
import com.huhutalk.network.SocialSettingsPayloads.BudgetRequest;
import com.huhutalk.network.SocialSettingsPayloads.Field;
import com.huhutalk.network.SocialSettingsPayloads.Request;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.GroupChatPage;
import com.huhutalk.phone.pages.GroupOutingPage;
import com.huhutalk.phone.pages.MainPage;
import com.huhutalk.phone.pages.SettingsAppPage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.Font;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

final class GroupDialogueHighBudgetDisplayScenario {
    static final String CHECK = "group-high-budget-effective-display";
    private static final List<String> CASES = List.of("finite", "world-paused", "sponsor-paused", "unlimited");
    private static final List<String> KEYS = List.of("high_preset_budget", "world_budget_title",
            "world_budget", "sponsor_budget_title", "sponsor_budget");
    private enum Step { OPEN, CHAT, MEMBERS, MANAGE, READ, ENABLED, DESKTOP, SETTINGS, PICK, DONE }
    private record Budget(String state, long used, long limit) {}
    private record Audit(WorldPolicy world, Budget worldBudget, SponsorStatus sponsor, Budget sponsorBudget,
                         HighSnapshot high, CadenceSnapshot cadence, TextProfileSnapshot scheduling) {}

    private final MinecraftServer server;
    private final UUID host, groupId;
    private final Map<String, Object> evidence = new LinkedHashMap<>();
    private final CompletableFuture<Group> group;
    private CompletableFuture<Audit> audit;
    private Audit original;
    private IPhonePage drawn;
    private Step step = Step.OPEN;
    private int sample;

    GroupDialogueHighBudgetDisplayScenario(MinecraftServer server, UUID host, UUID groupId) {
        this.server = server;
        this.host = host;
        this.groupId = groupId;
        group = server.submit(() -> {
            try {
                var actual = GroupPayerSmokeAccess.persistedGroup(server, groupId);
                require(server.getPlayerList().getPlayer(host).hasPermissions(2), "World budget requires the authorized host");
                original = inspect();
                require(original.sponsor().own() && original.sponsor().enabled()
                        && !original.sponsor().unlimited() && !original.sponsor().paused(),
                        "SETUP did not establish the finite sponsor");
                applyWorld(original.world().withBudget(original.world().dailyLimit(), false, false));
                return actual;
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        });
    }

    void observeDraw() {
        if (PhoneOverlay.isFloatingScreen() && !PhoneOverlay.hasActiveAnimation()) drawn = PhoneOverlay.getCurrentPage();
    }

    boolean tick(Minecraft mc) throws IOException {
        try {
            return tickPhone(mc);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot exercise the real high budget page", failure);
        }
    }

    private static int highToggleRow(GroupChatPage page) throws ReflectiveOperationException {
        int outing = Boolean.TRUE.equals(method(GroupOutingPage.class, "available").invoke(null)) ? 1 : 0;
        var participation = (List<?>) method(GroupChatPage.class, "schedulingParticipationRows").invoke(page);
        return outing + layout(page, "historyRows") + layout(page, "autonomyRows")
                + layout(page, "textProfileRows") + participation.size() + layout(page, "legacySchedulingRows") + 2;
    }

    private boolean tickPhone(Minecraft mc) throws IOException, ReflectiveOperationException {
        if (!group.isDone() || audit != null && !audit.isDone()) return false;
        Group actual = group.join();
        if (!PhoneOverlay.isVisible()) {
            PhoneOverlay.toggle();
            return false;
        }
        if (!PhoneOverlay.isOperatingPhone() || PhoneOverlay.hasActiveAnimation()) return false;
        var page = PhoneOverlay.getCurrentPage();
        if (page == null || page != drawn) return false;
        switch (step) {
            case OPEN -> {
                evidence.put("original", original);
                PhoneOverlay.pushPage(GroupChatPage.class.cast(
                        method(GroupChatPage.class, "chat", Group.class).invoke(null, actual)));
                advance(Step.CHAT);
            }
            case CHAT -> {
                click(width() - layout(page, "rowHeight") / 2, layout(page, "topBarHeight") / 2);
                advance(Step.MEMBERS);
            }
            case MEMBERS, MANAGE -> {
                if (!(page instanceof GroupChatPage settings)) return false;
                if (step == Step.MEMBERS && clickGroupSetting(settings, "manage")) advance(Step.MANAGE);
                else if (step == Step.MANAGE && clickGroupSetting(settings, "scheduling")) advance(Step.READ);
            }
            case DESKTOP -> {
                if (!(page instanceof MainPage)) {
                    back();
                    drawn = null;
                    return false;
                }
                var slot = MainPage.desktopSlots().stream().filter(entry -> MainPage.KEY_SETTINGS.equals(entry.key))
                        .findFirst().orElseThrow();
                var icon = MainPage.appIconCenterScreen(slot.slot);
                require(icon != null, "Missing phone settings icon");
                clickLocal(icon[0] - PhoneOverlay.getPhoneX(), icon[1] - PhoneOverlay.getPhoneY());
                advance(Step.SETTINGS);
            }
            case SETTINGS -> {
                if (!(page instanceof SettingsAppPage settings)) return false;
                String title = field(settings, "titleKey", String.class);
                boolean root = title.equals("gui.huhutalk.settings.title");
                require(root || title.equals("gui.huhutalk.settings.autonomous"), "Unexpected settings entry");
                var geometry = method(SettingsAppPage.class, "layout", Font.class).invoke(settings, mc.font);
                int y = Integer.class.cast(method(SettingsAppPage.class, "rowY", geometry.getClass(), int.class, int.class)
                        .invoke(null, geometry, root ? 1 : 0, root ? 0 : 2))
                        + layout(settings, "rowH") / 2 - layout(settings, "scrollOffset");
                int bottom = layout(settings, "contentViewHeight");
                if (y < 0 || y >= bottom) scroll(settings, 0, bottom, y < 0 ? 1 : -1);
                else {
                    clickContent(settings, width() / 2, y);
                    advance(root ? Step.SETTINGS : Step.PICK);
                }
            }
            case PICK -> {
                if (!(page instanceof GroupChatPage picker) || !field(picker, "selectForScheduling", Boolean.class)) return false;
                int index = List.copyOf(field(picker, "groups", Map.class).keySet()).indexOf(groupId);
                if (index >= 0 && clickSchedulingRow(picker, index, width() / 2)) advance(Step.READ);
            }
            case READ, ENABLED -> {
                if (!(page instanceof GroupChatPage settings)
                        || !"SCHEDULING".equals(field(settings, "view", Enum.class).name())) return false;
                require(field(settings, "group", Group.class).id().equals(groupId), "Wrong scheduling group");
                var world = projection(settings, "worldBudget");
                var sponsor = projection(settings, "sponsorBudget");
                var high = field(settings, "highSnapshot", HighSnapshot.class);
                if (world == null || sponsor == null || high == null
                        || !field(settings, "highCanEdit", Boolean.class)) return false;
                int toggle = highToggleRow(settings);
                if (sample == 0 && step == Step.READ && !high.enabled()) {
                    if (clickSchedulingRow(settings, toggle, groupScheduleSwitchCenter(settings))) advance(Step.ENABLED);
                    return false;
                }
                if (!high.enabled()) return false;
                if (audit == null) {
                    audit = submitAudit(false);
                    return false;
                }
                var current = audit.join();
                require(high.enabled() && high.effective() && high.equals(current.high()) && world.equals(current.worldBudget())
                        && sponsor.equals(current.sponsorBudget()), "Phone projection differs from server authority");
                require(original.cadence().equals(current.cadence()) && original.scheduling().equals(current.scheduling()),
                        "Enabling high changed cadence or stored text scheduling");
                require(world.used() == 0 && sponsor.used() == 0 && current.sponsor().own(),
                        "Fixture usage or sponsor ownership changed");
                var detailKeys = field(GroupChatPage.class, null, "HIGH_DETAIL_KEYS", List.class);
                int first = toggle + 2 + detailKeys.indexOf(KEYS.getFirst());
                if (!positionScheduling(settings, first)) {
                    drawn = null;
                    return false;
                }
                var labels = new LinkedHashMap<String, String>();
                for (String key : KEYS) {
                    int row = toggle + 2 + detailKeys.indexOf(key);
                    String label = String.class.cast(method(GroupChatPage.class, "highDetailText", String.class)
                            .invoke(settings, key));
                    String expected = switch (key) {
                        case "world_budget", "sponsor_budget" -> {
                            Budget budget = key.equals("world_budget") ? world : sponsor;
                            yield budget.state().equals("budget_usage")
                                    ? translate(budget.state(), budget.used(), budget.limit())
                                    : translate(budget.state());
                        }
                        default -> translate(key);
                    };
                    int height = layout(settings, "rowHeight");
                    int y = layout(settings, "rowsTop") + row * height - layout(settings, "scrollOffset");
                    int available = layout(settings, "rowWidth") - layout(settings, "pad") - PhoneText.px(4);
                    require(label.equals(expected) && y >= layout(settings, "rowsTop")
                            && y + height <= layout(settings, "contentViewHeight")
                            && label.equals(PhoneText.truncate(mc.font, label, available, PhoneText.scale(0.85f))),
                            "Budget text is clipped or incorrect: " + key);
                    labels.put(key, label);
                }
                String name = CASES.get(sample);
                String shot = CHECK + "-" + name + ".png";
                var path = Path.of(System.getProperty("huhutalk.acceptanceOutput")).resolve(shot);
                Files.createDirectories(path.getParent());
                try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                    image.writeToFile(path);
                }
                require(Files.size(path) > 0, "Budget screenshot is empty");
                evidence.put(name, Map.of("group", groupId, "server", current, "world", world, "sponsor", sponsor,
                        "labels", labels, "screenshot", shot, "entry", sample == 0 ? "chat-management" : "central-settings"));
                sample++;
                if (sample == CASES.size()) {
                    audit = restore();
                    advance(Step.DONE);
                } else {
                    audit = submitAudit(true);
                    back();
                    advance(sample == 1 ? Step.DESKTOP : Step.PICK);
                }
            }
            case DONE -> {
                evidence.put("restored", audit.join());
                return true;
            }
        }
        return false;
    }

    private CompletableFuture<Audit> submitAudit(boolean change) {
        int next = sample;
        return server.submit(() -> {
            try {
                if (change) {
                    applyWorld(original.world().withBudget(original.world().dailyLimit(), next >= 2, next == 1));
                    var owner = owner();
                    var payments = GroupChatScheduler.payments(server);
                    var sponsor = payments.sponsorStatus(owner, groupId, true);
                    if (next == 2) require(payments.changeSponsor(owner, groupId, true, sponsor.version(), 0),
                            "Sponsor pause conflict");
                    if (next == 3) {
                        require(payments.resumeSponsor(owner, groupId, true, sponsor.version()), "Sponsor resume conflict");
                        sponsor = payments.sponsorStatus(owner, groupId, true);
                        require(payments.configureSponsor(owner, groupId, true, sponsor.version(), -1),
                                "Sponsor unlimited conflict");
                    }
                }
                var current = inspect();
                require(current.worldBudget().state().equals(switch (next) {
                    case 0 -> "budget_usage";
                    case 1 -> "budget_paused";
                    default -> "budget_unlimited";
                }) && current.sponsorBudget().state().equals(switch (next) {
                    case 2 -> "budget_paused";
                    case 3 -> "budget_unlimited";
                    default -> "budget_usage";
                }), "Authority did not establish the requested budget case");
                return current;
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        });
    }

    CompletableFuture<Audit> restore() {
        return server.submit(() -> {
            if (original == null) return null;
            try {
                try {
                    applyWorld(original.world());
                } finally {
                    var owner = owner();
                    var payments = GroupChatScheduler.payments(server);
                    var sponsor = payments.sponsorStatus(owner, groupId, true);
                    if (sponsor.paused()) {
                        require(payments.resumeSponsor(owner, groupId, true, sponsor.version()), "Sponsor restore resume conflict");
                        sponsor = payments.sponsorStatus(owner, groupId, true);
                    }
                    if (sponsor.unlimited() || sponsor.dailyLimit() != original.sponsor().dailyLimit()) {
                        require(payments.configureSponsor(owner, groupId, true, sponsor.version(),
                                original.sponsor().dailyLimit()), "Sponsor restore conflict");
                    }
                }
                var restored = inspect();
                require(restored.world().equals(original.world())
                        && restored.sponsorBudget().equals(original.sponsorBudget()) && restored.sponsor().own(),
                        "Budget restoration readback differs from original");
                return restored;
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        });
    }

    private ServerPlayer owner() { return server.getPlayerList().getPlayer(host); }

    private void applyWorld(WorldPolicy target) throws IOException {
        var store = SpaceService.socialPolicy(server);
        if (store.world().dailyLimit() != target.dailyLimit() || store.world().unlimited() != target.unlimited()) {
            writeWorld(target.unlimited() ? Field.WORLD_UNLIMITED : Field.DAILY_LIMIT,
                    target.unlimited() ? 0 : target.dailyLimit());
        }
        if (store.world().budgetPaused() != target.budgetPaused()) {
            writeWorld(Field.WORLD_BUDGET_PAUSED, target.budgetPaused() ? 1 : 0);
        }
        require(store.world().equals(target), "World authority rejected budget change");
    }

    private void writeWorld(Field field, int value) {
        var owner = owner();
        SocialSettingsService.handleBudget(owner, new BudgetRequest(new Request(UUID.randomUUID(),
                owner.level().dimension().location(), "", field, value)));
    }

    private Audit inspect() throws IOException {
        var owner = owner();
        var store = SpaceService.socialPolicy(server);
        var world = store.world();
        var sponsor = GroupChatScheduler.payments(server).sponsorStatus(owner, groupId, true);
        var high = GroupChatService.highBudget(owner, new HighRequest(UUID.randomUUID(), groupId, null, null));
        var cadence = GroupChatService.cadence(owner, new CadenceRequest(
                UUID.randomUUID(), groupId, null, null));
        var scheduling = GroupChatService.textScheduling(owner, new GroupTextSchedulingPayloads.Request(
                UUID.randomUUID(), groupId, null, null));
        require(high.canEdit() && high.snapshot() != null && cadence.snapshot() != null
                && scheduling.snapshot() != null, "Missing authorized scheduling audit");
        return new Audit(world, new Budget(world.budgetPaused() ? "budget_paused"
                : world.activity() == Activity.OFF ? "budget_activity_off"
                : world.unlimited() ? "budget_unlimited" : "budget_usage",
                store.usedToday(System.currentTimeMillis()), world.dailyLimit()), sponsor,
                new Budget(sponsor.paused() ? "budget_paused" : sponsor.unlimited() ? "budget_unlimited" : "budget_usage",
                        sponsor.used(), sponsor.dailyLimit()), high.snapshot(), cadence.snapshot(), scheduling.snapshot());
    }

    private static Budget projection(GroupChatPage page, String name) throws ReflectiveOperationException {
        Object budget = field(page, name, Object.class);
        if (budget == null) return null;
        return new Budget(field(budget, "state", String.class), field(budget, "used", Number.class).longValue(),
                field(budget, "limit", Number.class).longValue());
    }

    private static String translate(String key, Object... args) {
        return net.minecraft.network.chat.Component.translatable("gui.huhutalk.group_chat." + key, args).getString();
    }

    private void advance(Step next) {
        step = next;
        drawn = null;
    }

    Map<String, Object> evidence() { return Map.copyOf(evidence); }

    static List<String> artifacts() {
        var paths = new java.util.ArrayList<String>();
        paths.add("payer-requests.json");
        CASES.forEach(name -> paths.add(CHECK + "-" + name + ".png"));
        return List.copyOf(paths);
    }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new IllegalStateException(detail);
    }
}
