package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class CallControlLayoutTest {
    @Test
    public void classicPickerKeepsWholeCaptionsAtNormalTextSizes() {
        for (float scale : new float[]{1f, 1.25f, 1.5f}) {
            int rowHeight = Math.round(22 * scale);
            var layout = CallControlLayout.forPicker(101, 98, 2, rowHeight, rowHeight, false);
            for (int index = 0; index < 2; index++) {
                int available = layout.button(index).width() - 4;
                for (int textWidth : new int[]{18, 28, 32}) {
                    float fitted = CallControlLayout.fitCaption(scale, textWidth, available);
                    assertTrue(fitted >= 1f && fitted <= scale);
                    assertTrue(fitted * textWidth <= available + 0.001f);
                }
            }
        }
    }

    @Test
    public void pickerMemberReservesNameWidthAtTwoHundredPercent() {
        var row = CallControlLayout.pickerMember(98, 44);
        assertEquals(2, row.pad());
        assertEquals(16, row.iconSize());
        assertEquals(54, row.nameWidth());
        assertEquals(1.08f, CallControlLayout.pickerNameScale(1.8f, 50, row.nameWidth()), 0.001f);
        assertEquals(0.85f, CallControlLayout.pickerNameScale(1.8f, 100, row.nameWidth()), 0.001f);
    }

    @Test
    public void compactPickerKeepsAFullMemberRowAndUsableControls() {
        for (boolean round : new boolean[]{false, true}) {
            for (int preferred : new int[]{22, 44}) {
                for (int count : new int[]{1, 2}) {
                    var layout = CallControlLayout.forPicker(101, 98, count, preferred, preferred, round);
                    int header = CallControlLayout.pickerHeader(98, preferred, preferred);
                    int listHeight = layout.top() - header;
                    assertTrue(listHeight >= preferred);
                    var members = new PhoneList<Integer>() {
                        @Override protected List<Integer> items() { return List.of(0, 1, 2, 3, 4); }
                        @Override protected int itemHeight() { return preferred; }
                        @Override protected void renderItem(GuiGraphics g, int index, Integer item,
                                                            int x, int y, int w, int h, boolean hovered) {}
                    };
                    members.setViewport(0, header, 101, listHeight);
                    assertEquals(0, members.indexAt(50, header + preferred - 1));
                    assertTrue(members.mouseScrolled(-1));
                    assertTrue(members.scrollOffset() > 0);
                    members.setScrollOffset(members.maxScroll());
                    assertEquals(4, members.indexAt(50, layout.top() - preferred));
                    assertEquals(-1, members.indexAt(50, layout.top()));
                    for (int index = 0; index < count; index++) {
                        var button = layout.button(index);
                        assertTrue(button.height() >= 5);
                        assertEquals(index, layout.hit(button.x() + button.width() / 2.0,
                                button.y() + button.height() / 2.0));
                    }
                }
            }
        }
    }

    @Test
    public void narrowPhoneKeepsControlsSeparatedAtDoubleSize() {
        for (boolean round : new boolean[]{false, true}) {
            for (int height : new int[]{92, 132}) {
                checkControls(CallControlLayout.of(101, height, 2, 52, round));
                checkControls(CallControlLayout.of(101, height, 6, 48, round));
                checkControls(CallControlLayout.of(101, height, 9, 32, round));
            }
        }
    }

    @Test
    public void onlyPaintedButtonInteriorsReceiveClicks() {
        var round = CallControlLayout.of(101, 132, 5, 48, true);
        var first = round.button(0);
        assertEquals(-1, round.hit(first.x(), first.y()));
        var last = round.button(4);
        assertEquals((101 - last.width()) / 2, last.x());
        assertEquals(-1, round.hit(first.x() + first.width(), first.y() + first.height() / 2.0));

        var classic = CallControlLayout.of(101, 132, 3, 48, false);
        var button = classic.button(0);
        assertEquals(0, classic.hit(button.x(), button.y()));
        assertEquals(-1, classic.hit(button.x() + button.width(), button.y()));
    }

    private static void checkControls(CallControlLayout layout) {
        int titleRow = layout.identityRow(52);
        assertTrue(titleRow > 0);
        assertTrue(layout.top() - 2 * titleRow >= titleRow);
        assertEquals(-1, layout.hit(layout.width() / 2.0, layout.top() - 1));
        assertEquals(-1, layout.hit(layout.width() / 2.0, layout.height()));
        for (int index = 0; index < layout.count(); index++) {
            var button = layout.button(index);
            assertTrue(button.width() >= 5 && button.height() >= 5);
            assertTrue(button.x() >= 0 && button.x() + button.width() <= layout.width());
            assertTrue(button.y() >= layout.top() && button.y() + button.height() <= layout.height());
            assertEquals(index, layout.hit(button.x() + button.width() / 2.0, button.y() + button.height() / 2.0));
            for (int prior = 0; prior < index; prior++) {
                var other = layout.button(prior);
                assertTrue(button.x() >= other.x() + other.width()
                        || other.x() >= button.x() + button.width()
                        || button.y() >= other.y() + other.height()
                        || other.y() >= button.y() + button.height());
            }
        }
    }
}
