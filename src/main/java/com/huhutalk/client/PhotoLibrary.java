package com.huhutalk.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * 狐狐手机的照片图库 + 临时截图（客户端）。
 * <p>
 * - 图库照片持久化到 {@code gameDir/huhutalk/photos/*.png}。
 * - 相机「确认但不保存」的临时照片以 PNG 字节暂存内存（键 = captured id），不落盘。
 * - 为照片/临时图注册 {@link DynamicTexture} 用于 GUI 渲染（缩略图、气泡）。
 * - 发送时把选中的 PNG 写入共享 {@code gameDir/huhutalk/vision_tmp/<token>.png}，
 *   包内只传 token 给服务端读图识图（单机下客户端写、集成服务端读共享）。
 */
public final class PhotoLibrary {
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("huhutalk.photo_library");
    private static final Map<String, ResourceLocation> TEXTURES = new HashMap<>();
    private static final Map<String, int[]> DIMS = new HashMap<>();
    /** 临时（未保存）照片：captured id -> PNG 字节 */
    private static final Map<String, byte[]> CAPTURED = new HashMap<>();

    private PhotoLibrary() {
    }

    // ==================== 目录 ====================

    public static Path photoDir() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("huhutalk").resolve("photos");
    }

    /** 已发送图片的持久化目录（用于聊天历史重进后仍能渲染图片气泡） */
    public static Path chatImageDir() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("huhutalk").resolve("chat_images");
    }

    /** 把一张要发送的图片持久化到 chat_images，返回其文件名；失败返回 null */
    public static String persistChatImage(byte[] pngBytes) {
        if (pngBytes == null || pngBytes.length == 0) {
            return null;
        }
        try {
            Files.createDirectories(chatImageDir());
            String name = "img_" + System.currentTimeMillis() + "_" + uniqueSuffix() + ".png";
            Files.write(chatImageDir().resolve(name), pngBytes);
            return name;
        } catch (IOException e) {
            LOGGER.error("[HuhuTalk] 持久化聊天图片失败 dir={}", chatImageDir(), e);
            return null;
        }
    }

    public static String persistPlayerChatImage(UUID messageId, String hash, byte[] bytes) {
        if (messageId == null || hash == null || !hash.matches("[0-9a-f]{64}") || bytes == null) return null;
        String name = "player_" + messageId + "_" + hash + ".png";
        try { Files.createDirectories(chatImageDir()); Files.write(chatImageDir().resolve(name), bytes); return name; }
        catch (IOException e) { LOGGER.error("Failed to save player chat image {}", name, e); return null; }
    }

    /** 手机内置手册（设置 APP）的图片目录：放入 PNG，条目按文件名引用 */
    public static Path manualDir() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("huhutalk").resolve("manual");
    }

    /**
     * 截取主渲染目标并转为 PNG 字节（相机"拍照"用）。必须在渲染线程调用。
     * <p>
     * 抓到的内容取决于<b>调用时机</b>：相机走的是 {@code RenderLevelStageEvent.Stage.AFTER_LEVEL}
     * （见 {@code PhoneOverlay.requestWorldCapture}）—— 那一刻世界已画完，而手 / 手机 / HUD 都还没画，
     * 所以拿到的是一张"干净的世界"，不是整屏原版截图。
     */
    public static byte[] captureMainTargetPng() {
        NativeImage img = Screenshot.takeScreenshot(Minecraft.getInstance().getMainRenderTarget());
        Path tmp = null;
        try {
            tmp = Files.createTempFile("huhutalk_cam", ".png");
            img.writeToFile(tmp);
            return Files.readAllBytes(tmp);
        } catch (IOException e) {
            return null;
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                }
            }
            img.close();
        }
    }

    // ==================== 图库持久化 ====================

    /**
     * 保存一张图到图库，返回文件名；失败返回 null。
     * <p>
     * <b>这里刻意不弹提示</b>：保存成功的反馈由调用方在<b>手机屏内</b>弹气泡
     * （{@code PhoneOverlay.showBubble("保存成功")}）—— 气泡随手机 UI 一起进模型屏的离屏纹理，
     * 玩家在自己手里那台手机上看到反馈；原版 {@code SystemToast} 挂在屏幕角落，和手机没有视觉联系。
     */
    public static String saveToGallery(byte[] pngBytes) {
        if (pngBytes == null || pngBytes.length == 0) return null;
        try {
            Files.createDirectories(photoDir());
            String name = "photo_" + System.currentTimeMillis() + "_" + uniqueSuffix() + ".png";
            Files.write(photoDir().resolve(name), pngBytes);
            return name;
        } catch (IOException e) {
            LOGGER.error("[HuhuTalk] 保存照片到相册失败 dir={}", photoDir(), e);
            return null;
        }
    }

    /**
     * 列出图库中所有 png 文件名，<b>最新的排在最前</b>。
     * <p>
     * 文件名是 {@code photo_<毫秒时间戳>_<随机后缀>.png}，与时间同序，所以按名字<b>倒序</b>排就是
     * "新 → 旧"。聊天页底部扩展栏的画廊是横向的，从左往右读，第一张必须是刚拍的这张
     * （早先按名字正序 = 最早的在最左，方向正好反了）。
     */
    public static List<String> listGallery() {
        List<String> out = new ArrayList<>();
        try {
            if (Files.isDirectory(photoDir())) {
                try (Stream<Path> s = Files.list(photoDir())) {
                    s.filter(p -> p.getFileName().toString().endsWith(".png"))
                            .forEach(p -> out.add(p.getFileName().toString()));
                }
            }
        } catch (IOException ignored) {
        }
        out.sort(Comparator.reverseOrder());
        return out;
    }

    /** 删除图库某张照片（含缓存纹理） */
    public static void deleteGallery(String fileName) {
        release(fileName);
        try {
            Files.deleteIfExists(photoDir().resolve(sanitize(fileName)));
        } catch (IOException ignored) {
        }
    }

    // ==================== 临时截图 ====================

    /** 注册一张临时（未保存）照片：存字节 + 注册纹理，返回其 id */
    public static String registerCaptured(byte[] pngBytes) {
        if (pngBytes == null || pngBytes.length == 0) return null;
        String id = UUID.randomUUID().toString();
        CAPTURED.put(id, pngBytes);
        registerTexture(id, pngBytes);
        return id;
    }

    /** 用固定 key 注册一张临时照片（如相机取景框 __camshot__），并返回该 key */
    public static String registerCapturedBytes(String key, byte[] pngBytes) {
        if (key == null || pngBytes == null) return null;
        CAPTURED.put(key, pngBytes);
        registerTexture(key, pngBytes);
        return key;
    }

    /** Release a page-owned transient image and its texture. */
    public static void releaseCaptured(String key) {
        if (CAPTURED.remove(key) != null) release(key);
    }

    // ==================== 读取 / 纹理 ====================

    /** 读某张图的 PNG 字节（key 可为图库文件名 / 聊天图片文件名 / captured id）；失败返回 null */
    public static byte[] readBytes(String key) {
        if (key == null) return null;
        byte[] cap = CAPTURED.get(key);
        if (cap != null) return cap;
        // 依次查：图库 / 聊天图片 / 手册图片（兜底四处目录下的文件）
        for (Path dir : new Path[]{photoDir(), chatImageDir(), manualDir()}) {
            Path p = dir.resolve(sanitize(key));
            try {
                if (Files.exists(p)) {
                    return Files.readAllBytes(p);
                }
            } catch (IOException e) {
                LOGGER.error("[HuhuTalk] 读图失败 key={}, path={}", key, p, e);
            }
        }
        // 兜底：模组自带的图（assets/huhutalk/manual/<key>.png）。
        // 手机手册的配图就放这里 —— 它们随 jar 分发，玩家不需要往 .minecraft 里拷文件。
        // 放在最后是有意的：磁盘上的同名文件优先，玩家仍然可以用自己的图覆盖自带图。
        byte[] builtin = readBuiltin(key);
        if (builtin != null) {
            return builtin;
        }
        LOGGER.error("[HuhuTalk] 读图失败：文件不存在 key={}", key);
        return null;
    }

    /**
     * 从模组资源里读一张内置图：{@code assets/huhutalk/manual/<key>.png}。
     *
     * @return 字节；资源里没有这张图返回 null
     */
    private static byte[] readBuiltin(String key) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.getResourceManager() == null) {
            return null;
        }
        ResourceLocation rl = ResourceLocation.fromNamespaceAndPath(
                "huhutalk", "manual/" + sanitize(key) + ".png");
        var found = mc.getResourceManager().getResource(rl);
        if (found.isEmpty()) {
            return null;
        }
        try (var in = found.get().open()) {
            return in.readAllBytes();
        } catch (IOException e) {
            LOGGER.error("[HuhuTalk] 读内置手册图失败 key={}, rl={}", key, rl, e);
            return null;
        }
    }

    /** 获取某张图的纹理（自动从文件/缓存加载并注册） */
    public static ResourceLocation getOrLoadTexture(String key) {
        ResourceLocation cached = TEXTURES.get(key);
        if (cached != null) return cached;
        byte[] bytes = readBytes(key);
        if (bytes == null) return null;
        return registerTexture(key, bytes);
    }

    public static int[] getTextureSize(String key) {
        int[] d = DIMS.get(key);
        return d != null ? d : new int[]{24, 24};
    }

    /** 纹理名去重序号：保证每次注册都拿到一个全新的 ResourceLocation（见 registerTexture 的说明） */
    private static int textureSeq = 0;

    private static ResourceLocation registerTexture(String key, byte[] pngBytes) {
        try {
            NativeImage img = NativeImage.read(new ByteArrayInputStream(pngBytes));
            DynamicTexture tex = new DynamicTexture(img);
            // 旧纹理先摘掉记录（下面用新 location 注册，不会和它撞名）
            ResourceLocation old = TEXTURES.remove(key);
            // ⚠ 关键：**每次注册都用全新的 ResourceLocation**，绝不复用旧名字。
            //
            // 为什么不能"复用名字 + 先释放旧纹理"：{@link #release} 内部走的是
            // RenderSystem.recordRenderCall，**真正执行是在渲染线程、稍后**。
            // 如果新纹理已经用同一个 ResourceLocation 注册进去，那次延后执行的释放
            // 删掉的就是**刚注册的新纹理** —— 表现为"拍第二张变成黑紫相间的缺失纹理方块"
            // （实机踩到）。用唯一名字，注册与释放就永远不会指向同一个对象。
            //
            // 撞名时的兜底：TextureManager.register 会先释放同 id 上的旧对象，
            // 所以这里的 old 与 rl 不同名，互不影响。
            ResourceLocation rl = ResourceLocation.fromNamespaceAndPath(
                    "huhutalk", "photo/" + sanitize(key) + "_" + (++textureSeq));
            Minecraft.getInstance().getTextureManager().register(rl, tex);
            // 线性过滤（blur）：这些图几乎都是"缩小显示"的 ——
            // 手册配图 800px 画在 ~100 GUI 单位里、聊天气泡里的图片 800px 画 48px。
            // Minecraft 的 DynamicTexture 默认是最近邻（GL_NEAREST）：缩小时只挑一个像素、
            // 不做平均，细文字会碎、缩略图会闪。开线性过滤看起来干净得多。
            // 延迟到渲染线程执行（GL 调用不能在这里做，与 scheduleRelease 同一套理由）。
            RenderSystem.recordRenderCall(() -> tex.setFilter(true, false));
            TEXTURES.put(key, rl);
            DIMS.put(key, new int[]{img.getWidth(), img.getHeight()});
            if (old != null) {
                scheduleRelease(old);
            }
            return rl;
        } catch (IOException e) {
            return null;
        }
    }

    private static void release(String key) {
        ResourceLocation old = TEXTURES.remove(key);
        if (old != null) {
            scheduleRelease(old);
        }
        DIMS.remove(key);
    }

    /** 纹理释放必须延后到渲染线程执行（GL 操作不能在任意线程做） */
    private static void scheduleRelease(ResourceLocation location) {
        RenderSystem.recordRenderCall(() -> Minecraft.getInstance().getTextureManager().release(location));
    }

    // ==================== 发送临时图 ====================

    /**
     * 把 PNG 压缩降采样到长边不超过 {@code maxDim} 像素（用于提速识图；若已小于则原样返回）。
     * 图库里的原图不经过这里，只有发送前压缩。
     */
    public static byte[] downscalePng(byte[] png, int maxDim) {
        if (png == null || png.length == 0) {
            return png;
        }
        try {
            NativeImage img = NativeImage.read(new ByteArrayInputStream(png));
            int w = img.getWidth(), h = img.getHeight();
            int max = Math.max(w, h);
            if (max <= maxDim) {
                img.close();
                return png;
            }
            float scale = (float) maxDim / max;
            int nw = Math.max(1, Math.round(w * scale));
            int nh = Math.max(1, Math.round(h * scale));
            NativeImage out = new NativeImage(nw, nh, true);
            // resizeSubRectTo(x, y, w, h, dest) 是「从 this(源) 读子矩形缩放进 dest(目标)」，
            // 必须以原图为源、新图为目标（读整张原图），否则会把空白新图写进原图 → 输出全白/透明
            img.resizeSubRectTo(0, 0, img.getWidth(), img.getHeight(), out);
            img.close();
            Path tmp = Files.createTempFile("huhutalk_scale", ".png");
            try {
                out.writeToFile(tmp);
                return Files.readAllBytes(tmp);
            } finally {
                out.close();
                Files.deleteIfExists(tmp);
            }
        } catch (IOException e) {
            LOGGER.warn("[HuhuTalk] 图片压缩失败，使用原图", e);
            return png;
        }
    }

    private static String sanitize(String s) {
        return s == null ? "" : s.replaceAll("[^a-zA-Z0-9_.\\-]", "_");
    }

    /** 生成短随机后缀，避免同毫秒写多个文件时互相覆盖 */
    private static String uniqueSuffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
