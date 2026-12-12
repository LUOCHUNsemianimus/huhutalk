package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.demo.DemoPhoneHost.Actor;
import com.huhutalk.api.phone.demo.DemoPhoneHost.ActorKind;
import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.client.render.PhoneScreenTarget;
import com.huhutalk.client.space.DemoSpaceSource;
import com.huhutalk.client.space.DemoConversationSource;
import com.huhutalk.api.phone.demo.DemoPhoneHost.Conversation;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.IPhonePage;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.DefaultPlayerSkin;

import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.Map;
import java.util.UUID;

/** Page binding and textures owned by one local demo session. */
public final class DemoSpacePages {
    final DemoSpaceSource source;
    private final Set<ChatPage> privateChats = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<MessageListPage> inboxes = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<GroupChatMedia> groupMedia = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<UUID, SpaceDisplay.Texture> avatars = new HashMap<>();
    private final Map<String, SpaceDisplay.Texture> media = new HashMap<>();
    private DemoRoleFeedPage feed;

    public DemoSpacePages(DemoSpaceSource source) {
        this.source = source;
    }

    public void open(SpaceSubject owner) {
        PhoneOverlay.openDemoPage(new AuthorSpacePage(owner, this));
    }

    public void openFeed(SpaceSubject viewer) {
        if (feed == null) feed = new DemoRoleFeedPage(viewer, this);
        else feed.setViewer(viewer);
        PhoneOverlay.openDemoPage(feed);
    }

    public IPhonePage spaceFeedPage() { return feed; }

    public void setFeedViewer(SpaceSubject viewer) {
        if (feed != null) feed.setViewer(viewer);
    }

    void ownGroupMedia(GroupChatMedia pageMedia) { groupMedia.add(pageMedia); }

    void releaseGroupMedia(GroupChatMedia pageMedia) {
        groupMedia.remove(pageMedia);
        pageMedia.clear();
    }

    public void openPrivateChat(ChatPage page) {
        privateChats.add(page);
        PhoneOverlay.openDemoPage(page);
    }

    public void openConversationList(DemoConversationSource conversations) {
        MessageListPage list = new MessageListPage(this, conversations);
        inboxes.add(list);
        PhoneOverlay.openDemoPage(list);
    }

    void openConversation(Conversation conversation) {
        ChatPage chat = new ChatPage(conversation.peerActorId().toString(), source.actor(conversation.peerActorId()).displayName(), true);
        chat.loadDemoHistory(this, conversation);
        privateChats.add(chat);
        PhoneOverlay.pushPage(chat);
    }

    public boolean ownsInbox(IPhonePage page) { return page instanceof MessageListPage list && inboxes.contains(list); }

    public boolean ownsPrivateChat(IPhonePage page) {
        return page instanceof ChatPage chat && privateChats.contains(chat);
    }

    public void replaceAvatar(Actor actor) {
        var previous = avatars.remove(actor.id());
        if (previous != null) previous.release();
        byte[] skin = actor.skinPng();
        if (actor.kind() == ActorKind.PLAYER && skin != null) {
            try {
                avatars.put(actor.id(), SpaceDisplay.Texture.load(skin));
            } catch (IOException invalidPng) {
                // Leave the slot empty so rendering uses the local default skin.
            }
        }
        PhoneScreenTarget.markDirty();
    }

    String name(SpaceSubject subject) {
        return source.actor(UUID.fromString(subject.id())).displayName();
    }

    void avatar(GuiGraphics g, SpaceSubject subject, int x, int y, int size, int fallback) {
        if (subject.kind() == SpaceSubject.Kind.MAID) {
            g.fill(x, y, x + size, y + size, fallback);
            return;
        }
        UUID id = UUID.fromString(subject.id());
        var texture = avatars.get(id);
        var skin = texture == null ? DefaultPlayerSkin.getDefaultSkin(id) : texture.id();
        PhoneImages.drawRegion(g, skin, x, y, size, size, 8, 8, 8, 8, 64, 64);
        PhoneImages.drawRegion(g, skin, x, y, size, size, 40, 8, 8, 8, 64, 64);
    }

    SpaceDisplay.Texture image(UUID postId, String hash) {
        var texture = media.get(hash);
        if (texture != null) return texture;
        byte[] png = source.image(postId, hash);
        if (png == null) return null;
        try {
            texture = SpaceDisplay.Texture.load(png);
            media.put(hash, texture);
            return texture;
        } catch (IOException error) {
            com.huhutalk.HuhuTalk.LOGGER.warn("Could not decode demo space image", error);
            return null;
        }
    }

    public void close() {
        PhoneOverlay.removeDemoPages(this);
        privateChats.clear();
        inboxes.clear();
        feed = null;
        groupMedia.forEach(GroupChatMedia::clear);
        groupMedia.clear();
        avatars.values().forEach(SpaceDisplay.Texture::release);
        avatars.clear();
        media.values().forEach(SpaceDisplay.Texture::release);
        media.clear();
    }
}
