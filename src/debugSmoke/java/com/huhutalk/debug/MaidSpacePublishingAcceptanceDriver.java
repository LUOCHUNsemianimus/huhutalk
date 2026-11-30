package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.huhutalk.HuhuTalk;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.common.space.SpaceModels.PostView;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.integration.gazette.PublicGazetteIssues;
import com.huhutalk.integration.gazette.PublicGazetteIssues.Issue;
import com.huhutalk.integration.maid.MaidSpacePublishing;
import com.huhutalk.network.S2CSpacePacket;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/** Runs the product scheduler and reads its results through the phone's space protocol. */
@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class MaidSpacePublishingAcceptanceDriver {
    private static final String PUBLISHING = "maid-space-publishing";
    private static final String NO_GAZETTE = "maid-space-no-gazette";
    private static final String PROFILE = System.getProperty("huhutalk.acceptanceProfile", "");
    private static final boolean ENABLED = PUBLISHING.equals(PROFILE) || NO_GAZETTE.equals(PROFILE);
    private static final String MOD_ID = "villagegazette";
    private static final String GAZETTE_VERSION = "0.1.0";
    private static final String HANDOFF = "restart-ready.json";
    private static final String RESTART_RESULT = "restart-result.json";
    private static final String ABSENT_RESULT = "no-gazette.json";
    private static final int POLL_TICKS = 200;
    private static final long COOLDOWN = Duration.ofMinutes(30).toMillis();
    private static final long MAX_INTERVAL = Duration.ofMinutes(90).toMillis();
    private static final long NO_NEWS_RECHECK = Duration.ofMinutes(5).toMillis();
    private static final long TIMEOUT = Duration.ofSeconds(90).toNanos();
    private static final int ISSUE_NUMBER = 72031;
    private static final long FACT_ID = 72031001L;
    private static final String FACT_KEY = "gazette:fact:" + FACT_ID;
    private static final String ISSUE_TITLE = "村民报社 第" + ISSUE_NUMBER + "期";
    private static final String EVENT = "红铜钟测绘队 在地下采掘，破坏矿石或岩石 137 块。";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static Run run;
    private static volatile UUID phoneViewer;

    private MaidSpacePublishingAcceptanceDriver() {}

    @SubscribeEvent
    public static void onStarted(ServerStartedEvent event) {
        if (!ENABLED || !(event.getServer() instanceof IntegratedServer server)) return;
        String output = System.getProperty("huhutalk.acceptanceOutput");
        String world = System.getProperty("huhutalk.voiceBubbleSmokeWorld");
        if (output == null || output.isBlank() || world == null || world.isBlank()) {
            HuhuTalk.LOGGER.error("Maid space acceptance requires the fixed host output and world paths");
            Minecraft.getInstance().execute(() -> Minecraft.getInstance().stop());
            return;
        }
        run = new Run(server, Path.of(output));
        run.checked(() -> run.prepare(Path.of(world)));
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post event) {
        Run current = run;
        if (current != null && event.getServer() == current.server) current.checked(current::tick);
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        if (!ENABLED) return;
        var player = Minecraft.getInstance().player;
        phoneViewer = player != null && SpaceClient.available() ? player.getUUID() : null;
    }

    private static final class Run {
        private final MinecraftServer server;
        private final Path output;
        private final Path scheduleFile;
        private final long started = System.nanoTime();
        private final boolean absent = NO_GAZETTE.equals(PROFILE);
        private final String phase = System.getProperty("huhutalk.acceptancePhase", "initial");
        private final boolean restart = "restart".equals(phase);

        private Step step = Step.JOIN;
        private ModState mod;
        private EntityMaid maid;
        private String stableId;
        private Identity identity;
        private ServerPlayer owner;
        private Initial initial;
        private Issue issue;
        private String printedEvent;
        private ScheduleState original;
        private ScheduleState armed;
        private ScheduleState after;
        private long armedAt;
        private long observedAt;
        private int beforeTick;
        private int afterTick;
        private List<Post> before;
        private List<Post> postsAfter;

        Run(MinecraftServer server, Path output) {
            this.server = server;
            this.output = output;
            scheduleFile = server.getWorldPath(LevelResource.ROOT).resolve("huhutalk_space/maid-news.json");
        }

        void prepare(Path expectedWorld) throws IOException, ReflectiveOperationException {
            require(server.getWorldPath(LevelResource.ROOT).toRealPath().equals(expectedWorld.toRealPath()),
                    "The fixture opened a different world");
            require("initial".equals(phase) || (restart && !absent), "Unexpected fixture phase " + phase);
            require(server.getTickCount() < POLL_TICKS, "The first production poll has already elapsed");
            mod = modState();
            if (absent) {
                require(!mod.loaded() && !mod.lookupAvailable(), "VillageGazette is installed in the absence profile");
            } else {
                require(mod.loaded() && GAZETTE_VERSION.equals(mod.version()) && mod.lookupAvailable(),
                        "The publishing profile requires VillageGazette " + GAZETTE_VERSION + " with lookup v1");
            }

            JsonObject snapshot;
            if (restart) {
                initial = read(output.resolve(HANDOFF), Initial.class);
                require(initial.pid() != ProcessHandle.current().pid(), "Restart reused the first JVM");
                stableId = initial.maid().stableId();
                snapshot = read(scheduleFile, JsonObject.class);
                original = schedule(snapshot);
                require(original.equals(initial.after()), "Persisted next trigger, cooldown or used material changed");
                readPublicIssue();
                require(issue.equals(initial.issue()) && printedEvent.equals(initial.printedEvent()),
                        "Restart did not read the same published issue");
            } else {
                maid = new EntityMaid(server.overworld());
                stableId = MaidStableIdHelper.getOrCreateStableId(maid);
                require(maid instanceof StableIdProvider provider && stableId.equals(provider.getStableId()),
                        "Fixture maid has no stable ID");
                snapshot = Files.notExists(scheduleFile) ? emptySchedule() : read(scheduleFile, JsonObject.class);
                require(!snapshot.getAsJsonObject("maids").has(stableId), "Fixture maid already has a schedule");
                if (!absent) {
                    require(!usedMaterial(snapshot).contains(FACT_KEY), "Fixture fact was already consumed");
                    restorePublication(server);
                    readPublicIssue();
                }
            }
            // Stage an expired timestamp before the service opens its world-local schedule.
            // On restart only the two times change, after checking the original saved state above.
            armedAt = System.currentTimeMillis();
            JsonObject entry = restart ? scheduleEntry(snapshot) : new JsonObject();
            entry.addProperty("nextAt", armedAt - 1);
            entry.addProperty("cooldownUntil", restart ? armedAt - 1 : 0L);
            snapshot.getAsJsonObject("maids").add(stableId, entry);
            Files.createDirectories(scheduleFile.getParent());
            write(scheduleFile, snapshot);
            armed = schedule(snapshot);
        }

        void tick() throws IOException {
            require(System.nanoTime() - started < TIMEOUT, "Timed out in " + step);
            if (step == Step.JOIN) {
                UUID viewer = phoneViewer;
                if (viewer == null) return;
                owner = server.getPlayerList().getPlayer(viewer);
                if (owner == null) return;
                require(owner.serverLevel() == server.overworld(), "Fixture owner is outside the overworld");
                if (restart) {
                    maid = MaidStableIdHelper.findMaid(server, stableId);
                    if (maid == null) return;
                    identity = identify();
                    require(identity.equals(initial.maid()), "Restart loaded a different maid or owner");
                }
                step = Step.BASELINE_READ;
                request(() -> SpaceClient.author(SpaceSubject.maid(stableId), 0, 2), this::baselineRead);
            } else if (step == Step.WAIT_POLL && server.getTickCount() - beforeTick > POLL_TICKS) {
                require(identify().equals(identity), "Maid changed during the production polling window");
                require(mod.equals(modState()), "Gazette availability changed during the poll");
                afterTick = server.getTickCount();
                observedAt = System.currentTimeMillis();
                after = schedule(read(scheduleFile, JsonObject.class));
                if (absent) {
                    require(after.equals(armed), "The absent-Gazette poll changed the expired schedule");
                } else {
                    Issue expected = issue;
                    readPublicIssue();
                    require(issue.equals(expected), "The public source changed during scheduling");
                    verifySchedule();
                }
                step = Step.FINAL_READ;
                request(() -> SpaceClient.author(SpaceSubject.maid(stableId), 0, 2), this::finalRead);
            }
        }

        private void baselineRead(S2CSpacePacket.Result reply) {
            before = authorPosts(reply);
            require(before.equals(restart ? List.of(initial.post()) : List.of()),
                    "Phone/server baseline differs from the expected posts");
            if (!restart) {
                maid.setPos(owner.getX() + 2.0, owner.getY(), owner.getZ() + 1.0);
                maid.setTame(true, true);
                maid.setOwnerUUID(owner.getUUID());
                maid.setPersistenceRequired();
                maid.setNoAi(true);
                maid.setInvulnerable(true);
                require(owner.serverLevel().addFreshEntity(maid), "Fixture maid spawn was rejected");
                identity = identify();
            }
            beforeTick = server.getTickCount();
            step = Step.WAIT_POLL;
        }

        private void finalRead(S2CSpacePacket.Result reply) throws IOException {
            postsAfter = authorPosts(reply);
            if (absent) {
                require(postsAfter.equals(before), "The absence profile created a maid post");
                write(output.resolve(ABSENT_RESULT), Map.of(
                        "modList", mod, "maid", identity, "state", "waiting_for_public_source",
                        "poll", pollWindow(), "scheduleBefore", armed, "scheduleAfter", after,
                        "phoneBefore", before, "phoneAfter", postsAfter));
                receipt(Map.of(
                        "maid-space-gazette-absent", passed(ABSENT_RESULT),
                        "maid-space-schedule-no-news", passed(ABSENT_RESULT)));
                stop();
                return;
            }
            require(postsAfter.size() == 1, "Expected one scheduled post, got " + postsAfter.size());
            Post post = postsAfter.getFirst();
            require(post.author().equals(SpaceSubject.maid(stableId)) && post.image() == null
                            && post.text().contains(printedEvent) && !post.text().contains("（事实#"),
                    "The post does not carry the printed public event");
            if (restart) require(postsAfter.equals(before), "The replay changed the original post or added another");
            step = Step.DETAIL_READ;
            request(() -> SpaceClient.detail(post.id()), result -> finishPostRead(result, post));
        }

        private void finishPostRead(S2CSpacePacket.Result reply, Post post) throws IOException {
            require(reply instanceof S2CSpacePacket.Details detail && post.equals(detail.view().post()),
                    "The phone detail reply does not match the author-space reply");
            if (!restart) {
                require(server.saveEverything(true, true, false), "The integrated server did not save the world");
                write(output.resolve(HANDOFF), new Initial(ProcessHandle.current().pid(), mod, identity, issue,
                        printedEvent, pollWindow(), before, post, armed, after, "VillageGazette published lookup v1"));
            } else {
                write(output.resolve(RESTART_RESULT), Map.of(
                        "status", "passed", "pid", ProcessHandle.current().pid(), "modList", mod, "maid", identity,
                        "publicLookup", issue, "scheduleRestored", original, "scheduleArmed", armed,
                        "scheduleAfterReplay", after, "phoneBeforeAndAfterReplay", postsAfter, "poll", pollWindow()));
                receipt(Map.of(
                        "maid-space-auto-post", passed(HANDOFF),
                        "maid-space-gazette-present", passed(HANDOFF, RESTART_RESULT),
                        "maid-space-no-duplicate", passed(HANDOFF, RESTART_RESULT),
                        "maid-space-reload", passed(HANDOFF, RESTART_RESULT)));
            }
            stop();
        }

        private Identity identify() {
            require(server.getPlayerList().getPlayer(owner.getUUID()) == owner
                            && MaidSpacePublishing.isEligible(maid) && owner.getUUID().equals(maid.getOwnerUUID())
                            && maid instanceof StableIdProvider provider && stableId.equals(provider.getStableId()),
                    "Expected the original loaded, eligible maid and connected owner");
            return new Identity(stableId, maid.getUUID(), owner.getUUID());
        }

        private void readPublicIssue() throws IOException {
            List<Issue> issues = PublicGazetteIssues.read(server);
            require(issues.size() == 1, "Expected exactly one issue from the published lookup, got " + issues.size());
            issue = issues.getFirst();
            String factSuffix = "（事实#" + FACT_ID + "）";
            List<String> matches = issue.excerpt().lines().map(String::strip)
                    .filter(line -> line.contains(EVENT) && line.endsWith(factSuffix)).toList();
            require(ISSUE_TITLE.equals(issue.title()) && matches.size() == 1,
                    "Published lookup did not return the fixture headline and printed event");
            printedEvent = matches.getFirst().substring(0, matches.getFirst().length() - factSuffix.length());
        }

        private void verifySchedule() {
            if (restart) {
                require(after.usedMaterial().equals(original.usedMaterial())
                                && after.cooldownUntil() == armed.cooldownUntil()
                                && duringPoll(after.nextAt() - NO_NEWS_RECHECK),
                        "The expired replay did not advance to the no-news recheck with the same used material");
            } else {
                var expectedUsed = new HashSet<>(armed.usedMaterial());
                require(expectedUsed.add(FACT_KEY) && expectedUsed.equals(new HashSet<>(after.usedMaterial()))
                                && duringPoll(after.cooldownUntil() - COOLDOWN)
                                && after.nextAt() >= after.cooldownUntil()
                                && after.nextAt() <= after.cooldownUntil() - COOLDOWN + MAX_INTERVAL,
                        "Production did not consume the fact and persist its next trigger and cooldown");
            }
        }

        private boolean duringPoll(long time) {
            return time >= armedAt && time <= observedAt;
        }

        private PollWindow pollWindow() {
            return new PollWindow(beforeTick, afterTick, POLL_TICKS, armedAt, observedAt);
        }

        private JsonObject scheduleEntry(JsonObject snapshot) {
            return snapshot.getAsJsonObject("maids").getAsJsonObject(stableId);
        }

        private ScheduleState schedule(JsonObject snapshot) {
            require(snapshot.get("schema").getAsInt() == 1, "Unexpected world schedule schema");
            JsonObject entry = scheduleEntry(snapshot);
            require(entry != null && (!entry.has("pending") || entry.get("pending").isJsonNull()),
                    "Missing schedule or unresolved pending publication for " + stableId);
            return new ScheduleState(entry.get("nextAt").getAsLong(), entry.get("cooldownUntil").getAsLong(),
                    usedMaterial(snapshot));
        }

        private void request(Supplier<CompletableFuture<S2CSpacePacket.Result>> send,
                             ReplyHandler receive) {
            UUID viewer = owner.getUUID();
            Minecraft client = Minecraft.getInstance();
            client.execute(() -> {
                try {
                    require(client.player != null && viewer.equals(client.player.getUUID()) && SpaceClient.available(),
                            "The owner has no connected phone space session");
                    send.get().whenComplete((reply, error) -> server.execute(() -> checked(() -> {
                        if (error != null) throw new IllegalStateException("Phone space request failed", error);
                        receive.accept(reply);
                    })));
                } catch (RuntimeException failure) {
                    server.execute(() -> checked(() -> { throw failure; }));
                }
            });
        }

        private void receipt(Map<String, Check> checks) throws IOException {
            write(output.resolve("acceptance.json"),
                    Map.of("schema", 1, "profile", PROFILE, "completed", true, "checks", checks));
        }

        private void checked(Action action) {
            if (step == Step.FINISHED) return;
            try {
                action.run();
            } catch (IOException | ReflectiveOperationException | RuntimeException | LinkageError failure) {
                HuhuTalk.LOGGER.error("Maid space acceptance failed in {} at server tick {}",
                        step, server.getTickCount(), failure);
                try {
                    write(output.resolve("acceptance.json"), Map.of(
                            "schema", 1, "profile", PROFILE, "completed", false, "checks", Map.of(),
                            "phase", phase, "step", step.name(), "error", failure.toString()));
                } catch (IOException writeFailure) {
                    HuhuTalk.LOGGER.error("Could not save maid space acceptance failure", writeFailure);
                }
                stop();
            }
        }

        private void stop() {
            step = Step.FINISHED;
            Minecraft.getInstance().execute(() -> Minecraft.getInstance().stop());
        }
    }

    private static List<Post> authorPosts(S2CSpacePacket.Result reply) {
        if (reply instanceof S2CSpacePacket.Posts posts) {
            require(posts.page().nextCursor() == 0, "Fixture maid has more than one page of posts");
            return posts.page().entries().stream().map(PostView::post).toList();
        }
        throw new IllegalStateException("Expected a phone author-space response, got " + reply);
    }

    private static ModState modState() {
        ModList mods = ModList.get();
        return new ModState(mods.isLoaded(MOD_ID), mods.getModContainerById(MOD_ID)
                .map(container -> container.getModInfo().getVersion().toString()).orElse(null),
                PublicGazetteIssues.isAvailable());
    }

    private static void restorePublication(MinecraftServer server) throws ReflectiveOperationException {
        // The fixed runtime jar is optional and stays off the driver's compile classpath.
        Class<?> dataType = Class.forName("com.villagegazette.data.GazetteSavedData");
        Class<?> publisherType = Class.forName("com.villagegazette.data.Publisher");
        Class<?> publicationType = Class.forName("com.villagegazette.data.Publication");
        Object data = dataType.getMethod("get", MinecraftServer.class).invoke(null, server);
        Object state = dataType.getMethod("state").invoke(data);
        Object publisher = publisherType.getField("VILLAGE_GAZETTE").get(null);
        Object byline = publisherType.getMethod("byline").invoke(publisher);
        long time = server.overworld().getGameTime();
        long day = Math.floorDiv(time, 24000L);
        List<String> pages = List.of(ISSUE_TITLE + "\n" + byline + "\n第" + day + "日 · 据世界纪事整理",
                "第" + day + "日，" + EVENT + "（事实#" + FACT_ID + "）");
        Object publication = publicationType.getConstructor(publisherType, boolean.class, int.class, long.class,
                        long.class, String.class, String.class, List.class, List.class, boolean.class)
                .newInstance(publisher, false, ISSUE_NUMBER, time, day, ISSUE_TITLE, byline, pages, List.of(FACT_ID), false);
        state.getClass().getMethod("restorePublication", publicationType).invoke(state, publication);
        dataType.getMethod("changed").invoke(data);
    }

    private static JsonObject emptySchedule() {
        JsonObject snapshot = new JsonObject();
        snapshot.addProperty("schema", 1);
        snapshot.add("maids", new JsonObject());
        snapshot.add("usedTitles", new JsonArray());
        return snapshot;
    }

    private static List<String> usedMaterial(JsonObject snapshot) {
        return snapshot.getAsJsonArray("usedTitles").asList().stream()
                .map(value -> value.getAsString()).sorted().toList();
    }

    private static <T> T read(Path file, Class<T> type) throws IOException {
        T value = GSON.fromJson(Files.readString(file), type);
        require(value != null, "Empty fixture input " + file);
        return value;
    }

    private static void write(Path file, Object value) throws IOException {
        Files.writeString(file, GSON.toJson(value));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    private static Check passed(String... evidence) {
        return new Check("passed", List.of(evidence));
    }

    private enum Step { JOIN, BASELINE_READ, WAIT_POLL, FINAL_READ, DETAIL_READ, FINISHED }

    @FunctionalInterface
    private interface Action {
        void run() throws IOException, ReflectiveOperationException;
    }

    @FunctionalInterface
    private interface ReplyHandler {
        void accept(S2CSpacePacket.Result reply) throws IOException;
    }

    private record ModState(boolean loaded, String version, boolean lookupAvailable) {}
    private record Identity(String stableId, UUID entityId, UUID ownerId) {}
    private record ScheduleState(long nextAt, long cooldownUntil, List<String> usedMaterial) {}
    private record PollWindow(int beforeTick, int afterTick, int intervalTicks, long armedAt, long observedAt) {}
    private record Check(String status, List<String> evidence) {}
    private record Initial(long pid, ModState modList, Identity maid, Issue issue, String printedEvent, PollWindow poll,
                           List<Post> phoneBefore, Post post, ScheduleState armed, ScheduleState after, String source) {}
}
