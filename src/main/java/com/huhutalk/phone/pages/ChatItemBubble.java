package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.item.ItemStack;

import java.util.function.IntFunction;

final class ChatItemBubble {
    private ChatItemBubble() {}

    record Metrics(int left, int width, int shown, String summary, String status) {}

    private static int itemBox() { return Math.max(8, 2 * ChatPage.lh()); }

    static int height() { return 6 + itemBox() + 5 + (ChatPage.lh() + 1) * 2 + 6; }

    static Metrics measure(Font font, int x, int width, boolean own, int count, int total,
                           String status, int captionWidth) {
        int maxWidth = width - ChatPage.AVATAR * 2 - ChatPage.MARGIN * 2;
        int box = itemBox();
        int step = box + 6;
        int shown = Math.min(count, Math.clamp((maxWidth - 12 + step) / step, 1, 3));
        int hidden = total - shown;
        String summary = hidden > 0 ? PhoneText.tr("gui.huhutalk.chat.and_more_files", hidden) : "";
        int icons = 12 + shown * box + Math.max(0, shown - 1) * 6;
        int labels = (int) (Math.max(font.width(summary), font.width(status)) * 0.7f) + 12;
        int body = Math.max(Math.max(icons, labels), Math.max(box + 12, captionWidth));
        int bubbleWidth = Math.max(1, Math.min(maxWidth, body));
        return new Metrics(ChatPage.textBubbleLeft(x, width, bubbleWidth, own),
                bubbleWidth, shown, summary, status);
    }

    static void draw(GuiGraphics g, Font font, Metrics metrics, int yTop, boolean isPlayer,
                     int bubbleColor, int stateColor, IntFunction<ItemStack> preview) {
        int bubbleH = height(), radius = Math.max(2, bubbleH / 5);
        int bubbleLeft = metrics.left(), bubbleW = metrics.width();
        int ib = itemBox(), step = ib + 6, padX = 6, textH = ChatPage.lh() + 1;
        int shown = metrics.shown();
        String lineA = metrics.summary(), lineB = metrics.status();
        float capTs = 0.7f;
        PhoneShapes.fillRoundedRect(g, bubbleLeft, yTop, bubbleW, bubbleH, radius, bubbleColor);

        // 第一行：预览图标（最多 shown 个）
        int iconCenterY = yTop + 6 + ib / 2;
        int cx = bubbleLeft + padX + ib / 2;
        for (int i = 0; i < shown; i++) {
            ItemStack st = preview.apply(i);
            // 图标底色框
            PhoneShapes.fillRoundedRect(g, cx - ib / 2 - 1, iconCenterY - ib / 2 - 1,
                    ib + 2, ib + 2, 4, 0x33000000);
            drawItemIcon(g, st, cx, iconCenterY);
            // 每个物品的数量小字（右上角）
            if (!st.isEmpty() && st.getCount() > 1) {
                String cnt = String.valueOf(st.getCount());
                PhoneText.draw(g, font, cnt,
                        cx + ib / 2f - font.width(cnt) * 0.6f, iconCenterY - ib / 2f - 2,
                        0xFFFFFFFF, 0.6f);
            }
            cx += step;
        }

        // 第二行：超出图标数量的说明（仅当有多出的文件）
        int textX = bubbleLeft + padX;
        int textY = yTop + 6 + ib + 4;
        if (!lineA.isEmpty()) {
            PhoneText.draw(g, font, lineA, textX, textY, isPlayer ? 0xFFE4EEF8 : 0xFFD8DCE6, capTs);
        }
        // 第三行：领取/发送状态
        int stateY = textY + textH;
        PhoneText.draw(g, font, lineB, textX, stateY, stateColor, capTs);

    }

    /** 画一个放大的物品图标（原生16px缩放后放进 box 大小的方框）。 */
    private static void drawItemIcon(GuiGraphics g, ItemStack stack, int centerX, int centerY) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        PoseStack pose = g.pose();
        pose.pushPose();
        int ib = itemBox();
        pose.translate(centerX - ib / 2f, centerY - ib / 2f, 0);
        float s = ib / 16f;
        pose.scale(s, s, 1f);
        g.renderItem(stack, 0, 0);
        pose.popPose();
    }

}
