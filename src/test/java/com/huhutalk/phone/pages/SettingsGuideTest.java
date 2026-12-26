package com.huhutalk.phone.pages;

import com.huhutalk.network.GroupBudgetPayloads.Field;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.huhutalk.phone.pages.SettingsGuide.*;

public class SettingsGuideTest {
    @Test public void inlineOffersRequireExplicitValidLocalValues() {
        assertTrue(LocalSettingChange.eligible(parse("帮我关闭免打扰")));
        assertTrue(LocalSettingChange.eligible(parse("字号调到150%")));
        assertTrue(LocalSettingChange.eligible(parse("请把群视频帧率调到30")));
        assertFalse(LocalSettingChange.eligible(new Request(FPS,66,null)));
        assertFalse(LocalSettingChange.eligible(new Request(DND,null,null)));
        assertFalse(LocalSettingChange.eligible(new Request(DND,1,Field.GROUP)));
    }

    @Test public void noInlinePermissionsForSensitiveActions() {
        for (var item : java.util.List.of(MIC,SILENCE,REAR,RESCUE,SUPPLY,PRIVACY,STYLE,
                AUTONOMY,GROUP,BUDGET,PAYER,WORLD,PERSONAL,OWNER,VOICE,VISION,AI)) {
            for (int value : new int[]{0,1,500})
                assertFalse(item.name(),LocalSettingChange.eligible(new Request(item,value,null)));
        }
        for (var field : Field.values())
            assertFalse(LocalSettingChange.eligible(new Request(BUDGET,100,field)));
    }

    @Test public void searchAndHelp() {
        assertEquals(AUTONOMY,find("互动间隔").get(0));
        assertEquals(AUTONOMY,find("interaction interval").get(0));
        assertEquals(GROUP,find("群聊没反应").get(0));
        assertEquals(FONT,find("字太小").get(0));
        assertTrue(find("FPS").containsAll(java.util.List.of(FPS,GROUPFPS)));
        assertEquals(new Request(MESSAGE,null,null),parse("消息动画按钮有什么用"));
        assertEquals(BUTTONS,parse("授权一次按钮是什么意思").item());
        assertEquals(new Request(FONT,150,null),parse("字号调到150%"));
        assertTrue(find("missing_test_term").isEmpty());
    }
    @Test public void changeRequiresOneExplicitRequest() {
        assertEquals(new Request(DND,0,null),parse("帮我关闭免打扰"));
        assertEquals(new Request(DND,1,null),parse("turn on do not disturb"));
        assertEquals(new Request(GROUPFPS,30,null),parse("请把群视频帧率调到30"));
        assertNull(parse("不要关闭免打扰"));
        assertNull(parse("关闭免打扰并开启麦克风自动触发"));
        assertNull(parse("回复：打开消息动画"));
        assertNull(parse("帮我把群视频帧率设为66"));
        assertNull(parse("帮我关闭群赞助"));
        assertNull(parse("请把每日额度调到100"));
        assertFalse(PAYER.valid(1));
        assertFalse(PRIVACY.valid(1));
    }
    @Test public void quotaSearchRoutesAreReadOnly() {
        for (String query : java.util.List.of("每日额度", "群聊与额度管理", "本群额度", "每日群额度",
                "Group chat and quota management")) {
            assertEquals(query, BUDGET, find(query).get(0));
            assertEquals(query, new Request(BUDGET,null,null), parse(query));
        }
        for (String query : java.util.List.of("群聊调度", "群聊设置")) {
            assertEquals(query, GROUP, find(query).get(0));
            assertEquals(query, new Request(GROUP,null,null), parse(query));
        }
        for (String query : java.util.List.of("全服额度", "全服互动设置")) {
            assertEquals(query, WORLD, find(query).get(0));
            assertEquals(query, new Request(WORLD,null,null), parse(query));
        }
        assertNull(parse("本群额度设为100"));
        assertNull(parse("全服额度设为100"));
        assertFalse(LocalSettingChange.eligible(parse("把群额度设为节省")));
    }
    @Test public void budgetFieldsRemainDistinct() {
        assertEquals(new Request(BUDGET,20,Field.GROUP),parse("把群额度设为节省"));
        assertEquals(new Request(BUDGET,128,Field.CALLS),parse("每日调用上限设为活跃"));
        assertEquals(new Request(BUDGET,0,Field.EVENTS),parse("事件预算调到0"));
        assertEquals(new Request(BUDGET,64,Field.CALLS),parse("自动请求上限设为日常"));
        assertEquals(new Request(BUDGET,1,Field.EVENTS),parse("主动群事件设为节省"));
        assertNull(parse("群额度设为-1"));
        assertNull(parse("群额度调到9999999999"));
    }

    @Test public void sensitiveRequestsRouteToLocalDestinations() {
        assertEquals(PERSONAL, sensitiveDestination("replace my API-key"));
        assertEquals(AI, sensitiveDestination("清除问问 AI 密钥"));
        assertEquals(MIC, sensitiveDestination("revoke microphone permission"));
        assertEquals(PAYER, sensitiveDestination("pause group sponsorship"));
        assertEquals(BUDGET, sensitiveDestination("increase the group quota"));
        assertEquals(WORLD, sensitiveDestination("修改服务器配置"));
        assertNull(sensitiveDestination("Disable immersive chat."));
    }

    @Test public void quotaCommandsNavigateWithoutLocalChangeOffers() {
        String[] commands = {"把世界额度预设切换到日常", "set world calls to 64",
                "把本群额度预设改成活跃", "set group quota to 30",
                "把付款额度预设设为节省", "群赞助额度调到20"};
        Request[] expected = {new Request(WORLD, null, null, BudgetPreset.DAILY),
                new Request(WORLD, 64, Field.CALLS),
                new Request(BUDGET, null, null, BudgetPreset.ACTIVE), new Request(BUDGET, 30, Field.GROUP),
                new Request(PAYER, null, null, BudgetPreset.SAVE), new Request(PAYER, 20, null)};
        for (int i = 0; i < commands.length; i++) {
            String command = commands[i];
            assertEquals(command, expected[i], parse(command));
            assertEquals(command, expected[i].item(), sensitiveDestination(command));
            assertFalse(command, LocalSettingChange.eligible(parse(command)));
        }
        assertEquals(WORLD, sensitiveDestination("主动群事件设为节省"));
        assertEquals(BUDGET, sensitiveDestination("本群额度设为100"));
        assertEquals(WORLD, sensitiveDestination("全服额度设为100"));
    }

    @Test public void everyAllowlistedMappingAcceptsAValidValue() {
        for (var item : java.util.List.of(DND, WHISPER, IMMERSIVE, MESSAGE, UI, INK, FAST, PP, PM, GP, GM))
            assertTrue(item.name(), LocalSettingChange.eligible(new Request(item, 1, null)));
        for (var item : java.util.List.of(FPS, GROUPFPS))
            assertTrue(item.name(), LocalSettingChange.eligible(new Request(item, 30, null)));
        for (var item : java.util.List.of(FONT, LIGHT, SIZE, MAX, TYPING))
            assertTrue(item.name(), LocalSettingChange.eligible(new Request(item, 100, null)));
    }
}
