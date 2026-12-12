package com.huhutalk.phone.pages;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ManualTextSourceTest {
    @Test
    public void readsEveryBuiltInEntryInBothLanguagesWithEnglishFallback() {
        var english = ManualTextSource.readShipped("en_us");
        var chinese = ManualTextSource.readShipped("ZH-CN");
        assertEquals(44, english.size());
        assertEquals(english, ManualTextSource.readShipped("fr_fr"));
        assertEquals(english, ManualTextSource.readShipped(null));
        assertEquals(english.stream().map(ManualTextSource.Text::entryKey).toList(),
                chinese.stream().map(ManualTextSource.Text::entryKey).toList());
        assertFalse(english.get(0).body().equals(chinese.get(0).body()));
        assertTrue(english.get(0).body().contains("without Touhou Little Maid"));
        assertTrue(chinese.get(0).body().contains("没有安装车万女仆"));
    }

    @Test
    public void bundledKeyHintsUsePackagedActionNames() {
        String key = "gui.huhutalk.manual.phone.keys.title";
        assertEquals(List.of(ManualTextSource.Key.CLICK, ManualTextSource.Key.BACK),
                ManualTextSource.keyArgs(key));
        var keys = ManualTextSource.readShipped("en_us").stream()
                .filter(text -> text.entryKey().equals(key))
                .findFirst().orElseThrow();
        assertTrue(keys.body().contains("Phone left click"));
        assertTrue(keys.body().contains("Phone right click"));
        assertFalse(keys.body().contains("%1$s"));
    }

    @Test
    public void extensionRegistrationDoesNotChangeBundledEntries() {
        String marker = "gui.huhutalk.manual.test.external";
        assertTrue(ManualPage.registerClientSection("manual_source_test", marker,
                List.of(new ManualPage.ManualEntry(marker, marker, null))));
        assertTrue(ManualPage.externalSections().stream().anyMatch(section -> section.title().equals(marker)));
        for (String language : List.of("en_us", "zh_cn")) {
            assertFalse(ManualTextSource.readShipped(language).stream()
                    .anyMatch(text -> text.sectionTitle().equals(marker) || text.body().equals(marker)));
        }
    }
}
