package com.huhutalk.debug;

import com.google.gson.GsonBuilder;
import com.huhutalk.HuhuTalk;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneTextInput;
import com.huhutalk.client.assist.AskAiClient;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.Interaction;
import com.huhutalk.core.social.SocialPolicyStore.Restrictions;
import com.huhutalk.core.social.SocialPolicyStore.WorldPolicy;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.AskAiPage;
import com.huhutalk.phone.pages.MainPage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import org.lwjgl.glfw.GLFW;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
final class AskAiDiagnosticsAcceptanceDriver {
    private static final String PROFILE = "ask-ai-diagnostics";
    private static final WorldPolicy NORMAL = WorldPolicy.DEFAULT.withBudget(17, false, false);
    private static final Pattern KEY = Pattern.compile("(?i)\\bsk-[a-z0-9_-]{12,}\\b");
    private static final Restrictions CONTACTS = new Restrictions(false, false, false, false, true, true, true, false);

    private record Trial(String id, WorldPolicy world, Restrictions owner, String question,
                         String snapshotFact, String[] answerPatterns) {}

    private static final List<Trial> TRIALS = List.of(
            new Trial("working", NORMAL, CONTACTS, "现在主动私聊允许吗？全服的每日互动额度设的是几次？",
                    "允许主动私聊：开", new String[]{"17", "允许|可以|已开启"}),
            new Trial("paused-budget", NORMAL.withBudget(17, false, true), CONTACTS, "主动私聊为什么用不了？",
                    "自动互动调用 关", new String[]{"自动互动|调用|暂停", "恢复|打开|开启|启用"}),
            new Trial("zero-budget", NORMAL.withBudget(0, false, false), CONTACTS, "我打开了主动私聊，为什么用不了？",
                    "当前额度是否用完：开", new String[]{"额度|预算", "0|零|用完|耗尽", "提高|增加|上调|设定|设为|调整|大于|正数|调高|非零|不限"}),
            new Trial("world-block", NORMAL.withChannels(true, false, Interaction.COMMENT_AND_REPLY), CONTACTS,
                    "主动私聊为什么用不了？我这边开关开着。", "私聊 关",
                    new String[]{"全服|世界|服务器", "关闭|禁止|禁用|限制|是关|设为关|未开启", "开启|打开|管理员"}),
            new Trial("greeting-block", NORMAL,
                    new Restrictions(false, false, false, false, false, true, true, false),
                    "女仆已经打开主动视频，为什么用不了？", "允许事件视频来电：关",
                    new String[]{"事件|问候", "总开关|问候.*关|问候.*未开", "开启|打开"}));

    private static final Map<String, Object> checks = new LinkedHashMap<>();
    private static AskAiPage page;
    private static int trialIndex;
    private static long stageStart;
    private static long screenshotAfter;
    private static String screenshot;
    private static CompletableFuture<Void> settings;
    private static boolean asked;
    private static boolean done;

    private static boolean enabled() {
        return PROFILE.equals(System.getProperty("huhutalk.acceptanceProfile"));
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (!enabled() || done) return;
        var mc = Minecraft.getInstance();
        if (mc.player == null || mc.getSingleplayerServer() == null || mc.screen != null) return;
        try {
            if (screenshot != null) return;
            if (page == null) {
                openApp(mc);
                return;
            }
            if (trialIndex == TRIALS.size()) {
                finish(mc);
                return;
            }
            Trial trial = TRIALS.get(trialIndex);
            if (settings == null) {
                settings = configure(mc, trial);
                stageStart = System.nanoTime();
                return;
            }
            if (System.nanoTime() - stageStart > 45_000_000_000L) throw new IllegalStateException("trial timeout");
            if (!settings.isDone()) return;
            settings.join();
            if (!asked) {
                ((PhoneTextInput) field("questionInput").get(page)).value(trial.question());
                PhoneOverlay.requestRedraw();
                Method ask = AskAiPage.class.getDeclaredMethod("ask");
                ask.setAccessible(true);
                ask.invoke(page);
                asked = true;
                return;
            }
            String answer = (String) field("answer").get(page);
            String status = (String) field("status").get(page);
            if ("reading_settings".equals(status) || "waiting".equals(status)) return;
            String facts = (String) field("liveSettings").get(page);
            boolean matched = status.isEmpty() && !answer.isBlank() && facts.contains(trial.snapshotFact());
            var verdict = new LinkedHashMap<String, Boolean>();
            for (String expression : trial.answerPatterns()) {
                boolean found = Pattern.compile(expression).matcher(answer).find();
                verdict.put(expression, found);
                matched &= found;
            }
            boolean relevantOnly = !answer.contains("自由世界") && !answer.contains("群提醒");
            verdict.put("excludesUnrelatedSwitches", relevantOnly);
            matched &= relevantOnly;
            String report = trial.id() + ".json";
            write(report, Map.of("question", trial.question(), "serverWorld", trial.world(),
                    "serverOwner", trial.owner(), "settingsRead", facts, "answer", AskAiClient.redact(answer),
                    "status", status, "assertions", verdict, "snapshotMatches", facts.contains(trial.snapshotFact())));
            boolean takeReplyShot = trialIndex == 0 || trialIndex == TRIALS.size() - 1;
            if (takeReplyShot) {
                captureLater(trial.id() + ".png");
                field("showSettings").setBoolean(page, trialIndex != 0);
                PhoneOverlay.requestRedraw();
            }
            checks.put(trial.id(), Map.of("status", matched ? "passed" : "failed",
                    "evidence", takeReplyShot ? List.of(report, trial.id() + ".png") : List.of(report)));
            trialIndex++;
            asked = false;
            settings = null;
        } catch (Exception failure) {
            fail(mc, failure);
        }
    }

    private static void openApp(Minecraft mc) throws Exception {
        if (!PhoneOverlay.isVisible()) {
            PhoneOverlay.toggle();
            return;
        }
        if (!(PhoneOverlay.getCurrentPage() instanceof MainPage)) return;
        int[] center = MainPage.appIconCenterScreen(4);
        if (center == null) return;
        if (!checks.containsKey("desktop")) {
            captureLater("desktop.png");
            checks.put("desktop", Map.of("status", "passed", "evidence", List.of("desktop.png", "composer.png")));
            return;
        }
        String keyText = Files.readString(Path.of(System.getenv("HUHUTALK_ASK_AI_FIXTURE_KEY_FILE")));
        var matcher = KEY.matcher(keyText);
        if (!matcher.find()) throw new IllegalStateException("No key candidate in configured file");
        String key = matcher.group();
        if (matcher.find() || !AskAiClient.setKey(key)) throw new IllegalStateException("Invalid fixture credential file");

        int x = center[0] - PhoneOverlay.getPhoneX();
        int y = center[1] - PhoneOverlay.getPhoneY();
        PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS);
        PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_RELEASE);
        if (!(PhoneOverlay.getCurrentPage() instanceof AskAiPage opened)) throw new IllegalStateException("Desktop app did not open");
        page = opened;
        captureLater("composer.png");
    }

    private static CompletableFuture<Void> configure(Minecraft mc, Trial trial) {
        var ready = new CompletableFuture<Void>();
        var server = mc.getSingleplayerServer();
        var owner = mc.player.getUUID();
        server.execute(() -> {
            try {
                var store = SpaceService.socialPolicy(server);
                store.setWorld(trial.world());
                store.setOwnerRestrictions(owner, trial.owner());
                ready.complete(null);
            } catch (Exception failure) {
                ready.completeExceptionally(failure);
            }
        });
        return ready;
    }

    private static void captureLater(String file) {
        screenshot = file;
        screenshotAfter = System.nanoTime() + 700_000_000L;
    }

    @SubscribeEvent
    public static void frame(RenderFrameEvent.Post event) {
        if (!enabled() || done || screenshot == null || System.nanoTime() < screenshotAfter) return;
        var mc = Minecraft.getInstance();
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            image.writeToFile(output().resolve(screenshot));
            screenshot = null;
        } catch (Exception failure) {
            fail(mc, failure);
        }
    }

    private static void finish(Minecraft mc) throws Exception {
        write("acceptance.json", Map.of("schema", 1, "profile", PROFILE, "completed", true, "checks", checks));
        done = true;
        AskAiClient.setKey("");
        mc.stop();
    }

    private static void fail(Minecraft mc, Exception failure) {
        try {
            write("driver-failure.json", Map.of("type", failure.getClass().getSimpleName(),
                    "stage", trialIndex, "message", AskAiClient.redact(String.valueOf(failure.getMessage()))));
        } catch (Exception ignored) {
            // Host will mark the absent acceptance receipt as failed.
        }
        done = true;
        AskAiClient.setKey("");
        mc.stop();
    }

    private static Path output() {
        return Path.of(System.getProperty("huhutalk.acceptanceOutput"));
    }

    private static void write(String name, Object data) throws Exception {
        Files.writeString(output().resolve(name), new GsonBuilder().setPrettyPrinting().create().toJson(data));
    }

    private static Field field(String name) throws ReflectiveOperationException {
        Field field = AskAiPage.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
