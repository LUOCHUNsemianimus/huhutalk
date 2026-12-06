package com.huhutalk.debug;

import com.huhutalk.client.chat.GroupInboxClient;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.core.social.GroupPayerSmokeAccess;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.GroupChatPage;
import com.huhutalk.phone.pages.MessageListPage;
import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.*;

final class GroupPhoneLegacyCreationScenario {
    static final String CHECK = "g04-legacy-create-greeting-phone";
    static final List<String> SHOTS = List.of("g04-legacy-default", "g04-legacy-opt-in");

    private enum Phase { OPEN, CREATE, NAME, SELECT, SUBMIT, VERIFY, COMPLETE }

    private Phase phase = Phase.OPEN;
    private boolean optedIn;
    private CompletableFuture<Boolean> stored;

    boolean tick(Minecraft mc, Actor maid) throws ReflectiveOperationException {
        var page = PhoneOverlay.getCurrentPage();
        switch (phase) {
            case OPEN -> {
                if (!(page instanceof MessageListPage inbox)) return false;
                var session = GroupInboxClient.class.getDeclaredField("session");
                session.setAccessible(true);
                Object negotiatedInbox = session.get(null);
                try {
                    // Simulate a peer without the newer inbox while retaining the live CREATE channels.
                    session.set(null, null);
                    require(!GroupInboxClient.available() && GroupChatPage.available(),
                            "Only the newer inbox should be unavailable");
                    int bar = layout(inbox, "topBarHeight");
                    click(width() - bar / 2, bar / 2);
                } finally {
                    session.set(null, negotiatedInbox);
                }
                require(isView(PhoneOverlay.getCurrentPage(), "GROUPS"), "Inbox did not open its compatibility group list");
                phase = Phase.CREATE;
            }
            case CREATE -> {
                if (!isView(page, "GROUPS")) return false;
                var list = (GroupChatPage) page;
                if (field(list, "pending", Request.class) != null) return false;
                clickContent(list, width() / 4, controlY(list));
                require(isView(PhoneOverlay.getCurrentPage(), "CREATE"), "Legacy group list did not open CREATE");
                phase = Phase.NAME;
            }
            case NAME -> {
                if (!isView(page, "CREATE")) return false;
                var picker = (GroupChatPage) page;
                if (field(picker, "pending", Request.class) != null) return false;
                require(!field(picker, "createGreeting", Boolean.class), "Legacy greeting was preselected");
                clickContent(picker, width() / 2, layout(picker, "pad") + 3);
                searchFor(mc, name());
                phase = Phase.SELECT;
            }
            case SELECT -> {
                var picker = (GroupChatPage) page;
                int index = indexOf(members(picker, "visibleCandidates"), maid);
                if (index < 0) return false;
                clickRow(picker, "rowsTop", index);
                require(field(picker, "selected", Set.class).equals(Set.of(maid)), "Legacy CREATE lost the selected maid");
                if (optedIn) clickContent(picker, width() / 2,
                        layout(picker, "createGreetingY") + layout(picker, "rowHeight") / 2);
                require(field(picker, "createGreeting", Boolean.class) == optedIn,
                        "Legacy greeting did not follow the user's toggle");
                capture(picker, SHOTS.get(optedIn ? 1 : 0), Map.of("entry", "CREATE", "greetingSelected", optedIn));
                phase = Phase.SUBMIT;
            }
            case SUBMIT -> {
                var picker = (GroupChatPage) page;
                clickContent(picker, width() / 2, controlY(picker));
                var submitted = field(picker, "pending", Request.class);
                require(submitted != null && submitted.action() == Action.CREATE && submitted.text().equals(name())
                                && submitted.selected().equals(List.of(maid)),
                        "Legacy confirmation did not send CREATE with the named group and selected maid");
                phase = Phase.VERIFY;
            }
            case VERIFY -> {
                if (!isView(page, "CHAT")) return false;
                var chat = (GroupChatPage) page;
                var group = field(chat, "group", Group.class);
                require(group.name().equals(name()) && group.member(maid) != null
                                && group.member(Actor.player(mc.player.getUUID())) != null,
                        "Legacy CREATE did not return the group and selected maid");
                if (stored == null) {
                    var server = mc.getSingleplayerServer();
                    stored = server.submit(() -> {
                        try {
                            return GroupPayerSmokeAccess.creationGreeting(server, group.id());
                        } catch (IOException failure) {
                            throw new UncheckedIOException(failure);
                        }
                    });
                }
                if (!stored.isDone()) return false;
                require(stored.join() == optedIn, "Server did not persist the explicit legacy greeting value");
                if (optedIn) {
                    phase = Phase.COMPLETE;
                    return true;
                }
                back();
                require(isView(PhoneOverlay.getCurrentPage(), "GROUPS"), "Legacy group list is missing after Back");
                optedIn = true;
                stored = null;
                phase = Phase.CREATE;
            }
            case COMPLETE -> { return true; }
        }
        return false;
    }

    private String name() {
        return optedIn ? "Legacy greeting selected" : "Legacy greeting default";
    }

    private static boolean isView(Object page, String view) throws ReflectiveOperationException {
        return page instanceof GroupChatPage && field(page, "view", Enum.class).name().equals(view);
    }

    private static int controlY(GroupChatPage page) throws ReflectiveOperationException {
        return layout(page, "pad") + layout(page, "inputHeight") + layout(page, "rowHeight") / 2;
    }
}
