package com.huhutalk.debug;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.huhutalk.api.phone.ui.PhoneTextArea;
import com.huhutalk.client.PhotoLibrary;
import com.huhutalk.common.space.SpaceModels.Comment;
import com.huhutalk.common.space.SpaceModels.PlayerVisibility;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.common.space.SpaceModels.PostView;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.event.ClientModEvents;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.PhoneTextCaptureScreen;
import com.huhutalk.phone.pages.ContactListPage;
import com.huhutalk.phone.pages.MainPage;
import java.awt.Color;
import java.awt.Font;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.neoforged.fml.ModList;
import org.lwjgl.glfw.GLFW;

import static com.huhutalk.debug.NoMaidPlayerChatUiAcceptanceDriver.require;
import static com.huhutalk.debug.NoMaidPlayerChatUiAcceptanceDriver.staticField;

/** Exercises the product input paths and observes page-owned state after network replies. */
final class PlayerSpaceUiAcceptance {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static final long STEP_LIMIT = TimeUnit.SECONDS.toNanos(25);
    private static final long WRITE_GAP = TimeUnit.MILLISECONDS.toNanos(350);
    private static final List<FixturePhoto> GALLERY = List.of(
            new FixturePhoto("space-fixture-1.png", 192, 120, 0x225e88),
            new FixturePhoto("space-fixture-2.png", 120, 192, 0x88365e),
            new FixturePhoto("space-fixture-3.png", 168, 168, 0x28705a),
            new FixturePhoto("space-fixture-4.png", 200, 112, 0x8b4d20),
            new FixturePhoto("space-fixture-5.png", 136, 176, 0x59438e));
    private static final List<Integer> VIEW_ORDER = List.of(1, 0, 1, 2, 3, 4);
    private static final String PUBLIC_SIGNAL = "space-public-handoff.json";
    private static final String BASELINE = "space-restart-expectations.json";
    private static final String REPORT = "space-observations.json";

    private enum Step {
        DISPLAY, PHONE, TALK, FEED_TAB, BEGIN,
        CANCEL_EDIT, CANCEL, NEW_PUBLIC, PUBLIC_EDIT, OPEN_GALLERY, PICK_IMAGES, FINISH_GALLERY, RETURN_TO_DRAFT, PUBLISH_PUBLIC,
        PUBLIC_REPLY, PUBLIC_FEED, OPEN_BOB_AUTHOR, BOB_AUTHOR, RESTART_GALLERY, OPEN_VIEWER, VIEW_IMAGE, PAGE_IMAGE, CLOSE_VIEWER, OPEN_DETAIL, ALICE_DISCUSSION,
        FIRST_LIKE, UNLIKE, LIKE_AGAIN, COMMENT, SEND_COMMENT, BOB_DISCUSSION, BOB_WAIT_PRIVATE,
        NEW_PRIVATE, PRIVATE_EDIT, PRIVATE_VISIBILITY, PUBLISH_PRIVATE, PRIVATE_REPLY, PRIVATE_FEED,
        REFRESH_CONTACTS, REFRESH_FEED, PRIVACY_FEED, PRIVACY_AUTHOR, DISCUSSION_READBACK,
        SAVE, LEAVE_AUTHOR, LEAVE_FEED, LEAVE_CONTACTS, DONE
    }

    private record FixturePhoto(String file, int width, int height, int color) {}
    private record Publication(String token, UUID postId, List<String> imageHashes) {
        String publicText() { return "周末空间 " + token; }
        String cancelledText() { return "取消草稿 " + token; }
        String privateText() { return "私密空间 " + token; }
        String commentText() { return "鲍勃看到了照片 " + token; }
    }

    private record Baseline(String role, UUID self, UUID peer, long pid, Publication publication,
                            UUID privateId, Comment comment, int likes, int comments) {}
    private record Touch(String action, String page, double x, double y, long frame) {}
    private record Shot(String file, String page, String mode, int width, int height, double guiScale,
                        int guiScaleSetting, int fov, Float pitch, int phoneWidth, int phoneHeight, long frame, Touch lastTouch) {}
    private record TimelineCard(Object row, int top) {}
    private record GridTile(int imageNumber, String hash, int x, int y, int width, int height) {}
    private record ViewedImage(int imageNumber, String hash, int width, int height, String screenshot) {}

    private final String role;
    private final String prefix;
    private final UUID self;
    private final UUID peer;
    private final SpaceSubject aliceSubject;
    private final SpaceSubject bobSubject;
    private final boolean alice;
    private final boolean restart;
    private final Path output;
    private final Path initial;
    private final List<Touch> touches = new ArrayList<>();
    private final List<ViewedImage> viewedImages = new ArrayList<>();
    private final Map<String, Object> observations = new LinkedHashMap<>();
    private final Map<String, Shot> shots = new LinkedHashMap<>();
    private final Map<String, List<String>> passed = new LinkedHashMap<>();
    private Step step = Step.DISPLAY;
    private long stepAt = System.nanoTime();
    private long stepFrame;
    private long lastWrite;
    private long frame;
    private int selectedPhotos;
    private int viewerStep;
    private Publication publication;
    private UUID privateId;
    private Comment comment;
    private String pendingShot;
    private IOException shotError;
    private Object cancelledEditor;

    PlayerSpaceUiAcceptance(String role, UUID self, UUID peer, boolean restart, Path output) {
        this.role = role;
        this.prefix = role.toLowerCase(Locale.ROOT);
        this.self = self;
        this.peer = peer;
        this.alice = role.equals("Alice");
        this.aliceSubject = SpaceSubject.player(alice ? self : peer);
        this.bobSubject = SpaceSubject.player(alice ? peer : self);
        this.restart = restart;
        this.output = output;
        this.initial = restart ? output.getParent().resolveSibling("results") : output.getParent();
    }

    boolean tick(Minecraft mc, long frames, boolean ready) throws Exception {
        frame = frames;
        if (shotError != null) throw shotError;
        if (step == Step.DONE) return true;
        require(System.nanoTime() - stepAt < STEP_LIMIT, "space timeout: " + role + " " + step + " " + pageStatus());
        if (!ready || frames <= stepFrame || pendingShot != null) return false;
        var page = PhoneOverlay.getCurrentPage();
        switch (step) {
            case DISPLAY -> {
                Files.createDirectories(output);
                if (restart) loadBaseline();
                else if (alice) prepareGallery();
                mc.options.guiScale().set(2);
                mc.getWindow().setWindowed(1920, 1200);
                var resize = Minecraft.class.getDeclaredMethod("resizeDisplay");
                resize.setAccessible(true);
                resize.invoke(mc);
                advance(Step.PHONE);
            }
            case PHONE -> {
                if (mc.screen != null) break;
                if (!PhoneOverlay.isFloatingScreen()) KeyMapping.click(ClientModEvents.TOGGLE_PHONE.getKey());
                advance(Step.TALK);
            }
            case TALK -> {
                if (!PhoneOverlay.isFloatingScreen()) break;
                if (page instanceof MainPage) {
                    int[] icon = MainPage.appIconCenterScreen(MainPage.SLOT_TALK);
                    require(icon != null, "Talk icon unavailable");
                    click(icon[0] - PhoneOverlay.getPhoneX(), icon[1] - PhoneOverlay.getPhoneY(), "open Talk");
                } else if (!PhoneOverlay.isInSubPage() && PhoneOverlay.isInChatApp()) {
                    advance(Step.FEED_TAB);
                } else {
                    back();
                }
            }
            case FEED_TAB -> {
                tab(PhoneOverlay.Tab.FEED);
                advance(Step.BEGIN);
            }
            case BEGIN -> {
                if (!timelineReady("FeedPage")) break;
                if (restart) advance(Step.PRIVACY_FEED);
                else if (alice) {
                    compose();
                    advance(Step.CANCEL_EDIT);
                } else {
                    Path handoff = initial.resolve("alice").resolve(PUBLIC_SIGNAL);
                    if (!Files.isRegularFile(handoff)) break;
                    publication = read(handoff, Publication.class);
                    advance(Step.PUBLIC_FEED);
                }
            }
            case CANCEL_EDIT -> {
                cancelledEditor = expect("ComposePostPage");
                edit(mc, "body", pad() * 2, pad() + 2, publication.cancelledText());
                capture("cancelled-draft.png");
                advance(Step.CANCEL);
            }
            case CANCEL -> {
                topAction(false, "cancel edited draft");
                advance(Step.NEW_PUBLIC);
            }
            case NEW_PUBLIC -> {
                if (!timelineReady("FeedPage")) break;
                observations.put("afterCancel", timeline("after cancel"));
                compose();
                advance(Step.PUBLIC_EDIT);
            }
            case PUBLIC_EDIT -> {
                require(expect("ComposePostPage") != cancelledEditor && editor("body").value().isEmpty(), "draft was not reset");
                edit(mc, "body", pad() * 2, pad() + 2, publication.publicText());
                advance(Step.OPEN_GALLERY);
            }
            case OPEN_GALLERY -> {
                editorClick("addImage", "open gallery");
                advance(Step.PICK_IMAGES);
            }
            case PICK_IMAGES -> {
                selectGalleryPhoto(GALLERY.get(selectedPhotos).file());
                selectedPhotos++;
                if (selectedPhotos == GALLERY.size()) advance(Step.FINISH_GALLERY);
            }
            case FINISH_GALLERY -> {
                checkDraftPhotos();
                capture("gallery-selection.png");
                advance(Step.RETURN_TO_DRAFT);
            }
            case RETURN_TO_DRAFT -> {
                topAction(false, "return to draft with five photos");
                advance(Step.PUBLISH_PUBLIC);
            }
            case PUBLISH_PUBLIC -> {
                require(Boolean.FALSE.equals(invoke(expect("ComposePostPage"), "selecting")),
                        "gallery selection did not return to the editor");
                checkDraftPhotos();
                topAction(true, "publish default public");
                lastWrite = System.nanoTime();
                advance(Step.PUBLIC_REPLY);
            }
            case PUBLIC_REPLY -> {
                if (!is("FeedPage")) break;
                PostView published = find(timeline("publish public"), publication.publicText());
                if (published == null) break;
                publication = new Publication(publication.token(), published.post().id(), publication.imageHashes());
                checkPublic(published, 0, 0);
                observations.put("publicPublish", published);
                advance(Step.PUBLIC_FEED);
            }
            case PUBLIC_FEED -> {
                if (!timelineReady("FeedPage")) break;
                PostView publicPost = find(timeline("public timeline"), publication.publicText());
                if (publicPost == null) break;
                checkPublic(publicPost, 0, 0);
                if (galleryGrid(publicPost, "publicFeedGrid") == null) break;
                observations.put("publicTimeline", publicPost);
                capture("public-feed.png");
                advance(alice ? Step.OPEN_VIEWER : Step.OPEN_BOB_AUTHOR);
            }
            case OPEN_BOB_AUTHOR -> {
                cardAction(find(timeline("open public author"), publication.publicText()), "author");
                advance(Step.BOB_AUTHOR);
            }
            case BOB_AUTHOR -> {
                if (!timelineReady("AuthorSpacePage")) break;
                checkAuthor();
                PostView publicPost = find(timeline("public author space"), publication.publicText());
                checkPublic(publicPost, 0, 0);
                if (galleryGrid(publicPost, "publicAuthorGrid") == null) break;
                observations.put("publicAuthor", publicPost);
                capture("public-author.png");
                advance(Step.OPEN_VIEWER);
            }
            case RESTART_GALLERY -> {
                if (!timelineReady("AuthorSpacePage")) break;
                PostView publicPost = find(timeline("restart gallery"), publication.publicText());
                checkPublic(publicPost, 1, 1);
                if (galleryGrid(publicPost, "restartAuthorGrid") == null) break;
                capture("restart-gallery.png");
                advance(Step.OPEN_VIEWER);
            }
            case OPEN_VIEWER -> {
                PostView publicPost = find(timeline("open gallery viewer"), publication.publicText());
                List<GridTile> tiles = galleryGrid(publicPost, "viewerSourceGrid");
                if (tiles == null) break;
                GridTile second = tiles.get(1);
                click(second.x() + second.width() / 2.0, second.y() + second.height() / 2.0,
                        "open second image from grid");
                advance(Step.VIEW_IMAGE);
            }
            case VIEW_IMAGE -> {
                if (!observeViewerImage()) break;
                advance(viewerStep + 1 == VIEW_ORDER.size() ? Step.CLOSE_VIEWER : Step.PAGE_IMAGE);
            }
            case PAGE_IMAGE -> {
                int current = VIEW_ORDER.get(viewerStep);
                int next = VIEW_ORDER.get(++viewerStep);
                viewerDirection(next > current);
                advance(Step.VIEW_IMAGE);
            }
            case CLOSE_VIEWER -> {
                back();
                advance(restart ? Step.DISCUSSION_READBACK : Step.OPEN_DETAIL);
            }
            case OPEN_DETAIL -> {
                if (!timelineReady(alice ? "FeedPage" : "AuthorSpacePage")) break;
                if (alice) writeHandoff(output.resolve(PUBLIC_SIGNAL), publication);
                PostView publicPost = find(timeline("open public discussion"), publication.publicText());
                checkPublic(publicPost, 0, 0);
                cardAction(publicPost, "discussion");
                pass("public", galleryEvidence(alice
                        ? List.of("cancelled-draft.png", "public-feed.png", "gallery-selection.png")
                        : List.of("public-feed.png", "public-author.png")));
                advance(alice ? Step.ALICE_DISCUSSION : Step.FIRST_LIKE);
            }
            case ALICE_DISCUSSION -> {
                if (!discussionReady()) break;
                PostView post = detail();
                if (post.likeCount() != 1 || post.commentCount() != 1 || comments().isEmpty()) break;
                comment = checkDiscussion();
                scrollDiscussion();
                capture("comment-live.png");
                advance(Step.NEW_PRIVATE);
            }
            case FIRST_LIKE -> {
                if (!discussionReady() || field(page, "card") == null) break;
                checkPublic(detail(), 0, 0);
                like("like");
                advance(Step.UNLIKE);
            }
            case UNLIKE -> {
                if (!likeReady(true)) break;
                observations.put("liked", detail());
                like("unlike");
                advance(Step.LIKE_AGAIN);
            }
            case LIKE_AGAIN -> {
                if (!likeReady(false)) break;
                observations.put("unliked", detail());
                like("like again");
                advance(Step.COMMENT);
            }
            case COMMENT -> {
                if (!likeReady(true)) break;
                observations.put("likedAgain", detail());
                PhoneTextArea input = editor("input");
                edit(mc, "input", input.x() + input.width() / 2.0, input.y() + input.height() / 2.0,
                        publication.commentText());
                advance(Step.SEND_COMMENT);
            }
            case SEND_COMMENT -> {
                PhoneTextArea input = editor("input");
                click(number(page, "width") - pad() - number(page, "sendWidth") / 2.0,
                        contentTop() + input.y() + input.height() / 2.0, "send comment");
                advance(Step.BOB_DISCUSSION);
            }
            case BOB_DISCUSSION -> {
                if (!discussionReady() || detail().commentCount() != 1 || comments().isEmpty()) break;
                comment = checkDiscussion();
                scrollDiscussion();
                capture("comment-sent.png");
                advance(Step.BOB_WAIT_PRIVATE);
            }
            case BOB_WAIT_PRIVATE -> {
                Path handoff = initial.resolve("alice").resolve(BASELINE);
                if (!Files.isRegularFile(handoff)) break;
                Baseline baseline = read(handoff, Baseline.class);
                require(baseline.role().equals("Alice") && baseline.self().equals(peer) && baseline.peer().equals(self)
                        && baseline.publication().equals(publication) && baseline.comment().equals(comment)
                        && baseline.privateId() != null, "Alice handoff differs from Bob observations");
                privateId = baseline.privateId();
                back();
                advance(Step.REFRESH_CONTACTS);
            }
            case NEW_PRIVATE -> {
                if (is("SpacePostPage")) back();
                else if (timelineReady("FeedPage") && System.nanoTime() - lastWrite >= WRITE_GAP) {
                    compose();
                    advance(Step.PRIVATE_EDIT);
                }
            }
            case PRIVATE_EDIT -> {
                require(editor("body").value().isEmpty() && field(page, "visibility") == PlayerVisibility.PUBLIC, "private draft precondition");
                edit(mc, "body", pad() * 2, pad() + 2, publication.privateText());
                advance(Step.PRIVATE_VISIBILITY);
            }
            case PRIVATE_VISIBILITY -> {
                editorClick("visibility", "set private visibility");
                advance(Step.PUBLISH_PRIVATE);
            }
            case PUBLISH_PRIVATE -> {
                require(field(expect("ComposePostPage"), "visibility") == PlayerVisibility.PRIVATE, "private visibility did not change");
                topAction(true, "publish private");
                advance(Step.PRIVATE_REPLY);
            }
            case PRIVATE_REPLY -> {
                if (!is("FeedPage")) break;
                PostView published = find(timeline("publish private"), publication.privateText());
                if (published == null) break;
                privateId = published.post().id();
                checkPrivate(published);
                observations.put("privatePublish", published);
                advance(Step.PRIVATE_FEED);
            }
            case PRIVATE_FEED -> {
                if (!timelineReady("FeedPage")) break;
                privacy("ownerInitialFeed");
                advance(Step.REFRESH_CONTACTS);
            }
            case REFRESH_CONTACTS -> {
                if (is("AuthorSpacePage")) back();
                else {
                    expect("FeedPage");
                    tab(PhoneOverlay.Tab.CONTACT);
                    advance(Step.REFRESH_FEED);
                }
            }
            case REFRESH_FEED -> {
                require(page instanceof ContactListPage, "refresh did not reach contact tab");
                tab(PhoneOverlay.Tab.FEED);
                advance(Step.PRIVACY_FEED);
            }
            case PRIVACY_FEED -> {
                if (!timelineReady("FeedPage")) break;
                privacy("freshFeed");
                capture("privacy-feed.png");
                advance(Step.PRIVACY_AUTHOR);
            }
            case PRIVACY_AUTHOR -> {
                if (is("FeedPage")) {
                    cardAction(find(timeline("open privacy author"), publication.publicText()), "author");
                    break;
                }
                if (!timelineReady("AuthorSpacePage")) break;
                checkAuthor();
                privacy("freshAuthor");
                capture("privacy-author.png");
                advance(restart ? Step.RESTART_GALLERY : Step.DISCUSSION_READBACK);
            }
            case DISCUSSION_READBACK -> {
                if (is("AuthorSpacePage")) {
                    if (!timelineReady("AuthorSpacePage")) break;
                    cardAction(find(timeline("reopen discussion"), publication.publicText()), "discussion");
                    break;
                }
                if (!discussionReady()) break;
                require(checkDiscussion().equals(comment), "reopened discussion differs from first observed comment");
                Object detailPage = expect("SpacePostPage");
                boolean maidLoaded = ModList.get().isLoaded("touhou_little_maid");
                boolean invite = Boolean.TRUE.equals(invoke(detailPage, "showMaidCommentRequest"));
                int inviteTop = Integer.class.cast(invoke(detailPage, "maidCommentTop"));
                int discussionTop = Integer.class.cast(invoke(detailPage, "discussionTop"));
                require(!maidLoaded && !invite && discussionTop == inviteTop,
                        "Public photo detail exposed the maid invitation or reserved its layout slot without TLM");
                observations.put("noMaidInvitation", Map.of("tlmLoaded", maidLoaded, "invitationVisible", invite,
                        "slotHeight", discussionTop - inviteTop, "reader", self, "post", detail(), "comment", comment));
                scrollDiscussion();
                capture("comment-readback.png");
                advance(Step.SAVE);
            }
            case SAVE -> {
                if (restart) {
                    pass("restart", galleryEvidence(List.of("privacy-feed.png", "privacy-author.png",
                            "restart-gallery.png", "comment-readback.png")));
                    advance(Step.DONE);
                    break;
                }
                int likes = detail().likeCount();
                int total = detail().commentCount();
                writeHandoff(output.resolve(BASELINE), new Baseline(role, self, peer, ProcessHandle.current().pid(),
                        publication, privateId, comment, likes, total));
                pass("interactions", List.of(alice ? "comment-live.png" : "comment-sent.png", "comment-readback.png"));
                pass("no-maid-invitation", List.of("comment-readback.png"));
                pass("private", List.of("privacy-feed.png", "privacy-author.png", BASELINE));
                if (alice) {
                    Shot readable = shots.get("public-feed.png");
                    require(readable.width() >= 1600 && readable.height() >= 900 && readable.mode().equals("FLOATING")
                            && readable.lastTouch() != null, "readable floating frame precondition failed: " + readable);
                    pass("readable", List.of("public-feed.png"));
                }
                advance(alice ? Step.LEAVE_AUTHOR : Step.DONE);
            }
            case LEAVE_AUTHOR -> {
                back();
                advance(Step.LEAVE_FEED);
            }
            case LEAVE_FEED -> {
                expect("AuthorSpacePage");
                back();
                advance(Step.LEAVE_CONTACTS);
            }
            case LEAVE_CONTACTS -> {
                expect("FeedPage");
                tab(PhoneOverlay.Tab.CONTACT);
                advance(Step.DONE);
            }
            case DONE -> throw new IllegalStateException("space already complete");
        }
        return step == Step.DONE;
    }

    private void prepareGallery() throws IOException {
        Files.createDirectories(PhotoLibrary.photoDir());
        var hashes = new ArrayList<String>();
        for (int i = 0; i < GALLERY.size(); i++) {
            FixturePhoto photo = GALLERY.get(i);
            var png = new BufferedImage(photo.width(), photo.height(), BufferedImage.TYPE_INT_RGB);
            var graphics = png.createGraphics();
            try {
                graphics.setColor(new Color(photo.color()));
                graphics.fillRect(0, 0, photo.width(), photo.height());
                graphics.setColor(Color.WHITE);
                graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 72));
                var metrics = graphics.getFontMetrics();
                String label = Integer.toString(i + 1);
                graphics.drawString(label, (photo.width() - metrics.stringWidth(label)) / 2,
                        (photo.height() + metrics.getAscent() - metrics.getDescent()) / 2);
            } finally {
                graphics.dispose();
            }
            require(ImageIO.write(png, "png", PhotoLibrary.photoDir().resolve(photo.file()).toFile()),
                    "PNG writer unavailable for " + photo.file());
            byte[] bytes = PhotoLibrary.readBytes(photo.file());
            require(bytes != null && bytes.length > 0, "fixture gallery image unreadable: " + photo.file());
            hashes.add(VoiceUploadProtocol.sha256Hex(bytes));
        }
        publication = new Publication(UUID.randomUUID().toString().substring(0, 13), null, List.copyOf(hashes));
    }

    private void loadBaseline() throws IOException {
        Baseline baseline = read(initial.resolve(prefix).resolve(BASELINE), Baseline.class);
        require(role.equals(baseline.role()) && self.equals(baseline.self()) && peer.equals(baseline.peer())
                && baseline.pid() != ProcessHandle.current().pid() && baseline.publication().postId() != null
                && baseline.publication().imageHashes().stream().distinct().count() == GALLERY.size()
                && baseline.privateId() != null && baseline.comment() != null && baseline.likes() == 1
                && baseline.comments() == 1, "invalid initial expectations for restart identity");
        observations.put("initialExpectations", baseline);
        publication = baseline.publication();
        privateId = baseline.privateId();
        comment = baseline.comment();
    }

    private void privacy(String key) throws ReflectiveOperationException {
        List<PostView> posts = timeline(key);
        PostView positive = find(posts, publication.publicText());
        checkPublic(positive, 1, 1);
        long publicIdMatches = posts.stream().filter(view -> publication.postId().equals(view.post().id())).count();
        require(publicIdMatches == 1, "expected one public post ID");
        PostView ownPrivate = find(posts, publication.privateText());
        long privateIdMatches = posts.stream().filter(view -> privateId.equals(view.post().id())).count();
        if (alice) {
            checkPrivate(ownPrivate);
            require(privateIdMatches == 1, "private ID count is not one");
        } else {
            require(ownPrivate == null && privateIdMatches == 0, "Bob received private marker or ID");
        }
        var assertion = new LinkedHashMap<String, Object>();
        assertion.put("publicMatches", 1);
        assertion.put("publicIdMatches", publicIdMatches);
        assertion.put("publicControl", positive);
        assertion.put("privateMarker", publication.privateText());
        assertion.put("privateMarkerMatches", ownPrivate == null ? 0 : 1);
        assertion.put("expectedPrivateId", privateId);
        assertion.put("privateIdMatches", privateIdMatches);
        assertion.put("rows", posts);
        assertion.put("nextCursor", 0);
        observations.put(key, assertion);
    }

    private List<PostView> timeline(String label) throws ReflectiveOperationException {
        Object page = PhoneOverlay.getCurrentPage();
        List<PostView> views = entries(field(page, "posts"), PostView.class);
        require((long) field(page, "nextCursor") == 0, "unexpected pagination in fixture: " + label);
        require(find(views, publication.cancelledText()) == null, "cancelled draft reached " + label);
        return views;
    }

    private static PostView find(List<PostView> entries, String text) {
        var matches = entries.stream().filter(view -> view.post().text().equals(text)).toList();
        require(matches.size() <= 1, "duplicate post marker: " + text);
        return matches.isEmpty() ? null : matches.getFirst();
    }

    private void checkPublic(PostView view, int likes, int total) {
        require(view != null, "public positive control missing");
        var post = view.post();
        require(post.id().equals(publication.postId()) && post.author().equals(aliceSubject)
                && post.text().equals(publication.publicText()) && post.playerVisibility() == PlayerVisibility.PUBLIC
                && post.images().size() == GALLERY.size()
                && post.images().stream().map(image -> image.sha256()).toList().equals(publication.imageHashes())
                && view.likeCount() == likes && view.likedByViewer() == (!alice && likes == 1)
                && view.commentCount() == total, "unexpected public readback: " + view);
    }

    private void checkPrivate(PostView view) {
        require(view != null && view.post().id().equals(privateId) && view.post().author().equals(aliceSubject)
                && view.post().playerVisibility() == PlayerVisibility.PRIVATE && view.post().image() == null
                && view.likeCount() == 0 && view.commentCount() == 0, "unexpected private readback: " + view);
    }

    private void checkAuthor() throws ReflectiveOperationException {
        require(aliceSubject.equals(field(expect("AuthorSpacePage"), "author")), "wrong author space");
    }

    private boolean timelineReady(String expected) throws ReflectiveOperationException {
        if (!is(expected)) return false;
        Object page = expect(expected);
        return (int) field(page, "loadedPages") > 0 && !flag(page, "loading") && !flag(page, "refreshing")
                && !flag(page, "refresh") && field(page, "status").equals("");
    }

    private boolean discussionReady() throws ReflectiveOperationException {
        if (!is("SpacePostPage")) return false;
        Object page = expect("SpacePostPage");
        return detail() != null && !flag(page, "loadingDetail") && !flag(page, "loadingComments")
                && !flag(page, "readDetail") && !flag(page, "readComments") && !flag(page, "sending")
                && field(page, "readError").equals("") && field(page, "status").equals("");
    }

    private boolean imageReady(PostView post) throws ReflectiveOperationException {
        Object cards = field(PhoneOverlay.getCurrentPage(), "cards");
        var failed = java.util.Set.class.cast(field(cards, "failedImages"));
        for (Object key : failed) {
            require(!post.post().id().equals(invoke(key, "postId")), "page could not render a transferred image");
        }
        var textures = Map.class.cast(field(cards, "textures"));
        var ready = new HashSet<String>();
        for (Object key : textures.keySet()) {
            if (post.post().id().equals(invoke(key, "postId"))) ready.add(String.class.cast(invoke(key, "hash")));
        }
        return ready.equals(new HashSet<>(publication.imageHashes()));
    }

    private static PostView detail() throws ReflectiveOperationException {
        return PostView.class.cast(field(expect("SpacePostPage"), "post"));
    }

    private static List<Comment> comments() throws ReflectiveOperationException {
        return entries(field(expect("SpacePostPage"), "comments"), Comment.class);
    }

    private Comment checkDiscussion() throws ReflectiveOperationException {
        checkPublic(detail(), 1, 1);
        require(detail().likers().size() == 1 && detail().likers().getFirst().subject().equals(bobSubject)
                && detail().likers().getFirst().name().equals("HuhuBob"), "discussion did not receive Bob's liker name");
        List<Comment> rows = comments();
        require((long) field(expect("SpacePostPage"), "nextCursor") == 0 && rows.size() == 1, "expected exactly one comment: " + rows);
        Comment found = rows.getFirst();
        require(found.author().equals(bobSubject) && found.text().equals(publication.commentText()),
                "unexpected comment: " + found);
        observations.put(step.name(), Map.of("post", detail(), "comments", rows, "nextCursor", 0));
        return found;
    }

    private boolean likeReady(boolean liked) throws ReflectiveOperationException {
        if (!discussionReady() || flag(expect("SpacePostPage"), "liking") || field(expect("SpacePostPage"), "card") == null) return false;
        if (detail().likedByViewer() != liked || System.nanoTime() - lastWrite < WRITE_GAP) return false;
        checkPublic(detail(), liked ? 1 : 0, 0);
        return true;
    }

    private void like(String name) throws ReflectiveOperationException {
        Object page = expect("SpacePostPage");
        Object card = field(page, "card");
        require(card != null, "discussion card layout missing");
        var bounds = invoke(invoke(card, "actions"), "like");
        contentClick(pad() + number(bounds, "center"),
                pad() + number(card, "actionTop") + number(page, "controlHeight") / 2.0, name);
        lastWrite = System.nanoTime();
    }

    private void tab(PhoneOverlay.Tab tab) throws ReflectiveOperationException {
        int slot = (PhoneOverlay.getPhoneWidth() - 16) / 3;
        int navHeight = (int) invokeStatic(PhoneOverlay.class, "bottomNavH");
        int raise = (int) invokeStatic(PhoneOverlay.class, "navRaise");
        click(8 + slot * (tab.ordinal() + .5), PhoneOverlay.getStatusBarHeight() + PhoneOverlay.getPhoneHeight()
                - raise - navHeight / 2.0, "switch to " + tab);
        require(PhoneOverlay.getActiveTab() == tab, "tab click did not select " + tab);
    }

    private void compose() throws ReflectiveOperationException {
        Object page = expect("FeedPage");
        int half = number(page, "headerButtonWidth");
        contentClick(2 * pad() + 1.5 * half,
                number(page, "composeTop") + number(page, "controlHeight") / 2.0, "new draft");
    }

    private void selectGalleryPhoto(String key) throws ReflectiveOperationException {
        Object page = expect("ComposePostPage");
        int index = entries(field(page, "gallery"), String.class).indexOf(key);
        require(index >= 0, "fixture image is missing from the album: " + key);
        int tile = number(page, "tile");
        int step = tile + pad();
        contentClick(pad() + index % 3 * step + tile / 2.0, pad() + index / 3 * step + tile / 2.0,
                "select album photo " + key);
    }

    private void checkDraftPhotos() throws ReflectiveOperationException {
        var photos = entries(field(expect("ComposePostPage"), "photos"), Object.class);
        require(photos.size() == GALLERY.size(), "draft did not retain all five selected photos");
        for (int i = 0; i < photos.size(); i++) {
            require(GALLERY.get(i).file().equals(invoke(photos.get(i), "albumKey"))
                            && invoke(photos.get(i), "bytes") instanceof byte[] bytes
                            && publication.imageHashes().get(i).equals(VoiceUploadProtocol.sha256Hex(bytes)),
                    "draft photo differs from selection at position " + (i + 1));
        }
    }

    private boolean observeViewerImage() throws ReflectiveOperationException {
        Object page = expect("SpaceImageViewerPage");
        int index = Integer.class.cast(field(page, "index"));
        require(index == VIEW_ORDER.get(viewerStep) && field(page, "status").equals(""),
                "unexpected viewer position or status: " + index + " " + field(page, "status"));
        var post = Post.class.cast(field(page, "post"));
        require(publication.postId().equals(post.id())
                        && post.images().stream().map(image -> image.sha256()).toList().equals(publication.imageHashes()),
                "viewer opened a different post or changed the image order");
        Object texture = field(page, "texture");
        if (texture == null) return false;
        FixturePhoto photo = GALLERY.get(index);
        int width = number(texture, "width");
        int height = number(texture, "height");
        require(width == photo.width() && height == photo.height(), "viewer loaded the wrong image at " + (index + 1));
        String screenshot = "gallery-image-" + (index + 1) + ".png";
        if (!shots.containsKey(screenshot)) capture(screenshot);
        viewedImages.add(new ViewedImage(index + 1, post.images().get(index).sha256(), width, height, screenshot));
        return true;
    }

    private List<String> galleryEvidence(List<String> files) {
        List<String> evidence = new ArrayList<>(files);
        evidence.addAll(viewedImages.stream().map(ViewedImage::screenshot).distinct().toList());
        return evidence;
    }

    private void viewerDirection(boolean right) throws ReflectiveOperationException {
        Object page = expect("SpaceImageViewerPage");
        int width = number(page, "width");
        int pad = pad();
        int half = (width - 3 * pad) / 2;
        int left = right ? width - pad - half : pad;
        int control = number(page, "controlHeight");
        int top = number(page, "contentViewHeight") - pad - control;
        contentClick(left + half / 2.0, top + control / 2.0, right ? "next photo" : "previous photo");
    }

    private List<GridTile> galleryGrid(PostView post, String key) throws ReflectiveOperationException {
        Object page = PhoneOverlay.getCurrentPage();
        TimelineCard card = timelineCard(post);
        Object grid = invoke(card.row(), "grid");
        var tiles = entries(invoke(grid, "tiles"), Object.class);
        int pad = pad();
        int left = 2 * pad;
        int width = number(page, "width") - 2 * left;
        int gap = Math.max(1, pad / 2);
        int side = (width - 2 * gap) / 3;
        int stride = side + gap;
        int top = card.top() + number(card.row(), "imageTop");
        int height = number(grid, "height");
        int right = number(page, "width") - left - (3 * side + 2 * gap);
        require(tiles.size() == GALLERY.size() && side > 0 && height == 2 * side + gap
                        && right >= left && right <= left + 2
                        && card.top() + number(card.row(), "actionTop") - (top + height) == pad,
                "invalid five-photo grid dimensions or margins on " + pageName());

        int view = number(page, "contentViewHeight");
        int offset = number(page, "scrollOffset");
        require(height <= view, "five-photo grid cannot fit in the screenshot viewport");
        int target = Math.clamp(offset, top + height - view, top);
        if (target != offset) {
            double delta = offset - target;
            scroll((delta + Math.copySign(0.5, delta)) / number(page, "scrollSpeed", Double.class), "show five-photo grid");
            offset = number(page, "scrollOffset");
        }
        require(top >= offset && top + height <= offset + view, "five-photo grid is clipped on " + pageName());
        int visibleTop = contentTop() + top - offset;
        var positions = new ArrayList<GridTile>();
        for (int i = 0; i < tiles.size(); i++) {
            Object tile = tiles.get(i);
            int x = number(tile, "x");
            int y = number(tile, "y");
            int tileWidth = number(tile, "width");
            int tileHeight = number(tile, "height");
            require(x == i % 3 * stride && y == i / 3 * stride && tileWidth == side && tileHeight == side,
                    "wrong position or size for gallery tile " + (i + 1) + " on " + pageName());
            positions.add(new GridTile(i + 1, post.post().images().get(i).sha256(), left + x, visibleTop + y,
                    tileWidth, tileHeight));
        }
        if (!imageReady(post)) return null;
        observations.put(key, Map.of("page", pageName(), "postId", post.post().id(), "tiles", positions,
                "leftMargin", left, "rightMargin", right, "gap", gap, "bottomMargin", pad,
                "viewportTop", contentTop(), "viewportHeight", view, "scrollOffset", offset));
        return positions;
    }

    private TimelineCard timelineCard(PostView post) throws ReflectiveOperationException {
        require(post != null, "no post for timeline card");
        Object page = PhoneOverlay.getCurrentPage();
        int top = number(page, "listHeaderHeight") + pad();
        for (Object row : entries(invoke(page, "rows"), Object.class)) {
            var view = PostView.class.cast(invoke(row, "view"));
            if (view.post().id().equals(post.post().id())) return new TimelineCard(row, top);
            top += number(row, "height") + pad();
        }
        throw new IllegalStateException("card layout missing for " + post.post().id());
    }

    private void cardAction(PostView post, String action) throws ReflectiveOperationException {
        TimelineCard card = timelineCard(post);
        Object page = PhoneOverlay.getCurrentPage();
        if (action.equals("author")) {
            int header = number(field(page, "cards"), "headerHeight");
            contentClick(pad() * 2 + 2, card.top() + pad() + header / 2.0, "open author space");
        } else {
            var bounds = invoke(invoke(card.row(), "actions"), "comments");
            contentClick(pad() + number(bounds, "center"),
                    card.top() + number(card.row(), "actionTop") + number(page, "controlHeight") / 2.0,
                    "open discussion");
        }
    }

    private static PhoneTextArea editor(String fieldName) throws ReflectiveOperationException {
        return PhoneTextArea.class.cast(field(PhoneOverlay.getCurrentPage(), fieldName));
    }

    private void edit(Minecraft mc, String editor, double x, double logicalY, String text) throws ReflectiveOperationException {
        if (editor.equals("input")) click(x, contentTop() + logicalY, "edit comment");
        else editorClick("body", "edit draft");
        require(mc.screen instanceof PhoneTextCaptureScreen, "space text capture did not open");
        var input = mc.screen;
        for (char ch : text.toCharArray()) require(input.charTyped(ch, 0), "space input rejected " + ch);
        require(input.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0) && mc.screen == null && editor(editor).value().equals(text),
                "space text was not committed");
    }

    private void editorClick(String part, String action) throws ReflectiveOperationException {
        Object box = invoke(invoke(expect("ComposePostPage"), "editorLayout"), part);
        contentClick(number(box, "x") + number(box, "width") / 2.0,
                number(box, "y") + number(box, "height") / 2.0, action);
    }

    private void topAction(boolean right, String action) throws ReflectiveOperationException {
        click(right ? PhoneOverlay.getPhoneWidth() - pad() : pad(),
                PhoneOverlay.getStatusBarHeight() + number(PhoneOverlay.getCurrentPage(), "contentTop") / 2.0, action);
    }

    private void back() throws ReflectiveOperationException {
        click(1, PhoneOverlay.getStatusBarHeight() + 2, "back");
    }

    private void contentClick(double x, double logicalY, String action) throws ReflectiveOperationException {
        Object page = PhoneOverlay.getCurrentPage();
        int view = number(page, "contentViewHeight");
        double shown = logicalY - number(page, "scrollOffset");
        if (shown < 0 || shown >= view) {
            scroll((view / 2.0 - shown) / number(page, "scrollSpeed", Double.class), "reveal " + action);
            shown = logicalY - number(page, "scrollOffset");
        }
        require(shown >= 0 && shown < view, "touch outside content viewport: " + action);
        click(x, contentTop() + shown, action);
    }

    private void scrollDiscussion() throws ReflectiveOperationException {
        Object page = expect("SpacePostPage");
        int max = number(page, "maxScroll");
        int offset = number(page, "scrollOffset");
        int view = number(page, "contentViewHeight");
        String geometry = " phone=" + PhoneOverlay.getPhoneWidth() + "x" + PhoneOverlay.getPhoneHeight()
                + " contentTop=" + contentTop() + " viewport=" + view + " offset=" + offset + " max=" + max;
        if (offset < max) {
            scroll(-(max - offset + 1.0) / number(page, "scrollSpeed", Double.class), "show latest comment");
        }
        offset = number(page, "scrollOffset");
        require(offset == max, "latest comment did not scroll into view:" + geometry);
        var rows = entries(field(page, "commentRows"), Object.class);
        require(rows.size() == 1, "comment layout missing:" + geometry);
        int commentTop = number(rows.getFirst(), "top") - offset;
        int commentBottom = commentTop + number(rows.getFirst(), "height");
        int actionTop = pad() + number(field(page, "card"), "actionTop") - offset;
        PhoneTextArea input = editor("input");
        int fixedBottom = view + number(page, "fixedHeight");
        observations.put(step.name() + "Viewport", Map.of("phoneWidth", PhoneOverlay.getPhoneWidth(),
                "phoneHeight", PhoneOverlay.getPhoneHeight(), "contentTop", contentTop(), "view", view,
                "offset", offset, "max", max, "commentTop", commentTop, "commentBottom", commentBottom,
                "actionTop", actionTop, "fixedBottom", fixedBottom));
        require(commentTop >= 0 && commentBottom <= view && input.y() >= view && input.height() > 0
                && input.y() + input.height() <= fixedBottom
                && contentTop() + fixedBottom <= PhoneOverlay.getStatusBarHeight() + PhoneOverlay.getPhoneHeight(),
                "discussion or composer outside viewport:" + geometry + " comment=" + commentTop + ".." + commentBottom
                        + " input=" + input.y() + " fixedBottom=" + fixedBottom);
        require(max > 0 || (actionTop >= 0 && actionTop + number(page, "controlHeight") <= view),
                "unscrolled discussion action bar outside viewport:" + geometry + " action=" + actionTop);
    }

    private void scroll(double delta, String action) throws ReflectiveOperationException {
        double x = PhoneOverlay.getPhoneWidth() / 2.0;
        double y = contentTop() + 2;
        touches.add(new Touch(action, pageName(), x, y, frame));
        int renderedY = (int) staticField(PhoneOverlay.class, "renderedPhoneY");
        require(PhoneOverlay.handleMouseScroll(PhoneOverlay.getPhoneX() + x, renderedY + y, delta), "phone scroll not accepted");
    }

    private void click(double x, double y, String action) {
        require(PhoneOverlay.isFloatingScreen() && x >= 0 && x < PhoneOverlay.getPhoneWidth()
                && y >= 0 && y < PhoneOverlay.getStatusBarHeight() + PhoneOverlay.getPhoneHeight(), "invalid fixture touch " + action);
        touches.add(new Touch(action, pageName(), x, y, frame));
        NoMaidPlayerChatUiAcceptanceDriver.click(x, y, "space " + action);
    }

    private static int contentTop() throws ReflectiveOperationException {
        return PhoneOverlay.getStatusBarHeight() + number(PhoneOverlay.getCurrentPage(), "contentTop");
    }

    private static int pad() throws ReflectiveOperationException {
        Object page = PhoneOverlay.getCurrentPage();
        return number(page, "pad");
    }

    private void advance(Step next) {
        step = next;
        stepAt = System.nanoTime();
        stepFrame = frame;
    }

    private void capture(String file) {
        require(pendingShot == null, "overlapping space screenshots");
        pendingShot = file;
    }

    void render(Minecraft mc) {
        if (pendingShot == null) return;
        String file = pendingShot;
        pendingShot = null;
        try {
            takeShot(mc, file);
        } catch (Exception e) {
            shotError = new IOException("space screenshot failed: " + file, e);
        }
    }

    private void takeShot(Minecraft mc, String file) throws IOException {
        var window = mc.getWindow();
        Path path = output.resolve(file);
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            if (image == null) throw new IOException("screenshot unavailable");
            image.writeToFile(path);
            if (Files.size(path) == 0) throw new IOException("empty screenshot " + file);
            var camera = mc.getCameraEntity();
            shots.put(file, new Shot(file, pageName(), PhoneOverlay.getRenderMode().name(), image.getWidth(),
                    image.getHeight(), window.getGuiScale(), mc.options.guiScale().get(), mc.options.fov().get(),
                    camera == null ? null : camera.getXRot(), PhoneOverlay.getPhoneWidth(), PhoneOverlay.getPhoneHeight(),
                    frame, touches.isEmpty() ? null : touches.getLast()));
        }
    }

    private void pass(String id, List<String> files) {
        require(files.stream().allMatch(file -> Files.isRegularFile(output.resolve(file))), "missing evidence file for " + id);
        passed.put(prefix + "-space-" + id, files);
    }

    void writeReceipt(Minecraft mc, String reason, Map<String, Object> checks) throws IOException {
        Files.createDirectories(output);
        if (!reason.equals("completed")) {
            try {
                takeShot(mc, "space-failure.png");
            } catch (Exception e) {
                observations.put("failureScreenshotError", e.toString());
            }
        }
        var report = new LinkedHashMap<String, Object>();
        report.put("role", role);
        report.put("self", self);
        report.put("peer", peer);
        report.put("pid", ProcessHandle.current().pid());
        report.put("phase", restart ? "restart" : "initial");
        report.put("step", step);
        report.put("reason", reason);
        report.put("pageStatus", pageStatus());
        report.put("publication", publication);
        report.put("expectedPrivateId", privateId);
        report.put("touchCoordinateSpace", "phone-local GUI pixels");
        report.put("touches", touches);
        report.put("viewerSequence", viewedImages);
        report.put("screenshots", shots);
        report.put("assertions", observations);
        Files.writeString(output.resolve(REPORT), JSON.toJson(report));

        List<String> ids = restart ? List.of("restart") : alice
                ? List.of("public", "interactions", "no-maid-invitation", "private", "readable")
                : List.of("public", "interactions", "no-maid-invitation", "private");
        for (String suffix : ids) {
            String id = prefix + "-space-" + suffix;
            List<String> files = new ArrayList<>();
            files.add(REPORT);
            files.addAll(passed.getOrDefault(id, List.of()));
            if (!passed.containsKey(id) && shots.containsKey("space-failure.png")) files.add("space-failure.png");
            checks.put(id, Map.of("status", passed.containsKey(id) ? "passed" : "failed", "evidence", files));
        }
    }

    private static <T> T read(Path path, Class<T> type) throws IOException {
        return JSON.fromJson(Files.readString(path), type);
    }

    private static void writeHandoff(Path target, Object data) throws IOException {
        Path pending = target.resolveSibling(target.getFileName() + ".pending");
        Files.writeString(pending, JSON.toJson(data));
        Files.move(pending, target, StandardCopyOption.ATOMIC_MOVE);
    }

    private String pageStatus() {
        Object page = PhoneOverlay.getCurrentPage();
        try {
            return switch (pageName()) {
                case "FeedPage", "AuthorSpacePage" -> pageName() + " pages=" + field(page, "loadedPages")
                        + " loading=" + field(page, "loading") + " status=" + field(page, "status");
                case "SpacePostPage" -> pageName() + " post=" + detail() + " comments=" + comments()
                        + " status=" + field(page, "status") + " readError=" + field(page, "readError");
                case "ComposePostPage" -> pageName() + " publishing=" + field(page, "publishing") + " status=" + field(page, "status");
                default -> pageName();
            };
        } catch (ReflectiveOperationException e) {
            return pageName() + " inspection failed: " + e;
        }
    }

    private static boolean is(String name) { return pageName().equals(name); }

    private static String pageName() {
        var page = PhoneOverlay.getCurrentPage();
        return page == null ? "none" : page.getClass().getSimpleName();
    }

    private static Object expect(String name) {
        require(is(name), "expected " + name + ", found " + pageName());
        return PhoneOverlay.getCurrentPage();
    }

    private static <T> List<T> entries(Object value, Class<T> type) {
        require(value instanceof List<?>, "expected page list of " + type.getSimpleName());
        return ((List<?>) value).stream().map(type::cast).toList();
    }

    private static boolean flag(Object target, String name) throws ReflectiveOperationException {
        return (boolean) field(target, name);
    }

    private static int number(Object target, String name) throws ReflectiveOperationException {
        return number(target, name, Integer.class);
    }

    private static <T extends Number> T number(Object target, String name, Class<T> type) throws ReflectiveOperationException {
        return type.cast(invoke(target, name));
    }

    private static Object field(Object target, String name) throws ReflectiveOperationException {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            for (var field : type.getDeclaredFields()) {
                if (field.getName().equals(name)) {
                    field.setAccessible(true);
                    return field.get(target);
                }
            }
        }
        throw new NoSuchFieldException(target.getClass().getName() + "." + name);
    }

    private static Object invoke(Object target, String name) throws ReflectiveOperationException {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            for (var method : type.getDeclaredMethods()) {
                if (method.getName().equals(name) && method.getParameterCount() == 0) {
                    method.setAccessible(true);
                    return method.invoke(target);
                }
            }
        }
        throw new NoSuchMethodException(target.getClass().getName() + "." + name + "()");
    }

    private static Object invokeStatic(Class<?> type, String name) throws ReflectiveOperationException {
        var method = type.getDeclaredMethod(name);
        method.setAccessible(true);
        return method.invoke(null);
    }
}
