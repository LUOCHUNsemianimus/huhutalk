package com.huhutalk.core.voice;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.huhutalk.common.voice.VoiceExpression;
import com.huhutalk.common.voice.VoiceIds;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * 纯 Store 的默认值、持久化、继承优先级、安全快照、损坏保护与容量边界测试。
 */
public class VoiceSettingsStoreTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private static VoiceException.Code code(Path global, Path selections) {
        return assertThrows(VoiceException.class,
                () -> new VoiceSettingsStore(global, selections)).code();
    }

    @Test
    public void selectionOnlyIgnoresGlobalConfigurationAndUsesCurrentOwner() throws Exception {
        Path global = folder.getRoot().toPath().resolve("global.json");
        Path selections = folder.getRoot().toPath().resolve("world.json");
        String owner = UUID.randomUUID().toString();
        String maid = UUID.randomUUID().toString();
        VoiceSettingsStore store = new VoiceSettingsStore(global, selections);
        store.setMaidVoice(owner, maid, "personal_voice");
        Files.writeString(global, "invalid global configuration");

        assertEquals("personal_voice", VoiceSettingsStore.selectionOnly(selections, owner, maid));
        assertEquals(VoiceIds.DEFAULT_VOICE,
                VoiceSettingsStore.selectionOnly(selections, UUID.randomUUID().toString(), maid));
        assertEquals(VoiceException.Code.CORRUPT, code(global, selections));
    }

    @Test
    public void missingFilesUseLegacyDefaultsAndRebuildRestoresSelections() throws Exception {
        Path global = folder.newFolder("defaults").toPath().resolve("global.json");
        Path selections = folder.newFolder("defaults-world").toPath().resolve("selections.json");
        VoiceSettingsStore store = new VoiceSettingsStore(global, selections);

        VoiceSettingsStore.Snapshot defaults = store.snapshot();
        assertEquals(VoiceSettingsStore.CredentialMode.LEGACY_ALIYUN, defaults.mode());
        assertFalse(defaults.hasIndependentKey());
        assertEquals("", defaults.workspaceId());
        assertEquals(VoiceIds.DEFAULT_VOICE, defaults.defaultVoiceId());
        assertTrue(defaults.library().isEmpty());
        assertEquals(VoiceException.Code.NO_CREDENTIALS,
                assertThrows(VoiceException.class, store::credentials).code());

        UUID owner = UUID.randomUUID();
        String maid = UUID.randomUUID().toString();
        store.editGlobal(VoiceSettingsStore.CredentialMode.INDEPENDENT,
                "super-secret-key", "ws-123", "global_voice");
        assertTrue(store.setMaidVoice(owner.toString(), maid, "personal_voice"));

        VoiceSettingsStore rebuilt = new VoiceSettingsStore(global, selections);
        assertEquals(VoiceSettingsStore.CredentialMode.INDEPENDENT,
                rebuilt.snapshot().mode());
        assertTrue(rebuilt.snapshot().hasIndependentKey());
        assertEquals("ws-123", rebuilt.snapshot().workspaceId());
        assertEquals("global_voice", rebuilt.snapshot().defaultVoiceId());
        assertEquals("personal_voice", rebuilt.resolveVoice(owner.toString(), maid));
        assertTrue(rebuilt.credentials().configured());

        // 空/空白个人覆盖删除并动态继承当前全局默认；owner 之间隔离。
        assertTrue(rebuilt.setMaidVoice(owner.toString(), maid, "   "));
        assertEquals("global_voice", rebuilt.resolveVoice(owner.toString(), maid));
        rebuilt.editGlobal(null, null, null, "global_voice_2");
        assertEquals("global_voice_2", rebuilt.resolveVoice(owner.toString(), maid));
        assertEquals("global_voice_2", rebuilt.resolveVoice(UUID.randomUUID().toString(), maid));
        assertEquals("", rebuilt.maidVoice(owner.toString(), maid));
    }

    @Test
    public void snapshotAndCredentialsNeverExposeApiKey() throws Exception {
        VoiceSettingsStore store = storeAtNewPaths();
        String secret = "sk-FAKE-SECRET-0123456789";
        VoiceSettingsStore.Snapshot snapshot = store.editGlobal(
                VoiceSettingsStore.CredentialMode.INDEPENDENT, secret, "ws-1", "voice_a");

        assertFalse(snapshot.toString().contains(secret));
        assertFalse(snapshot.library().toString().contains(secret));
        assertFalse(store.credentials().toString().contains(secret));
        assertTrue(store.credentials().configured());
        assertTrue(snapshot.hasIndependentKey());
    }

    @Test
    public void independentEmptyKeyNeverFallsBackAndLegacyShowsNoCredential() throws Exception {
        VoiceSettingsStore store = storeAtNewPaths();
        store.editGlobal(VoiceSettingsStore.CredentialMode.INDEPENDENT, "", "", "");
        assertEquals(VoiceException.Code.NO_CREDENTIALS,
                assertThrows(VoiceException.class, store::credentials).code());

        store.editGlobal(VoiceSettingsStore.CredentialMode.LEGACY_ALIYUN, null, null, null);
        assertEquals(VoiceException.Code.NO_CREDENTIALS,
                assertThrows(VoiceException.class, store::credentials).code());
    }

    @Test
    public void corruptExistingFilesAreRejectedAndLeftUntouched() throws Exception {
        Path root = folder.newFolder("corrupt").toPath();
        Path global = root.resolve("global.json");
        Path selections = root.resolve("selections.json");
        byte[] corrupt = "{not-json".getBytes(StandardCharsets.UTF_8);
        Files.write(global, corrupt);
        assertEquals(VoiceException.Code.CORRUPT, code(global, selections));
        assertEquals("{not-json", Files.readString(global, StandardCharsets.UTF_8));

        Files.delete(global);
        Files.writeString(selections, "{\"schema\":1,\"selections\":[{\"ownerUuid\":\"bad\"}]}");
        assertEquals(VoiceException.Code.CORRUPT, code(global, selections));
        assertTrue(Files.size(selections) > 0L);
    }

    @Test
    public void oversizedGlobalFileIsRejected() throws Exception {
        Path root = folder.newFolder("oversized").toPath();
        Path global = root.resolve("global.json");
        Files.write(global, new byte[VoiceSettingsStore.MAX_GLOBAL_FILE_BYTES + 1]);
        assertEquals(VoiceException.Code.CORRUPT,
                code(global, root.resolve("selections.json")));
    }

    @Test
    public void saveFailureKeepsOldMemoryAndFileState() throws Exception {
        Path blockedParent = folder.newFile("blocked-parent").toPath();
        Path global = blockedParent.resolve("global.json");
        Path selections = folder.newFolder("save-world").toPath().resolve("selections.json");
        VoiceSettingsStore store = new VoiceSettingsStore(global, selections);
        assertEquals(VoiceSettingsStore.CredentialMode.LEGACY_ALIYUN, store.snapshot().mode());

        assertEquals(VoiceException.Code.IO,
                assertThrows(VoiceException.class, () -> store.editGlobal(
                        VoiceSettingsStore.CredentialMode.INDEPENDENT,
                        "key", "ws", "voice")).code());
        assertEquals(VoiceSettingsStore.CredentialMode.LEGACY_ALIYUN, store.snapshot().mode());
        assertTrue(Files.isRegularFile(blockedParent));
    }

    @Test
    public void libraryKeepsOnlyMostRecentHundredWithIdempotentIds() throws Exception {
        VoiceSettingsStore store = storeAtNewPaths();
        for (int i = 0; i < 101; i++) {
            assertTrue(store.recordCreated("voice_" + i, VoiceIds.MODEL, "p" + i,
                    VoiceSettingsStore.VoiceKind.DESIGNED));
        }
        VoiceSettingsStore.Snapshot snapshot = store.snapshot();
        assertEquals(VoiceSettingsStore.MAX_LIBRARY_ENTRIES, snapshot.library().size());
        assertEquals("voice_100", snapshot.library().get(0).voiceId());
        assertEquals("voice_1", snapshot.library().get(99).voiceId());
        assertFalse(store.recordCreated("voice_50", VoiceIds.MODEL, "p50",
                VoiceSettingsStore.VoiceKind.CLONED));
        assertEquals(VoiceSettingsStore.MAX_LIBRARY_ENTRIES,
                store.snapshot().library().size());
    }

    @Test
    public void selectionsFileOverLimitIsRejected() throws Exception {
        Path root = folder.newFolder("too-many").toPath();
        Path global = root.resolve("global.json");
        Path selections = root.resolve("selections.json");
        JsonObject rootObject = new JsonObject();
        rootObject.addProperty("schema", VoiceSettingsStore.SCHEMA);
        JsonArray array = new JsonArray();
        for (int i = 0; i <= VoiceSettingsStore.MAX_SELECTIONS; i++) {
            JsonObject entry = new JsonObject();
            entry.addProperty("ownerUuid", new UUID(0L, i).toString());
            entry.addProperty("maidStableId", "maid");
            entry.addProperty("voiceId", "voice_" + i);
            array.add(entry);
        }
        rootObject.add("selections", array);
        Files.writeString(selections, new Gson().toJson(rootObject));
        assertEquals(VoiceException.Code.CORRUPT, code(global, selections));
    }

    @Test
    public void invalidIdentifiersAndDefaultsAreValidated() throws Exception {
        VoiceSettingsStore store = storeAtNewPaths();
        assertEquals(VoiceException.Code.VALIDATION, assertThrows(VoiceException.class,
                () -> store.setMaidVoice("not-a-uuid", "maid", "voice_a")).code());
        assertEquals(VoiceException.Code.VALIDATION, assertThrows(VoiceException.class,
                () -> store.setMaidVoice(UUID.randomUUID().toString(), "maid", "bad voice")).code());
        assertEquals(VoiceException.Code.VALIDATION, assertThrows(VoiceException.class,
                () -> store.editGlobal(null, null, "../ws", null)).code());

        VoiceSettingsStore.Snapshot cleared = store.editGlobal(null, null, null, "");
        assertEquals(VoiceIds.DEFAULT_VOICE, cleared.defaultVoiceId());
        assertEquals(VoiceIds.DEFAULT_VOICE,
                store.resolveVoice(UUID.randomUUID().toString(), "maid"));
    }

    @Test
    public void legacyFilesWithoutInstructionLoadAndInheritDynamically() throws Exception {
        Path root = folder.newFolder("legacy-instruction").toPath();
        Path global = root.resolve("global.json");
        Path selections = root.resolve("selections.json");
        UUID owner = UUID.randomUUID();
        String maid = "maid_alpha";
        Files.writeString(global, "{\"schema\":1,\"credentialMode\":\"LEGACY_ALIYUN\","
                + "\"independentApiKey\":\"\",\"workspaceId\":\"\","
                + "\"defaultVoiceId\":\"voice_a\",\"library\":[]}");
        Files.writeString(selections, "{\"schema\":1,\"selections\":[{\"ownerUuid\":\""
                + owner + "\",\"maidStableId\":\"" + maid
                + "\",\"voiceId\":\"voice_b\"}]}");

        VoiceSettingsStore store = new VoiceSettingsStore(global, selections);
        assertEquals("", store.snapshot().defaultInstruction());
        assertEquals("", store.maidInstruction(owner.toString(), maid));
        assertEquals("", store.resolveInstruction(owner.toString(), maid));
        assertEquals("voice_b", store.resolveVoice(owner.toString(), maid));

        store.editGlobal(null, null, null, null, "全局温柔");
        assertEquals("全局温柔", store.snapshot().defaultInstruction());
        assertEquals("全局温柔", store.resolveInstruction(owner.toString(), maid));

        assertTrue(store.setMaidSettings(owner.toString(), maid, null, "个人轻声"));
        assertEquals("个人轻声", store.maidInstruction(owner.toString(), maid));
        assertEquals("个人轻声", store.resolveInstruction(owner.toString(), maid));
        assertEquals("全局温柔",
                store.resolveInstruction(UUID.randomUUID().toString(), maid));

        // instruction 覆盖独立清除后动态继承 global。
        assertTrue(store.setMaidInstruction(owner.toString(), maid, "  "));
        assertEquals("", store.maidInstruction(owner.toString(), maid));
        assertEquals("全局温柔", store.resolveInstruction(owner.toString(), maid));
        assertEquals("voice_b", store.maidVoice(owner.toString(), maid));

        VoiceSettingsStore rebuilt = new VoiceSettingsStore(global, selections);
        assertEquals("全局温柔", rebuilt.snapshot().defaultInstruction());
        assertEquals("", rebuilt.maidInstruction(owner.toString(), maid));
    }

    @Test
    public void voiceAndInstructionOverridesClearIndependently() throws Exception {
        VoiceSettingsStore store = storeAtNewPaths();
        UUID owner = UUID.randomUUID();
        String maid = "maid_alpha";
        assertTrue(store.setMaidSettings(owner.toString(), maid, "voice_a", "轻声"));
        assertFalse(store.setMaidSettings(owner.toString(), maid, "voice_a", "轻声"));

        assertTrue(store.setMaidVoice(owner.toString(), maid, ""));
        assertEquals("", store.maidVoice(owner.toString(), maid));
        assertEquals("轻声", store.maidInstruction(owner.toString(), maid));

        assertTrue(store.setMaidInstruction(owner.toString(), maid, ""));
        assertEquals("", store.maidVoice(owner.toString(), maid));
        assertEquals("", store.maidInstruction(owner.toString(), maid));
        assertEquals(VoiceException.Code.VALIDATION, assertThrows(VoiceException.class,
                () -> store.setMaidSettings(owner.toString(), maid, null, null)).code());
    }

    @Test
    public void dualFieldSaveFailureKeepsBothOldMemoryAndFile() throws Exception {
        Path root = folder.newFolder("atomic-instruction").toPath();
        Path global = root.resolve("global.json");
        Path blockedParent = root.resolve("blocked");
        Path selections = blockedParent.resolve("selections.json");
        VoiceSettingsStore store = new VoiceSettingsStore(global, selections);
        UUID owner = UUID.randomUUID();
        String maid = "maid_alpha";

        Files.writeString(blockedParent, "not-a-directory");
        assertEquals(VoiceException.Code.IO, assertThrows(VoiceException.class,
                () -> store.setMaidSettings(owner.toString(), maid, "voice_a", "轻声")).code());
        assertEquals("", store.maidVoice(owner.toString(), maid));
        assertEquals("", store.maidInstruction(owner.toString(), maid));
        assertTrue(Files.isRegularFile(blockedParent));
    }

    @Test
    public void instructionFieldsKeepSingleFieldLimit() throws Exception {
        VoiceSettingsStore store = storeAtNewPaths();
        UUID owner = UUID.randomUUID();
        String maid = "maid_alpha";
        String max = "x".repeat(VoiceExpression.MAX_INSTRUCTION_CHARS);

        store.editGlobal(null, null, null, null, max);
        assertEquals(max, store.snapshot().defaultInstruction());
        assertEquals(VoiceException.Code.VALIDATION, assertThrows(VoiceException.class,
                () -> store.editGlobal(null, null, null, null, max + "x")).code());
        assertEquals(max, store.snapshot().defaultInstruction());

        assertTrue(store.setMaidSettings(owner.toString(), maid, "voice_a", max));
        assertEquals(max, store.maidInstruction(owner.toString(), maid));
        assertEquals(VoiceException.Code.VALIDATION, assertThrows(VoiceException.class,
                () -> store.setMaidSettings(owner.toString(), maid, null, max + "x")).code());
        assertEquals(max, store.maidInstruction(owner.toString(), maid));
        assertEquals("voice_a", store.maidVoice(owner.toString(), maid));
    }

    private VoiceSettingsStore storeAtNewPaths() throws java.io.IOException {
        Path root = folder.newFolder().toPath();
        return new VoiceSettingsStore(root.resolve("global.json"), root.resolve("selections.json"));
    }
}
