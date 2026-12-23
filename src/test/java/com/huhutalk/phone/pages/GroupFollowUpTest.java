package com.huhutalk.phone.pages;

import com.huhutalk.network.GroupBudgetPayloads.Field;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.huhutalk.phone.pages.GroupFollowUp.*;

public class GroupFollowUpTest {
    @Test public void worldLabelsOverridePreviousGroupContext() {
        var calls = parse("自动请求上限设为活跃",Field.GROUP);
        assertEquals(Field.CALLS, calls.field());
        assertEquals(BudgetPreset.ACTIVE, calls.preset());
        assertEquals(Field.EVENTS, parse("主动群事件设为日常",Field.GROUP).field());
        assertTrue(parse("主动群事件和自动请求都改为8",Field.GROUP).ambiguous());
    }

    @Test public void estimateAndPreview() {
        var q = parse("那我现在每天还能用多少次？",Field.GROUP);
        assertEquals(Field.GROUP,q.field());
        assertFalse(q.adjust());
        q = parse("事件预算是什么意思，还剩多少？",Field.GROUP);
        assertEquals(Field.EVENTS,q.field());
        assertFalse(q.adjust());
        assertEquals(Field.CALLS,parse("全服每日调用还剩多少",Field.EVENTS).field());
        assertFalse(parse("这样会增加多少消耗？",Field.CALLS).adjust());
        assertFalse(parse("日常档能用几次？",Field.GROUP).adjust());
    }
    @Test public void oneFieldAtATime() {
        for (var f : new Field[]{Field.CALLS,Field.EVENTS,Field.GROUP}) {
            var q = parse("帮我调到日常档",f);
            assertEquals(f,q.field());
            assertEquals(BudgetPreset.DAILY,q.preset());
            assertTrue(q.adjust());
            assertTrue(parse("帮我调到节省档",f).adjust());
        }
        var own = parse("帮我把群额度调到节省档",Field.EVENTS);
        assertEquals(Field.GROUP,own.field());
        assertEquals(BudgetPreset.SAVE,own.preset());
        assertTrue(own.adjust());
        var q = parse("把群额度改为３０",Field.EVENTS);
        assertEquals(Field.GROUP,q.field());
        assertEquals(Integer.valueOf(30),q.value());
        assertTrue(q.adjust());
        assertTrue(parse("群额度和事件预算都设为30",Field.GROUP).ambiguous());
        assertTrue(parse("日常档和活跃档的区别",Field.GROUP).ambiguous());
    }
    @Test public void noModelGeneratedOrImplicitApproval() {
        for (var text : new String[]{"确认","同意","保存","不要调到活跃档","如果调到日常档会增加多少费用？",
                "改成1,000","改成1.5","改成-1","设置为999999999999","那帮我调高一点"}) {
            var q = parse(text,Field.GROUP);
            assertTrue(text,q == null || !q.adjust());
        }
        assertNull(parse("帮我调到其他群的日常档",Field.GROUP));
        assertNull(parse("音量调到50",Field.EVENTS));
        assertNull(parse("女仆日常生活是什么",Field.GROUP));
        assertNull(parse("怎么换壁纸",Field.GROUP));
        assertNull(parse("私聊额度还有多少",Field.GROUP));
    }
}
