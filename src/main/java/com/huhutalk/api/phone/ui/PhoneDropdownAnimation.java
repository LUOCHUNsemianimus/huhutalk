package com.huhutalk.api.phone.ui;

import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.phone.anim.AnimEasing;
import com.huhutalk.phone.anim.AnimTween;

import java.util.ArrayList;
import java.util.List;

/**
 * 下拉 / 折叠面板的公共开合动画状态。
 *
 * <h2>它解决什么</h2>
 * 设置页的视频帧率下拉、联系人信息页的 SOS 工作模式菜单与分组菜单，
 * 以前各自维护一个 {@code boolean open}：展开是瞬时的，页面高度也跟着跳变。
 * 本类把「目标开合状态 + 当前进度 + 可见高度」收成一份状态，三处页面共用，
 * 不再各写一套计时或 easing。
 *
 * <h2>状态语义</h2>
 * <ul>
 *   <li>{@link #isOpen()}：<b>目标</b>状态（用户点完之后应该是开还是关）；</li>
 *   <li>{@link #progress()}：当前显示进度，0 = 完全收起，1 = 完全展开；</li>
 *   <li>{@link #visibleHeight(int)}：按当前进度换算出的内容可见高度；</li>
 *   <li>{@link #isAnimating()}：是否仍在补间中。</li>
 * </ul>
 *
 * <h2>反向续播与零高度</h2>
 * 开合中途再次切换时，以<b>当前</b> {@link #progress()} 作为新补间的起点，
 * 因此视觉上从当前位置连续反向，不会先跳回 0 或 1。
 * 收起补间固定落到 {@code progress == 0}，{@link #visibleHeight(int)} 也就是 0；
 * 页面必须只绘制到该高度，并在高度为 0 时跳过整个列表。
 *
 * <h2>绘制裁剪用法</h2>
 * 自绘列表（联系人页）用可见高度做裁剪，而不是继续画完整列表：
 * <pre>{@code
 * int visible = anim.visibleHeight(fullListHeight);
 * if (visible <= 0) return;
 * int bottom = listTop + visible;
 * g.enableScissor(x, listTop, x + w, bottom);
 * try {
 *     // 只绘制 top < bottom 的行
 * } finally {
 *     // GuiGraphics 的 scissor 是栈：disableScissor() 弹出的同时恢复父裁剪，
 *     // 即 PhonePage 包住整个内容区的那层矩形。这里不要再手动 enableScissor 一次，
 *     // 否则会多压入一层，外层 finally 只弹一层，导致裁剪栈不平衡。
 *     g.disableScissor();
 * }
 * }</pre>
 * {@link PhoneDropdown} 内部则用 {@link #visibleRows(int, int)} 只画/只命中完整可见的行，
 * 不需要嵌套裁剪；这样开启与收起时可见项始终与绘制一致。
 *
 * <h2>UI 动画总开关</h2>
 * 受 {@code HuhuTalkClientSettings.isUiAnimationEnabled()} 控制：关闭时
 * {@link #setOpen(boolean)} 直接落到目标值，不启动补间。
 */
public final class PhoneDropdownAnimation {

    /** 正在补间中的实例（只用于让手机缓存绘制路径持续申请帧，画完自动移除） */
    private static final List<PhoneDropdownAnimation> ACTIVE = new ArrayList<>();

    /** 目标状态 */
    private boolean open;
    /** 当前显示进度 0..1 */
    private float progress;
    /** 当前补间的起点 / 终点（反向续播时起点就是当前进度） */
    private float from;
    private float to;
    /** 非 null = 补间中 */
    private AnimTween tween;

    public boolean isOpen() {
        return open;
    }

    /** 设置目标状态；开合中途切换会从当前进度反向续播。 */
    public void setOpen(boolean open) {
        if (this.open == open) {
            return;
        }
        float current = progress();
        this.open = open;
        if (!animationsEnabled()) {
            this.progress = open ? 1f : 0f;
            this.tween = null;
            ACTIVE.remove(this);
            return;
        }
        this.from = current;
        this.to = open ? 1f : 0f;
        this.progress = current;
        this.tween = new AnimTween();
        if (!ACTIVE.contains(this)) {
            ACTIVE.add(this);
        }
    }

    public void toggle() {
        setOpen(!open);
    }

    /** 不播放动画，直接落到指定状态（页面对应控件已不可见时用）。 */
    public PhoneDropdownAnimation reset(boolean open) {
        this.open = open;
        this.progress = open ? 1f : 0f;
        this.from = this.progress;
        this.to = this.progress;
        this.tween = null;
        ACTIVE.remove(this);
        return this;
    }

    /** 当前显示进度 0..1。 */
    public float progress() {
        if (tween != null) {
            if (!animationsEnabled()) {
                // 补间途中用户关了总开关：立即结算，不留下半开状态
                this.progress = to;
                this.tween = null;
                ACTIVE.remove(this);
                return progress;
            }
            float raw = tween.raw();
            // 进场 ease-out、退场 ease-in，与整机/页面转场使用同一套 easing
            float eased = open ? AnimEasing.easeOut(raw) : AnimEasing.easeIn(raw);
            this.progress = from + (to - from) * eased;
            if (raw >= 1f) {
                this.progress = to;
                this.tween = null;
                ACTIVE.remove(this);
            }
        }
        return progress;
    }

    /** 是否仍在补间。 */
    public boolean isAnimating() {
        progress();
        return tween != null;
    }

    /** 当前是否有任何实例仍在补间（供 {@code PhoneOverlay.hasActiveAnimation()} 持续申请帧）。 */
    public static boolean hasActiveAnimation() {
        boolean active = false;
        for (int i = ACTIVE.size() - 1; i >= 0; i--) {
            PhoneDropdownAnimation a = ACTIVE.get(i);
            if (a.isAnimating()) {
                active = true;
            } else if (i < ACTIVE.size() && ACTIVE.get(i) == a) {
                // progress() 可能已经自行移除；只有仍在原位时才补删
                ACTIVE.remove(i);
            }
        }
        return active;
    }

    /** 进度 > 0 即还有可见内容（包括收起动画中的残余高度）。 */
    public boolean isVisible() {
        return progress() > 0f;
    }

    /**
     * 按当前进度换算的可见高度。
     *
     * @param fullHeight 完全展开时的高度（像素）
     * @return 0..fullHeight；收起结束一定是 0
     */
    public int visibleHeight(int fullHeight) {
        if (fullHeight <= 0) {
            return 0;
        }
        float p = progress();
        if (p <= 0f) {
            return 0;
        }
        if (p >= 1f) {
            return fullHeight;
        }
        return Math.max(0, Math.min(fullHeight, Math.round(fullHeight * p)));
    }

    /**
     * 当前能完整显示的行数。绘制与命中都用它：
     * 部分露出的行既不该画半截，也不该接受点击。
     *
     * @param rowHeight 单行高度（像素，&gt; 0）
     * @param totalRows 完全展开时的总行数
     */
    public int visibleRows(int rowHeight, int totalRows) {
        if (rowHeight <= 0 || totalRows <= 0) {
            return 0;
        }
        int visible = visibleHeight(rowHeight * totalRows);
        return Math.min(totalRows, visible / rowHeight);
    }

    private static boolean animationsEnabled() {
        return HuhuTalkClientSettings.isUiAnimationEnabled();
    }
}
