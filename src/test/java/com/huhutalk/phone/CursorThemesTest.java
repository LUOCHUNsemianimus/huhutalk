package com.huhutalk.phone;

import com.google.gson.JsonParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class CursorThemesTest {
    private static final String VALID = """
            {"name":" Pack Cursor ","texture":"huhutalk:textures/cursors/pack.png",
             "width":4,"height":96,"hotspotX":0,"hotspotY":1,"mirror":true}
            """;

    @Test
    public void parsesInclusiveSizeAndHotspotBoundaries() {
        var theme = parse(VALID);
        assertEquals("Pack Cursor", theme.name());
        assertEquals(new ResourceLocation("huhutalk:textures/cursors/pack.png"), theme.texture());
        assertEquals(4, theme.width());
        assertEquals(96, theme.height());
        assertEquals(0f, theme.hotspotX(), 0f);
        assertEquals(1f, theme.hotspotY(), 0f);
        assertTrue(theme.mirror());
    }

    @Test
    public void rejectsInvalidDimensionsAndHotspots() {
        for (String width : List.of("3", "4.5", "97")) {
            assertThrows(RuntimeException.class, () -> parse(VALID.replace("\"width\":4", "\"width\":" + width)));
        }
        for (String hotspot : List.of("-0.01", "1.01", "\"NaN\"")) {
            assertThrows(IllegalArgumentException.class,
                    () -> parse(VALID.replace("\"hotspotX\":0", "\"hotspotX\":" + hotspot)));
        }
    }

    @Test
    public void rejectsInvalidNameAndTexturePath() {
        assertThrows(IllegalArgumentException.class, () -> parse(VALID.replace(" Pack Cursor ", " ")));
        assertThrows(IllegalArgumentException.class, () -> parse(VALID.replace("pack.png", "pack.jpg")));
    }

    @Test
    public void loadsValidEntriesInOrderAndIgnoresReservedAndBrokenEntries() {
        var catalog = CursorThemes.load(Map.of(
                key("z"), resource(VALID),
                key("a"), resource(VALID),
                key("fox"), resource(VALID),
                key("dot"), resource(VALID),
                key("invalid"), resource("{}"),
                key("missing"), resource(VALID.replace("pack.png", "missing.png"))),
                texture -> !texture.getPath().endsWith("missing.png"));

        assertEquals(List.of("fox", "a", "z"), List.copyOf(catalog.keySet()));
        assertEquals("Pack Cursor", catalog.get("fox").name());
        assertNull(catalog.get("dot"));
        assertEquals("fox", CursorThemes.nextId(catalog, "dot"));
        assertEquals("a", CursorThemes.nextId(catalog, "fox"));
        assertEquals("z", CursorThemes.nextId(catalog, "a"));
        assertEquals("dot", CursorThemes.nextId(catalog, "z"));
    }

    @Test
    public void rebuildRestoresBuiltInFoxAndFallsBackForMissingSelection() {
        var previous = CursorThemes.load(Map.of(key("pack"), resource(VALID)), texture -> true);
        assertNotNull(previous.get("pack"));
        var reloaded = CursorThemes.load(Map.of(key("fox"), resource(VALID)), texture -> false);
        assertNull(reloaded.get("pack"));
        assertEquals("fox", CursorThemes.nextId(reloaded, "pack"));
        assertEquals("dot", CursorThemes.nextId(reloaded, "fox"));
        assertEquals(new ResourceLocation("huhutalk:textures/gui/fox_cursor.png"), reloaded.get("fox").texture());
    }

    private static CursorThemes.Theme parse(String json) {
        return CursorThemes.parse(JsonParser.parseString(json).getAsJsonObject());
    }

    private static ResourceLocation key(String id) {
        return new ResourceLocation("huhutalk", "cursors/" + id + ".json");
    }

    private static Resource resource(String json) {
        return new Resource(null, () -> new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
    }
}
