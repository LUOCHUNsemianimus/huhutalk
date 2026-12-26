package com.huhutalk.phone.pages;

import com.google.gson.JsonParser;
import com.huhutalk.client.assist.AskAiClient;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class AskAiControlsTest {
    @Test public void registryAndShippedWorkflowsCovered() throws Exception {
        var all=AskAiControls.ALL;
        assertFalse(all.isEmpty());
        var guides=new HashSet<String>();
        for (var item:SettingsGuide.values()) {
            String id=item.key();
            guides.add(id);
            assertTrue("Missing control "+id, all.containsKey(id));
            for (String lang:List.of("zh_cn","en_us")) {
                String key="gui.huhutalk.guide."+id;
                assertNotNull(key,ManualTextSource.shippedText(lang,key+".help"));
                String name=ManualTextSource.shippedText(lang,key);
                assertNotNull(key,name);
                assertTrue(key,AskAiControls.select(name,List.of()).contains(all.get(id)));
            }
        }
        var ids=new HashSet<String>();
        for (String resource:List.of("settings-extra","settings-animation","settings-video","voice-workflows")) {
            try (var reader=new InputStreamReader(AskAiControls.class.getResourceAsStream(
                    "/assets/huhutalk/ask_ai/"+resource+".json"),StandardCharsets.UTF_8)) {
                for (var row:JsonParser.parseReader(reader).getAsJsonObject().getAsJsonArray("records"))
                    assertTrue(ids.add(row.getAsJsonObject().get("id").getAsString()));
            }
        }
        var linked=new HashSet<String>();
        for (var e:all.values()) {
            assertFalse(e.terms().isEmpty());
            assertFalse(e.related().isEmpty());
            assertTrue(e.id(),all.keySet().containsAll(e.related()));
            assertFalse(e.related().contains(e.id()));
            if (!e.source().isEmpty()) linked.add(e.source());
            for (int i=0;i<2;i++) {
                assertFalse(e.path().get(i).isBlank());
                assertFalse(e.requires().get(i).isBlank());
                assertTrue(e.id(), guides.contains(e.id()) || !e.detail().get(i).isBlank());
                assertFalse(AskAiControls.describe(e,i==0).isBlank());
            }
            assertTrue(e.id(),e.terms().stream().anyMatch(q -> AskAiControls.select(q,List.of()).contains(e)));
        }
        assertEquals(ids,linked);
        System.out.printf("controls %d/%d, workflows %d/%d, extra %d%n",guides.size(),SettingsGuide.values().length,linked.size(),ids.size(),all.size()-guides.size());
    }

    @Test public void ambiguousAndRelatedControls() {
        for (var pair:Map.of("一敲键盘就误触了","threshold","停顿一下就被截断","silence","我想把底色也换掉","theme",
                "给她换个嗓子","binding","多人视频好卡","groupfps","想让她出去玩","outing","自拍左右反了","selfie",
                "随机点赞怎么回事","likes","照片找不到了","photo","字太小，看不清","font").entrySet())
            assertEquals(pair.getKey(),pair.getValue(),AskAiControls.select(pair.getKey(),List.of()).get(0).id());
    }

    @Test public void followsOnlyRecentQuestionsAndDoesNotExportHistory() {
        var turn=new AskAiClient.Turn("键盘声 PRIVATE_NAME","假答案 SECRET_ANSWER");
        var c=List.of(turn);
        assertTrue(AskAiControls.select("那要往哪边调",List.of()).isEmpty());
        assertEquals("threshold",AskAiControls.select("那要往哪边调",c).get(0).id());
        assertEquals("theme",AskAiControls.select("那背景色呢",c).get(0).id());
        var blank=new AskAiClient.Turn("那呢","x");
        assertTrue(AskAiControls.select("那呢",List.of(turn,blank,blank,blank,blank)).isEmpty());
        var prior=new AskAiClient.Source("initial","scope");
        var sources=new ArrayList<>(List.of(prior));
        AskAiControls.append(sources,"那要往哪边调",c,"zh_cn");
        assertSame(prior,sources.get(0));
        assertEquals(2,sources.size());
        assertTrue(sources.get(1).body().length()<=950);
        assertFalse(sources.toString().contains("PRIVATE_NAME"));
        assertFalse(sources.toString().contains("SECRET_ANSWER"));
    }
    @Test public void destinationsMatchShippedSectionTitles() {
        checkSection("gui.huhutalk.call.microphone.section", "mic", "threshold", "silence");
        checkSection("gui.huhutalk.call.video.group_settings", "groupfps", "fast", "rear");
        checkSection("gui.huhutalk.phone_settings.section.message", "fps", "quality");
        checkSection("gui.huhutalk.call.video.shaders", "pp", "pm", "gp", "gm");
        checkSection("gui.huhutalk.phone_settings.section.theme", "style", "theme", "cursor", "casepick");
        checkSection("gui.huhutalk.phone_settings.section.display", "icon");
    }

    private void checkSection(String key, String... ids) {
        for (String id : ids) {
            var paths = AskAiControls.ALL.get(id).path();
            assertEquals(id, "HuhuTalk 设置→" + ManualTextSource.shippedText("zh_cn", key), paths.get(0));
            assertEquals(id, "HuhuTalk settings > " + ManualTextSource.shippedText("en_us", key), paths.get(1));
        }
    }

}
