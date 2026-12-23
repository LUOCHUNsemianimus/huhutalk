package com.huhutalk.api.phone.camera;

import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.PhotoLibrary;
import com.huhutalk.client.render.LandscapePhoneViewfinder;
import com.huhutalk.client.render.SelfieCameraTarget;
import com.huhutalk.event.ClientModEvents;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ModernCameraControls;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;

/**
 * <b>桌面「相机」App 的页面</b>——一个独立于聊天页的、整屏取景的相机。
 *
 * <h2>与聊天内相机的区别（就这两条）</h2>
 * <ol>
 *   <li><b>没有「已拍成页」</b>：无论前后摄，按下就是拍照 + 存入相册，然后<b>留在取景界面继续拍</b>——
 *       和真机相机的"按几下拍几下"一致。因为没有"确认/重拍"这个反悔设计，
 *       拍照成功后<b>刻意不弹提示气泡</b>（只有存盘失败才说话）。聊天内相机则有"确认/重拍"两态。</li>
 *   <li><b>左下角缩略图是纯装饰</b>：不参与命中（相机界面全程没有光标，鼠标要留给转视角取景），
 *       玩家想看照片请去聊天页的相册。</li>
 * </ol>
 * 其它版面（顶栏两段文字、四角取景标记、准星、圆形快门、底部黑边）与聊天内相机<b>逐项一致</b> ——
 * 两套相机是同一台手机上的两个入口，不该让玩家以为是两个不同的东西。
 *
 * <h2>前摄（自拍）</h2>
 * 两个入口都支持前摄。本页按 V 键（或页内右侧胶囊提示的键）切换：后摄与前摄都是"按下即存"，
 * 照片直接进相册并留在取景继续拍，本页<b>没有确认页</b>。
 * 前摄抓图走核心 {@link SelfieCameraTarget}，显示的是"玩家本人 + 其身后场景"的镜像预览。
 * 详见 {@code docs/selfie-camera-handoff.md}。
 *
 * <h2>它怎么拿到"透明取景框 + 侧键操作"</h2>
 * 全部来自 {@link PhoneCameraHost}：只要 {@link #isCameraMode()} 返回 true，
 * {@code PhoneOverlay} 就会把手机体变透明、3D 机壳换成擦除版纹理、不画光标、不吃鼠标点击，
 * 并把玩家绑定的手机侧键路由到 {@link #cameraPrimaryAction()} / {@link #cameraBackAction()}。
 * <b>本类一行都没有碰 PhoneOverlay 的渲染逻辑</b>。
 *
 * <h2>键位</h2>
 * <table border="1">
 *   <tr><th>操作</th><th>行为</th></tr>
 *   <tr><td>侧键 4（手机左键，默认鼠标侧键 4）</td><td>拍照并存相册，留在取景（前后摄一致）</td></tr>
 *   <tr><td>侧键 5（手机右键，默认鼠标侧键 5）</td><td>退出相机回桌面</td></tr>
 *   <tr><td>前/后摄切换键（默认 V，可重绑定）</td><td>取景中切换前摄/后摄</td></tr>
 *   <tr><td>普通鼠标右键（仅自摄取景）</td><td>快门（相机没有光标，这是补充通路；与侧键 5 不是同一个按钮）</td></tr>
 *   <tr><td>长按侧键 4</td><td>无第二级语义，松开照样走侧键 4 —— 见 {@link #handlesLongPress()}</td></tr>
 * </table>
 *
 * <h2>⚠ 不要继承 {@code PhonePage}</h2>
 * 它的 {@code render} 是 {@code final} 且必定用 {@code pageBackground()} 铺满整个内容区，
 * 会把取景框整个盖死。相机页只能像本类这样直接 {@code implements PhoneCameraHost} 自绘。
 */
public class PhoneCameraPage implements PhoneCameraHost {

    /**
     * 装饰缩略图用的临时照片 key。
     * <p>
     * <b>刻意不复用聊天相机的 {@code __camshot__}</b>：那个 key 是聊天页"这一张还没确认的照片"，
     * 两个相机共用会让"独立相机拍一张"把聊天页正在等确认的那张覆盖掉。
     */
    public static final String THUMB_KEY = "__appcamshot__";

    /** 快门直径 = 手机宽度 × 此比例（与聊天内相机取同一个值，保持同款控件尺寸） */
    private static final float SHUTTER_W_RATIO = 0.15f;
    /** 快门直径下限（随全局字体倍率缩放） */
    private static final int SHUTTER_MIN = 9;
    /** 控件区高度（逻辑像素） */
    private static final int BAR_H = 44;
    /** 顶栏底色：与聊天内相机同一个粉，保持"同一台手机上的相机"的观感 */
    private static final int TOPBAR_BG = 0xFFDE7E7E;

    /**
     * 左下角装饰缩略图当前引用的照片 key（null=还没拍过）。
     * <p>
     * 没拍过时左下角<b>不画</b>缩略图——真机相机也是这样（相册空的时候那儿是空的）。
     * 一进页面就画个白框反而像坏了。前后摄都存 {@link #THUMB_KEY}。
     */
    private String lastShotKey = null;

    /** 当前是否使用前摄（自拍）。默认 false = 后摄。 */
    private boolean frontCamera = false;
    private long shutterFeedbackUntil;
    private float gripStart;
    private long gripTransitionAt;
    private long gripShutterAt;

    public float gripProgress() {
        float target = orientation == PhotoOrientation.LANDSCAPE ? 1.0F : 0.0F;
        if (!HuhuTalkClientSettings.isUiAnimationEnabled() || gripTransitionAt == 0L) return target;
        float t = Math.min(1.0F, (System.nanoTime() - gripTransitionAt) / 280_000_000.0F);
        t = t * t * (3.0F - 2.0F * t);
        return gripStart + (target - gripStart) * t;
    }

    public float gripShutterPress() {
        if (!HuhuTalkClientSettings.isUiAnimationEnabled() || gripShutterAt == 0L) return 0.0F;
        float t = (System.nanoTime() - gripShutterAt) / 180_000_000.0F;
        return t >= 1.0F ? 0.0F : (float) Math.sin(Math.PI * Math.max(0.0F, t));
    }
    private com.huhutalk.api.phone.camera.PhotoOrientation orientation = com.huhutalk.api.phone.camera.PhotoOrientation.PORTRAIT;
    /** 前摄抓图请求是否在途（防重复按快门）。 */
    private boolean selfieShotPending = false;
    /** 前摄抓图请求序号：切后摄 / 离开页面 / 重新按下都会自增，旧回调据此作废。 */
    private long selfieRequestSeq = 0L;

    // ==================== PhoneCameraHost ====================

    /**
     * 整页都是取景界面，所以恒为 true。
     * <p>
     * 副作用（全部是想要的）：后摄手机体透明 + 擦除机壳、前摄实心 + 正常机壳、不画光标、
     * 吞鼠标点击、侧键路由到本类。
     * 玩家退出相机靠侧键 5，不能靠点屏幕——因为此时鼠标要用来转视角取景。
     */
    @Override
    public boolean isCameraMode() {
        return true;
    }

    /** 前摄取景即自拍模式。 */
    @Override
    public boolean isRearLandscapeMode() { return !frontCamera && orientation == com.huhutalk.api.phone.camera.PhotoOrientation.LANDSCAPE; }

    @Override
    public boolean isSelfieMode() {
        return frontCamera;
    }

    /**
     * 只有<b>后摄取景中</b>才透明（游戏画面透出）。前摄取景由核心镜像画面覆盖，机身要实心、
     * 机壳用正常纹理。
     */
    @Override
    public boolean cameraScreenTransparent() {
        return !frontCamera && orientation == com.huhutalk.api.phone.camera.PhotoOrientation.PORTRAIT;
    }

    /** 本相机支持前/后摄切换（V 键与页内按钮据此生效）。 */
    @Override
    public boolean supportsCameraFacingSwitch() {
        return true;
    }

    /** 切换前摄/后摄；切换作废任何在途的前摄抓图。 */
    @Override
    public boolean supportsCameraOrientation() { return true; }

    @Override
    public com.huhutalk.api.phone.camera.PhotoOrientation cameraOrientation() { return orientation; }

    @Override
    public void cameraToggleOrientation() {
        gripStart = gripProgress();
        gripTransitionAt = System.nanoTime();
        orientation = orientation.toggle();
        selfieRequestSeq++;
        selfieShotPending = false;
        SelfieCameraTarget.setOrientation(orientation);
        PhoneOverlay.requestRedraw();
    }

    @Override
    public void cameraToggleFacing() {
        frontCamera = !frontCamera;
        selfieRequestSeq++;
        selfieShotPending = false;
        PhoneOverlay.requestRedraw();
    }

    /** 前后摄都保持相机取景的持机姿态。 */
    @Override
    public boolean cameraUseDefaultHoldPose() {
        return false;
    }

    /**
     * 侧键 4 轻点：后摄走 {@link #takePhoto()}，前摄走 {@link #takeSelfiePhoto()}；
     * 两者都是拍照并<b>直接存相册</b>，留在取景（无确认页）。
     */
    @Override
    public void cameraPrimaryAction() {
        gripShutterAt = System.nanoTime();
        if (HuhuTalkClientSettings.isModernChat()) {
            shutterFeedbackUntil = System.currentTimeMillis() + 140;
            PhoneOverlay.requestRedraw();
        }
        if (frontCamera || isRearLandscapeMode()) {
            takeSelfiePhoto();
        } else {
            takePhoto();
        }
    }

    /** 侧键 5：退出相机，回桌面。 */
    @Override
    public void cameraBackAction() {
        PhoneOverlay.popPage();
    }

    /**
     * {@code false}：不启用「长按 = 保存」那套手势。
     * <p>
     * 后摄/前摄按下即存，长按没有第二级语义。如果这里返回 true，玩家按住超过 350ms 再松开就会
     * 落到 {@code cameraSaveAction()}（空实现）上、并且<b>不再补一次轻点</b>——
     * 表现为"按了没反应"。返回 false 后松开总是拍一张。
     */
    @Override
    public boolean handlesLongPress() {
        return false;
    }

    /**
     * 离开页面（被出栈 / 换世界）：作废在途的前摄抓图请求（回调序号失配，旧照片绝不复活），
     * 并标脏让下层页面立刻重绘。只清自己的临时状态，<b>不碰任何其它页面的照片</b>。
     */
    @Override
    public void onClose() {
        gripTransitionAt = 0L;
        gripShutterAt = 0L;
        selfieRequestSeq++;
        selfieShotPending = false;
        PhoneOverlay.requestRedraw();
    }

    /**
     * 右键（独立光标那条通路）也当作"退出"。
     * <p>
     * 相机模式下独立光标本来就被关掉了，这条基本走不到；留着是为了万一从别的通路
     * （例如某个界面把右键转发进来）收到右键时行为仍然一致，而不是穿透到上层把手机收起来。
     */
    @Override
    public boolean onBackPressed() {
        cameraBackAction();
        return true;
    }

    // ==================== 拍照 ====================

    /**
     * 拍照：请求在「本帧世界画完、手与 HUD 都还没画」的时机抓一张主渲染目标
     * （见 {@code PhoneOverlay.requestWorldCapture}），然后<b>直接存入相册</b>。
     * <p>
     * 抓到的就是玩家眼里那片干净的世界——没有 HUD / 物品栏 / 手臂 / 手机本体。
     * <p>
     * ⚠ 存盘是<b>同步</b>的（PNG 编码 + 写文件，都在渲染线程）。按一下拍一张没问题；
     * 若实机上连按会掉帧，再考虑加节流或异步化。
     */
    private void takePhoto() {
        long request = ++selfieRequestSeq;
        PhoneOverlay.requestWorldCapture(png -> {
            if (request != selfieRequestSeq) return;
            if (png == null) {
                PhoneOverlay.showBubble(PhoneText.tr("gui.huhutalk.camera.fail_photo"));
                return;
            }
            // 装饰缩略图：用固定 key 覆盖注册，这样左下角永远显示"刚拍的这张"
            PhotoLibrary.registerCapturedBytes(THUMB_KEY, png);
            lastShotKey = THUMB_KEY;
            // 立即标脏：缩略图要马上更新，不能被模型屏的 100ms 空闲缓存拖一拍
            PhoneOverlay.requestRedraw();
            String saved = PhotoLibrary.saveToGallery(png);
            // 成功时**不弹气泡**：本相机是"按下即存、没有反悔"的设计，
            // 快门本身就是反馈，再每次弹一条"已保存"只是噪声。
            // 失败则必须说 —— 否则玩家会以为拍下来了，回头找不到照片。
            if (saved == null) {
                PhoneOverlay.showBubble(PhoneText.tr("gui.huhutalk.camera.fail_save"));
            }
        });
    }

    /**
     * 前摄拍照：向核心 {@link SelfieCameraTarget} 登记一次抓图请求，成功后与 {@link #takePhoto()}
     * 一样<b>直接存入相册</b>并留在取景。
     * <p>
     * 抓的是"玩家本人 + 其身后场景"的竖屏离屏画面，而不是主画面。
     * <p>防重复靠 {@link #selfieShotPending}；{@link #selfieRequestSeq} 保证切后摄 / 离开页面后
     * 旧回调不落照片。
     */
    private void takeSelfiePhoto() {
        if (selfieShotPending) {
            return;
        }
        SelfieCameraTarget.setOrientation(orientation);
        SelfieCameraTarget.setRearPhoto(isRearLandscapeMode());
        selfieShotPending = true;
        long request = ++selfieRequestSeq;
        boolean shotFront = frontCamera;
        SelfieCameraTarget.requestCapture(png -> {
            if (request != selfieRequestSeq || frontCamera != shotFront) {
                return;
            }
            selfieShotPending = false;
            if (png == null) {
                PhoneOverlay.showBubble(PhoneText.tr("gui.huhutalk.camera.fail_photo"));
                return;
            }
            // 装饰缩略图：用固定 key 覆盖注册，这样左下角永远显示"刚拍的这张"
            PhotoLibrary.registerCapturedBytes(THUMB_KEY, png);
            lastShotKey = THUMB_KEY;
            // 立即标脏：缩略图要马上更新，不能被模型屏的 100ms 空闲缓存拖一拍
            PhoneOverlay.requestRedraw();
            String saved = PhotoLibrary.saveToGallery(png);
            // 与后摄一致：成功不弹气泡（快门即反馈），失败必须说。
            if (saved == null) {
                PhoneOverlay.showBubble(PhoneText.tr("gui.huhutalk.camera.fail_save"));
            }
        });
    }

    // ==================== 渲染 ====================

    @Override
    public void render(GuiGraphics graphics, int baseX, int baseY, float partialTick) {
        Font font = Minecraft.getInstance().font;
        int w = PhoneOverlay.getPhoneWidth();
        int h = PhoneOverlay.getPhoneHeight();
        if (PhoneOverlay.isModelScreen() && PhoneOverlay.isLandscapeCameraPreview()) {
            if (HuhuTalkClientSettings.isModernChat()) {
                LandscapePhoneViewfinder.renderModern(graphics, font, baseX, baseY, w, h, frontCamera, lastShotKey, System.currentTimeMillis() < shutterFeedbackUntil);
            } else {
                LandscapePhoneViewfinder.render(graphics, font, baseX, baseY, w, h, frontCamera, lastShotKey);
            }
            return;
        }
        int navH = navH();
        if (HuhuTalkClientSettings.isModernChat()) {
            int viewTop = baseY + navH + PhoneText.px(8);
            int bottom = baseY + viewBottom();
            int left = baseX + PhoneText.px(8);
            int right = baseX + w - PhoneText.px(8);
            drawSelfiePreviewIfFront(graphics, font, left, viewTop, right - left, bottom - viewTop);
            ModernCameraControls.portrait(graphics, font, baseX, baseY, w, h, navH, bottom,
                    left, viewTop, right, frontCamera, lastShotKey, System.currentTimeMillis() < shutterFeedbackUntil);
            return;
        }

        // ---- 顶栏：与聊天内相机同款，左「< 返回 <返回键名>」、右「拍照」----
        // 两段共用同一个缩放：键名是玩家绑定的、可能很长，宁可一起缩也不让它们撞在一起。
        graphics.fill(baseX, baseY, baseX + w, baseY + navH, TOPBAR_BG);
        String backHint = PhoneText.tr("gui.huhutalk.camera.back_hint", keyHint(false));
        // 右段：前摄取景「自拍」，后摄取景「拍照」。
        String title = PhoneText.tr(frontCamera
                ? "gui.huhutalk.camera.selfie"
                : "gui.huhutalk.camera.photo");
        float barTs = PhoneText.scale(0.85f);
        int barAvail = w - PhoneText.px(10) - PhoneText.px(6);
        int barRaw = font.width(backHint) + font.width(title);
        if (barRaw > 0) {
            barTs = Math.min(barTs, barAvail / (float) barRaw);
        }
        barTs = Math.max(barTs, 0.40f);
        float barTextY = baseY + navH / 2f - font.lineHeight * barTs / 2f;
        PhoneText.draw(graphics, font, backHint, baseX + PhoneText.px(4), barTextY, 0xFFFFFFFF, barTs);
        PhoneText.draw(graphics, font, title, baseX + w - PhoneText.px(6) - font.width(title) * barTs,
                barTextY, 0xFFFFFFFF, barTs);

        // ---- 取景框：不铺任何底色（游戏画面从这里透出来）+ 四角边框 + 十字准星 ----
        int viewTop = baseY + navH + PhoneText.px(8);
        int viewBottom = baseY + viewBottom();
        int cx = baseX + w / 2;
        int cy = (viewTop + viewBottom) / 2;

        int l = baseX + PhoneText.px(8);
        int r = baseX + w - PhoneText.px(8);

        // 前摄：先用核心镜像画面覆盖取景框（不透明、左右镜像的实时自拍预览），再叠四角框与准星。
        drawSelfiePreviewIfFront(graphics, font, l, viewTop, r - l, viewBottom - viewTop);

        PhoneShapes.drawViewfinderCorners(graphics, l, viewTop, r - l, viewBottom - viewTop);
        graphics.fill(cx - 10, cy - 1, cx + 10, cy + 1, 0xAAFFFFFF);
        graphics.fill(cx - 1, cy - 10, cx + 1, cy + 10, 0xAAFFFFFF);

        // ---- 控件区：半透明黑条，衬托控件可读 ----
        // 这条黑边的**上沿正好是取景区四角标记的下沿**（两者都用 viewBottom()），不是巧合：
        // 手机 3D 模型在屏幕下部预留了一条"本该镂空"的横带，但模型那边并没有真的掏空，
        // 于是那条带子里会露出机壳而不是游戏画面。把它用黑边盖住，既遮掉了那截机壳，
        // 又正好和四角取景标记连成完整的取景框。
        // 注意：**只有这一条**允许铺不透明/半不透明填充，取景框范围内一律不许铺东西。
        graphics.fill(baseX, viewBottom, baseX + w, baseY + h, 0x88000000);

        int[] L = barLayout(w);
        int thumbX = L[2], thumbY = L[3], thumbSize = L[4];
        int shutterX = L[5], shutterY = L[6], shutterD = L[7];

        // 左下：装饰缩略图（刚拍的这张）。拍过才画。
        if (lastShotKey != null) {
            ResourceLocation thumbTex = PhotoLibrary.getOrLoadTexture(lastShotKey);
            // getTextureSize 永不返回 null（取不到时兜底 24×24），所以不判空
            int[] thumbDim = PhotoLibrary.getTextureSize(lastShotKey);
            if (thumbTex != null) {
                int tx = baseX + thumbX;
                int ty = baseY + thumbY;
                PhoneShapes.fillRoundedRect(graphics, tx, ty, thumbSize, thumbSize, PhoneText.px(3), 0xCCFFFFFF);
                // 用 cover 而不是拉伸：任意屏幕比例的截图贴进方形框里都不变形
                PhoneImages.drawCover(graphics, thumbTex, tx, ty, thumbSize, thumbSize, thumbDim[0], thumbDim[1]);
            }
        }

        // 中间：圆形快门（白圈 + 粉芯），圆内写玩家绑定的确认键名。
        // 直径很小，所以键名要自适应字号：以圆的内接矩形为可用区（宽 ≈ 0.86d、高 ≈ 0.52d），
        // 两个方向同时收缩取小；倍率随全局字体倍率走，玩家用 2 倍 GUI 时这些逻辑像素会整体放大。
        int sx = baseX + shutterX;
        int sy = baseY + shutterY;
        int ring = Math.max(2, shutterD / 10);
        PhoneShapes.fillRoundedRect(graphics, sx, sy, shutterD, shutterD, shutterD / 2, 0xFFFFFFFF);
        int inner = shutterD - ring * 2;
        PhoneShapes.fillRoundedRect(graphics, sx + ring, sy + ring, inner, inner, inner / 2, 0xFFDE7E7E);

        String key = keyHint(true);
        int keyW = Math.max(1, font.width(key));
        // 以**粉芯**为可用区而不是整个圆：白圈还要占 ring 像素，键名压到白圈上会糊在一起
        float ts = Math.min(inner * 0.86f / keyW, inner * 0.52f / Math.max(1f, font.lineHeight));
        ts = Math.max(0.20f, Math.min(ts, 0.70f));
        PhoneText.draw(graphics, font, key, sx + (shutterD - keyW * ts) / 2f,
                sy + (shutterD - font.lineHeight * ts) / 2f, 0xFFFFFFFF, ts);

        // 右侧：前/后摄切换按钮（相机无光标，真正触达靠 V 键；按钮只显示状态 + 提示键位）。
        drawCameraToggle(graphics, font, baseX, baseY, w);
    }
    /**
     * 前摄取景预览：把核心的竖屏离屏画面（左右镜像）铺进取景框。
     * <p>{@link SelfieCameraTarget#renderPreviewFit} 内部等比 letterbox，固定 2:3，
     * 绝不把 400×600 拉变形。
     * <p>
     * ⚠ 只有<b>前摄</b>才接管这块矩形，且<b>永远 opaque 填黑</b>：准备中/失败时绝不透出主视角或世界，
     * 而是给一句短状态（{@link SelfieCameraTarget#isReady()} / {@link SelfieCameraTarget#isFailed()} 区分）。
     */
    private void drawSelfiePreviewIfFront(GuiGraphics g, Font font, int x, int y, int w, int h) {
        if ((!frontCamera && !isRearLandscapeMode()) || w <= 0 || h <= 0) {
            return;
        }
        g.fill(x, y, x + w, y + h, 0xFF000000);
        g.flush();
        if (SelfieCameraTarget.isReady()) {
            SelfieCameraTarget.renderPreviewFit(g, x, y, w, h);
            return;
        }
        String hint = PhoneText.tr(SelfieCameraTarget.isFailed()
                ? (frontCamera ? "gui.huhutalk.camera.front_unavailable" : "gui.huhutalk.camera.rear_unavailable")
                : (frontCamera ? "gui.huhutalk.camera.front_preparing" : "gui.huhutalk.camera.rear_preparing"));
        float ts = Math.min(PhoneText.scale(0.8f), (w - PhoneText.px(8)) / Math.max(1f, (float) font.width(hint)));
        ts = Math.max(0.25f, ts);
        PhoneText.draw(g, font, hint, x + (w - font.width(hint) * ts) / 2f,
                y + (h - font.lineHeight * ts) / 2f, 0xFFCCCCCC, ts);
    }

    /** 前/后摄切换胶囊：简短状态（前摄/后摄）+ 切换键名，单行自适应宽度。 */
    private void drawCameraToggle(GuiGraphics g, Font font, int baseX, int baseY, int w) {
        int[] tr = toggleLayout(w);
        int tx = baseX + tr[0];
        int ty = baseY + tr[1];
        int tw = tr[2];
        int th = tr[3];
        if (tw <= 0 || th <= 0) {
            return;
        }
        PhoneShapes.fillRoundedRect(g, tx, ty, tw, th, th / 2, 0xCC000000);
        // 简短状态 + 切换键名，单行自适应：极窄 GUI 下缩小，不换行、不溢出、不撞中央快门
        String label = PhoneText.tr(frontCamera ? "gui.huhutalk.camera.front" : "gui.huhutalk.camera.back",
                facingKeyHint());
        label += "  " + PhoneText.tr(orientation == com.huhutalk.api.phone.camera.PhotoOrientation.PORTRAIT ? "gui.huhutalk.camera.portrait" : "gui.huhutalk.camera.landscape", ClientModEvents.PHONE_CAMERA_ORIENTATION.getTranslatedKeyMessage().getString());
        float ts = Math.min(PhoneText.scale(0.8f),
                (tw - PhoneText.px(6)) / Math.max(1f, (float) font.width(label)));
        ts = Math.max(0.20f, ts);
        PhoneText.draw(g, font, label, tx + (tw - font.width(label) * ts) / 2f,
                ty + (th - font.lineHeight * ts) / 2f, 0xFFFFFFFF, ts);
    }

    /**
     * 相机界面全程由侧键驱动、没有光标，所以这里没有命中区可言。
     * <p>
     * 但仍然<b>必须消费掉</b>而不是返回 false：相机模式下 {@code PhoneOverlay} 已经把这条通路
     * 关掉了（{@code handlePhoneLocalMouse} 直接 return false），万一哪天有别的通路把点击转进来，
     * 返回 false 会让它继续往上走，可能误触到"收起手机"之类的行为。
     */
    @Override
    public boolean mouseClicked(double relX, double relY, int button, int action) {
        return true;
    }

    // ==================== 布局 ====================

    private int navH() {
        return Math.max(1, (int) (Minecraft.getInstance().font.lineHeight * PhoneText.scale(1.0f))) + PhoneText.px(8);
    }

    /** 取景框底 = 内容区相对坐标（下方留给控件区） */
    private int viewBottom() {
        return PhoneOverlay.getPhoneHeight() - PhoneText.px(BAR_H);
    }

    /**
     * 控件区布局（渲染与任何未来的命中判定共用同一份，避免两处各写一套导致脱节）。
     *
     * @return {barTop, barH, thumbX, thumbY, thumbSize, shutterX, shutterY, shutterD}
     */
    private int[] barLayout(int w) {
        int h = PhoneOverlay.getPhoneHeight();
        int barTop = viewBottom();
        int barH = Math.max(PhoneText.px(24), h - barTop);
        int edge = PhoneText.px(5);

        int thumbSize = Math.max(PhoneText.px(14), barH - 8);
        int thumbX = edge;
        int thumbY = barTop + (barH - thumbSize) / 2;

        int shutterD = Math.max(PhoneText.px(SHUTTER_MIN), Math.round(w * SHUTTER_W_RATIO));
        int shutterX = w / 2 - shutterD / 2;
        int shutterY = barTop + (barH - shutterD) / 2;

        return new int[]{barTop, barH, thumbX, thumbY, thumbSize, shutterX, shutterY, shutterD};
    }

    /**
     * 控件条右侧「前/后摄切换」胶囊的布局。与居中快门分开，手机再窄也不会重叠。
     *
     * @return {x, y, w, h}，内容区相对坐标
     */
    private int[] toggleLayout(int w) {
        int barTop = viewBottom();
        int barH = Math.max(PhoneText.px(24), PhoneOverlay.getPhoneHeight() - barTop);
        int edge = PhoneText.px(5);
        int h = Math.max(PhoneText.px(14), barH - 8);
        // 与居中快门留间隙：切换胶囊只能落在快门右缘之后；极窄时缩到取景框右上角，绝不覆盖快门。
        int shutterD = Math.max(PhoneText.px(SHUTTER_MIN), Math.round(w * SHUTTER_W_RATIO));
        int gap = PhoneText.px(3);
        int shutterRight = w / 2 + shutterD / 2;
        int maxBw = w - edge - shutterRight - gap;
        int minBw = PhoneText.px(18);
        if (maxBw >= minBw) {
            int want = Math.max(PhoneText.px(34), PhoneOverlay.getPhoneWidth() / 3);
            int bw = Math.min(want, maxBw);
            return new int[]{w - edge - bw, barTop + (barH - h) / 2, bw, h};
        }
        // 极窄 GUI：控件条右侧放不下 → 简短状态+V 提示缩到取景框右上角
        int bw = Math.min(Math.max(PhoneText.px(18), w / 4), Math.max(1, w - edge * 2));
        return new int[]{w - edge - bw, navH() + PhoneText.px(10), bw, h};
    }

    /**
     * 取当前玩家绑定键位的显示名（例如 {@code 鼠标按键 4} 或 {@code N}）。
     * <p>
     * 必须走 {@code getTranslatedKeyMessage()} 而不是硬编码字符串：玩家改绑之后，
     * 界面上的提示要立刻跟着变，而不是继续写着旧键名。这也正是"界面即文档"的意思。
     */
    private String keyHint(boolean confirmButton) {
        var mapping = confirmButton ? ClientModEvents.PHONE_CLICK : ClientModEvents.PHONE_BACK;
        return mapping.getTranslatedKeyMessage().getString();
    }

    /** 前/后摄切换键的显示名（默认 V，玩家可改绑；动态取而不是硬编码）。 */
    private String facingKeyHint() {
        return ClientModEvents.PHONE_CAMERA_FACING.getTranslatedKeyMessage().getString();
    }
}
