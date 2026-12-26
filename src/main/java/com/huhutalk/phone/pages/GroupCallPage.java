package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhoneList;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.render.CallIcon;
import com.huhutalk.client.render.PlayerCallRemoteVideoTexture;
import com.huhutalk.client.render.PlayerCallVideoCapture;
import com.huhutalk.client.voice.GroupVideoClient;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.common.voice.GroupVideoLayout;
import com.huhutalk.network.GroupVideoPayloads.Action;
import com.huhutalk.network.GroupVideoPayloads.Snapshot;
import com.huhutalk.network.GroupVideoPayloads.Status;
import com.huhutalk.phone.PhoneOverlay;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

public final class GroupCallPage extends PhonePage {
    private enum Control {
        START_VOICE("voice"), START_VIDEO("video"), JOIN("join"), DECLINE("decline"),
        PREVIOUS("previous"), NEXT("next"), MIC_OFF("mute"), MIC_ON("unmute"),
        SOUND_OFF("speaker_off"), SOUND_ON("speaker_on"), CAMERA("switch_camera"),
        IDLE_ON("idle_on"), IDLE_OFF("idle_off"), IDLE_ONCE("idle_once"), IDLE_TWICE("idle_twice"),
        TRANSCRIPT("transcript"), SPEECH_SETTINGS("speech_settings"), CANCEL_SPEECH("cancel_speech"),
        MAIDS("manage_maids"), RETURN("return_to_call"), MORE("more_controls"), CLOSE_MORE("return_to_call"),
        MINIMIZE("minimize"), LEAVE("leave"), END("end_call");

        final String key;
        Control(String key) { this.key = key; }
    }

    private final Group group;
    private final Control preferredStart;
    private final List<Member> candidates;
    private final LinkedHashSet<UUID> selection = new LinkedHashSet<>();
    private boolean managingMaids;
    private boolean moreControls;
    private int page;
    private long displayedSecond = -1;
    private long pendingUntil;

    GroupCallPage(Group group) {
        this(group, null);
    }

    GroupCallPage(Group group, boolean voice) {
        this(group, voice ? Control.START_VOICE : Control.START_VIDEO);
    }

    private GroupCallPage(Group group, Control preferredStart) {
        this.group = group;
        this.preferredStart = preferredStart;
        UUID self = self();
        candidates = group.members().stream()
                .filter(member -> member.actor().kind() == Kind.PLAYER
                        ? !member.actor().id().equals(self)
                        : self != null && self.equals(member.owner()))
                .toList();
    }

    private static UUID self() {
        var player = Minecraft.getInstance().player;
        return player == null ? null : player.getUUID();
    }

    public static void tick() {
        if (PhoneOverlay.isVisible() && PhoneOverlay.getCurrentPage() instanceof GroupCallPage current) {
            Snapshot room = current.room();
            if (room != null && room.status() == Status.JOINED) {
                long seconds = GroupVideoClient.elapsedMillis() / 1000;
                if (seconds != current.displayedSecond) {
                    current.displayedSecond = seconds;
                    PhoneOverlay.requestRedraw();
                }
                int page = GroupVideoLayout.clampPage(room.members().size(), current.page);
                GroupVideoClient.subscribe(current.group.id(), current.managingMaids ? -1 : page);
                return;
            }
        }
        GroupVideoClient.subscribe(null, -1);
    }

    @Override protected String title() {
        return group.name();
    }

    @Override public void onClose() {
        GroupVideoClient.subscribe(null, -1);
    }

    private Snapshot room() { return GroupVideoClient.state(group.id()); }

    private static String label(String key) { return PhoneText.tr("gui.huhutalk.group_video." + key); }

    private int row() { return PhoneText.px(22); }

    private int memberRow;

    private final PhoneList<Member> members = new PhoneList<>() {
        @Override protected List<Member> items() {
            Snapshot room = room();
            return managingMaids && room != null ? room.ownedMaids() : candidates;
        }
        @Override protected int itemHeight() { return memberRow; }

        @Override protected void renderItem(GuiGraphics graphics, int index, Member member, int x, int y, int w, int h,
                                            boolean hovered) {
            boolean selected = managingMaids ? maidJoined(member) : selection.contains(member.actor().id());
            boolean modern = ChatPage.modern();
            var row = CallControlLayout.pickerMember(w, h);
            int pad = row.pad();
            int size = row.iconSize();
            if (size <= 0) return;
            int card = selected ? 0xFF4C3863 : 0xFF302840;
            PhoneShapes.fillRoundedRect(graphics, x + pad, y + 1, w - 2 * pad, h - 2,
                    modern ? pad * 2 : 0, card);
            int avatarX = x + pad * 2;
            int iconY = y + (h - size) / 2;
            var subject = new SpaceSubject(member.actor().kind() == Kind.PLAYER
                    ? SpaceSubject.Kind.PLAYER : SpaceSubject.Kind.MAID, member.actor().id().toString());
            if (modern) {
                VideoCallControls.portrait(graphics, avatarX, iconY, size,
                        () -> SpaceDisplay.avatar(graphics, subject, avatarX, iconY, size, 0xFF655477));
            } else {
                PhoneImages.withAvatarState(graphics,
                        () -> SpaceDisplay.avatar(graphics, subject, avatarX, iconY, size, 0xFF655477));
            }
            int toggleX = x + w - 2 * pad - size;
            int radius = modern ? pad : 0;
            PhoneShapes.fillRoundedRect(graphics, toggleX, iconY, size, size, radius,
                    selected ? 0xFF286449 : 0xFFE5DAF2);
            if (selected) {
                float checkScale = Math.min(PhoneText.scale(0.9f), (size - 2f) / font().lineHeight);
                PhoneText.drawCenteredIn(graphics, font(), "✓", toggleX, iconY, size, size, -1, checkScale);
            } else if (size > 4) {
                PhoneShapes.fillRoundedRect(graphics, toggleX + 1, iconY + 1, size - 2, size - 2, radius, card);
            }
            String name = member.name();
            if (name == null || name.isEmpty()) return;
            float nameScale = CallControlLayout.pickerNameScale(
                    Math.min(PhoneText.scale(0.9f), (h - 2f) / font().lineHeight),
                    font().width(name), row.nameWidth());
            PhoneText.draw(graphics, font(), PhoneText.truncate(font(), name, row.nameWidth(), nameScale),
                    avatarX + size + pad, y + (h - PhoneText.height(font(), nameScale)) / 2f,
                    0xFFFFFFFF, nameScale);
        }

        @Override protected void onItemClick(int index, Member member) {
            UUID id = member.actor().id();
            if (managingMaids) {
                GroupVideoClient.setMaidJoined(group.id(), id, !maidJoined(member));
            } else if (!selection.remove(id) && selection.size() < Math.min(16, GroupChat.MAX_MEMBERS)) {
                selection.add(id);
            }
            PhoneOverlay.requestRedraw();
        }
    };

    private boolean maidJoined(Member maid) {
        Snapshot room = room();
        return room != null && room.members().stream().anyMatch(member -> member.actor().equals(maid.actor()));
    }

    private List<Control> controls(Snapshot room) {
        if (room == null || room.status() != Status.JOINED) {
            managingMaids = false;
            moreControls = false;
        }
        if (managingMaids) return List.of(Control.RETURN);
        if (room != null && room.status() == Status.INVITED) return List.of(Control.JOIN, Control.DECLINE);
        if (room == null || room.status() != Status.JOINED) {
            return preferredStart == null ? List.of(Control.START_VOICE, Control.START_VIDEO) : List.of(preferredStart);
        }
        var extra = additionalControls(room);
        if (moreControls) {
            extra.add(Control.CLOSE_MORE);
            return extra;
        }
        var mic = GroupVideoClient.isMuted() ? Control.MIC_ON : Control.MIC_OFF;
        var sound = GroupVideoClient.isPlaybackMuted() ? Control.SOUND_ON : Control.SOUND_OFF;
        var end = room.host().equals(self()) ? Control.END : Control.LEAVE;
        var controls = new ArrayList<>(List.of(mic, sound));
        if (!GroupVideoClient.isActiveVoice()) controls.add(Control.CAMERA);
        if (!extra.isEmpty()) controls.add(Control.MORE);
        controls.addAll(List.of(Control.MINIMIZE, end));
        return controls;
    }

    private ArrayList<Control> additionalControls(Snapshot room) {
        var buttons = new ArrayList<Control>();
        if (room.members().size() > GroupVideoLayout.PAGE_SIZE) {
            buttons.addAll(List.of(Control.PREVIOUS, Control.NEXT));
        }
        if (!GroupVideoClient.isActiveVoice()) {
            if (GroupVideoClient.canManageIdle(room.call())) {
                buttons.add(GroupVideoClient.idleEnabled() ? Control.IDLE_ON : Control.IDLE_OFF);
                buttons.add(GroupVideoClient.idleFrequency() == 1 ? Control.IDLE_ONCE : Control.IDLE_TWICE);
            }
            if (GroupVideoClient.hasTranscript(group.id(), room.call())) buttons.add(Control.TRANSCRIPT);
            if (room.members().stream().anyMatch(member -> member.actor().kind() == Kind.MAID)) {
                buttons.add(Control.SPEECH_SETTINGS);
                if (GroupVideoClient.recognitionConfigured()) buttons.add(Control.CANCEL_SPEECH);
            }
        }
        if (!room.ownedMaids().isEmpty()) buttons.add(Control.MAIDS);
        return buttons;
    }

    private boolean controlEnabled(Control control) {
        if (control != Control.START_VOICE && control != Control.START_VIDEO) return true;
        return !selection.isEmpty() && System.nanoTime() - pendingUntil >= 0
                && VideoCallControls.hasServerChannel();
    }

    private String status(Snapshot room) {
        if (ChatPage.modern() && (room == null || room.status() != Status.JOINED && room.status() != Status.INVITED)) {
            if (!VideoCallControls.hasServerChannel()) return PhoneText.tr("gui.huhutalk.player_call.server_unsupported");
            if (System.nanoTime() - pendingUntil < 0) return label("opening");
            if (selection.isEmpty()) return label("pick_members_short");
        }
        if (managingMaids) return label("manage_maids");
        if (moreControls) return label("more_controls");
        if (room == null) return System.nanoTime() - pendingUntil < 0 ? label("opening") : label("pick_members_short");
        return switch (room.status()) {
            case JOINED -> {
                long seconds = GroupVideoClient.elapsedMillis() / 1000;
                yield label(GroupVideoClient.isActiveVoice() ? "voice" : "video")
                        + "  " + String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
            }
            case INVITED -> label(GroupVideoClient.isVoice(room) ? "invited_voice" : "invited");
            case ENDED -> label("ended");
            case BUSY -> label("busy");
            case UNAVAILABLE -> label("unavailable_short");
        };
    }

    private int controlHeight(Snapshot room) {
        return room != null && room.status() == Status.JOINED && !managingMaids ? PhoneText.px(16) : row();
    }

    private CallControlLayout controlLayout(int width, int height, int count, Snapshot room) {
        if (showsPicker(room)) {
            return CallControlLayout.forPicker(width, height, count, controlHeight(room),
                    pickerRow(height), ChatPage.modern());
        }
        return CallControlLayout.of(width, height, count, controlHeight(room), ChatPage.modern());
    }

    private boolean showsPicker(Snapshot room) {
        return managingMaids || room == null || room.status() != Status.JOINED && room.status() != Status.INVITED;
    }

    private int pickerRow(int height) {
        return Math.min(row(), Math.max(1, height / 2));
    }

    private int pickerViewport(CallControlLayout layout, Snapshot room) {
        int rowHeight = pickerRow(layout.height());
        if (rowHeight != memberRow) {
            memberRow = rowHeight;
            members.invalidateLayout();
        }
        int header = CallControlLayout.pickerHeader(layout.height(), controlHeight(room), rowHeight);
        members.setViewport(0, header, layout.width(), layout.top() - header);
        return header;
    }

    private static String shortLabel(Control control) {
        return switch (control) {
            case PREVIOUS -> "‹";
            case NEXT -> "›";
            case IDLE_ONCE -> "1×";
            case IDLE_TWICE -> "2×";
            case IDLE_ON, IDLE_OFF -> label("idle_short");
            case SPEECH_SETTINGS -> label("speech_short");
            case RETURN, CLOSE_MORE -> label("back_short");
            default -> label(control.key);
        };
    }

    @Override protected void renderContent(GuiGraphics graphics, int x, int y, int w, int h, float partialTick) {
        Snapshot room = room();
        List<Control> controls = controls(room);
        var layout = controlLayout(w, h, controls.size(), room);
        int top = layout.top();
        boolean picker = showsPicker(room);
        int headerHeight = picker ? pickerViewport(layout, room) : Math.min(controlHeight(room), top);
        boolean modern = ChatPage.modern();
        if (modern) VideoCallControls.backdrop(graphics, x, y, w, h);
        int ink = modern ? VideoCallControls.INK : colors().textPrimary();
        float scale = PhoneText.scale(0.85f);
        boolean inCall = !managingMaids && !moreControls && room != null && room.status() == Status.JOINED;
        var reply = inCall ? GroupVideoClient.replyStatus() : null;
        float headerScale = picker ? Math.min(scale, (headerHeight - 2f) / font().lineHeight) : scale;
        if (headerScale > 0) {
            String status = PhoneText.truncate(font(), reply == null ? status(room) : reply.getString(),
                    w - PhoneText.px(8), headerScale);
            PhoneText.drawCenteredIn(graphics, font(), status, x, y, w, headerHeight, ink, headerScale);
        }
        if (inCall) {
            int header = headerHeight;
            int speechHeight = PhoneText.px(12);
            var speech = GroupVideoClient.speechStatus();
            if (speech != null && header + speechHeight <= top) {
                String feedback = PhoneText.truncate(font(), speech.getString(), w - PhoneText.px(8), scale);
                PhoneText.drawCenteredIn(graphics, font(), feedback, x, y + header, w, speechHeight, ink, scale);
                header += speechHeight;
            }
            renderMembers(graphics, room, x, y + header, w, top - header);
        } else if (picker) {
            members.render(graphics, x, y);
        }
        for (int i = 0; i < controls.size(); i++) {
            Control control = controls.get(i);
            boolean enabled = controlEnabled(control);
            var bounds = layout.button(i);
            int left = x + bounds.x();
            int buttonY = y + bounds.y();
            int color = switch (control) {
                case JOIN -> 0xFF247444;
                case START_VOICE, START_VIDEO -> enabled ? 0xFF247444 : VideoCallControls.DISABLED;
                case END, DECLINE, LEAVE -> 0xFFAA303B;
                default -> 0xFF464655;
            };
            if (modern) {
                int modernColor = switch (control) {
                    case JOIN -> VideoCallControls.ANSWER;
                    case START_VOICE, START_VIDEO -> enabled ? VideoCallControls.ANSWER : VideoCallControls.DISABLED;
                    case END, DECLINE, LEAVE -> VideoCallControls.HANGUP;
                    case MIC_ON, SOUND_ON, IDLE_ON -> VideoCallControls.MUTED;
                    default -> VideoCallControls.NEUTRAL;
                };
                CallIcon icon = switch (control) {
                    case JOIN, START_VOICE -> CallIcon.ANSWER;
                    case START_VIDEO -> CallIcon.VIDEO;
                    case END, DECLINE, LEAVE -> CallIcon.HANGUP;
                    case MIC_ON -> CallIcon.MIC_MUTED;
                    case MIC_OFF -> CallIcon.MIC;
                    case SOUND_ON -> CallIcon.SPEAKER_MUTED;
                    case SOUND_OFF -> CallIcon.SPEAKER;
                    case CAMERA -> CallIcon.FLIP;
                    case MAIDS -> CallIcon.MEMBERS;
                    case MINIMIZE -> CallIcon.MINIMIZE;
                    case TRANSCRIPT -> CallIcon.FILE;
                    case CANCEL_SPEECH -> CallIcon.INTERRUPT;
                    default -> null;
                };
                VideoCallControls.circle(graphics, font(), shortLabel(control), icon, x, y,
                        bounds, modernColor, scale, false);
                continue;
            }
            graphics.fill(left, buttonY, left + bounds.width(), buttonY + bounds.height(), color);
            float captionScale = Math.min(scale, (bounds.height() - 2f) / font().lineHeight);
            if (captionScale <= 0) continue;
            String caption = switch (control) {
                case START_VOICE -> PhoneText.tr("gui.huhutalk.maid_call.voice");
                case START_VIDEO -> PhoneText.tr("gui.huhutalk.maid_call.video");
                default -> PhoneText.truncate(font(), label(control.key), bounds.width() - 4, captionScale);
            };
            if (control == Control.START_VOICE || control == Control.START_VIDEO) {
                captionScale = CallControlLayout.fitCaption(captionScale, font().width(caption), bounds.width() - 4);
                if (captionScale <= 0) continue;
            }
            PhoneText.drawCenteredIn(graphics, font(), caption, left, buttonY, bounds.width(), bounds.height(),
                    enabled ? 0xFFFFFFFF : 0xFFD7CBD6, captionScale);
        }
    }

    private void renderMembers(GuiGraphics graphics, Snapshot room, int x, int y, int w, int h) {
        if (h <= 0) return;
        page = GroupVideoLayout.clampPage(room.members().size(), page);
        List<Member> visible = GroupVideoLayout.page(room.members(), page);
        for (int i = 0; i < visible.size(); i++) {
            Member member = visible.get(i);
            var tile = GroupVideoLayout.tile(i, visible.size(), w, h, 2);
            int left = x + tile.x(), top = y + tile.y();
            graphics.fill(left, top, left + tile.width(), top + tile.height(), colors().cardBg());
            if (!GroupVideoClient.isActiveVoice()) {
                if (member.actor().id().equals(self())) {
                    PlayerCallVideoCapture.drawLocalPreview(graphics, left, top, tile.width(), tile.height(), true);
                } else {
                    PlayerCallRemoteVideoTexture.drawGroup(room.call(), member.actor(), graphics,
                            left, top, tile.width(), tile.height());
                }
            }
            float scale = PhoneText.scale(0.72f);
            int labelHeight = Math.min(tile.height(), PhoneText.height(font(), scale) + 2);
            int bottom = top + tile.height();
            graphics.fill(left, bottom - labelHeight, left + tile.width(), bottom, 0xAA181824);
            String name = PhoneText.truncate(font(), member.name(), tile.width() - 2, scale);
            PhoneText.drawCenteredIn(graphics, font(), name, left, bottom - labelHeight, tile.width(), labelHeight,
                    0xFFFFFFFF, scale);
        }
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS || x < 0 || x >= width()) return false;
        Snapshot room = room();
        List<Control> controls = controls(room);
        var layout = controlLayout(width(), contentViewHeight(), controls.size(), room);
        if (y < layout.top()) {
            if (!showsPicker(room)) return false;
            pickerViewport(layout, room);
            return members.mouseClicked(x, y, button, action);
        }
        int index = layout.hit(x, y);
        if (index < 0 || !controlEnabled(controls.get(index))) return false;
        run(controls.get(index), room);
        PhoneOverlay.requestRedraw();
        return true;
    }

    private void run(Control control, Snapshot room) {
        UUID id = group.id();
        switch (control) {
            case START_VOICE, START_VIDEO -> {
                pendingUntil = System.nanoTime() + 6_000_000_000L;
                GroupVideoClient.openSelected(id, control == Control.START_VOICE, List.copyOf(selection));
            }
            case JOIN -> GroupVideoClient.action(id, Action.JOIN);
            case DECLINE -> GroupVideoClient.action(id, Action.DECLINE);
            case LEAVE -> GroupVideoClient.action(id, Action.LEAVE);
            case END -> GroupVideoClient.action(id, Action.HANGUP);
            case MIC_OFF, MIC_ON -> GroupVideoClient.toggleMute();
            case SOUND_OFF, SOUND_ON -> GroupVideoClient.togglePlaybackMute();
            case TRANSCRIPT -> PhoneOverlay.pushPage(new GroupVideoRosterPage(id, room.call()));
            case IDLE_ON, IDLE_OFF -> GroupVideoClient.idleSettings(room.call(), control == Control.IDLE_OFF,
                    GroupVideoClient.idleFrequency());
            case IDLE_ONCE, IDLE_TWICE -> GroupVideoClient.idleSettings(room.call(), GroupVideoClient.idleEnabled(),
                    control == Control.IDLE_ONCE ? 2 : 1);
            case SPEECH_SETTINGS -> PhoneOverlay.pushPage(new SettingsPage());
            case CANCEL_SPEECH -> GroupVideoClient.cancelRecognition();
            case CAMERA -> PlayerCallVideoCapture.toggleFacing();
            case MORE -> moreControls = true;
            case CLOSE_MORE -> moreControls = false;
            case MAIDS, RETURN -> {
                managingMaids = control == Control.MAIDS;
                moreControls = false;
                members.setScrollOffset(0);
            }
            case MINIMIZE -> PhoneOverlay.popPage();
            case PREVIOUS, NEXT -> page = GroupVideoLayout.clampPage(room.members().size(),
                    page + (control == Control.PREVIOUS ? -1 : 1));
        }
    }

    @Override public boolean mouseScrolled(double x, double y, double delta) {
        Snapshot room = room();
        int count = controls(room).size();
        if (!showsPicker(room) || x < 0 || x >= width()) return false;
        var layout = controlLayout(width(), contentViewHeight(), count, room);
        double localY = y - contentTop();
        int header = pickerViewport(layout, room);
        if (localY < header || localY >= layout.top() || !members.mouseScrolled(delta)) return false;
        PhoneOverlay.requestRedraw();
        return true;
    }
}
