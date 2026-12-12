package com.huhutalk.core.voice;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.huhutalk.common.voice.VoiceExpression;
import com.huhutalk.common.voice.VoiceIds;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 纯 Java 的语音平台配置与选择存储，不依赖 Minecraft。
 *
 * <p>全局文件包含凭据模式、独立 key、workspace、全局默认音色和最近创建的音色元数据；
 * 世界文件按 {@code ownerUuid + maidStableId} 保存每主人每女仆的音色覆盖。对外
 * {@link Snapshot} 永远不含 key，私有配置对象也不提供会打印 key 的 {@code toString}。</p>
 *
 * <p><b>线程：</b>调用方应在服务器主线程访问；本类自身用 {@code synchronized} 防止同一
 * 实例被并发修改。</p>
 */
public final class VoiceSettingsStore {

    public static final int SCHEMA = 1;
    public static final int MAX_LIBRARY_ENTRIES = 100;
    public static final int MAX_SELECTIONS = 2048;
    public static final int MAX_API_KEY_CHARS = 4096;
    public static final int MAX_GLOBAL_FILE_BYTES = 1024 * 1024;
    public static final int MAX_SELECTIONS_FILE_BYTES = 2 * 1024 * 1024;
    public static final int MAX_PREFIX_CHARS = 10;
    public static final int MAX_TARGET_MODEL_CHARS = 128;
    public static final int MAX_WORKSPACE_CHARS = 64;

    private static final Gson GSON = new Gson();
    private static final Pattern WORKSPACE =
            Pattern.compile("[A-Za-z0-9][A-Za-z0-9-]{0,63}");
    private static final Pattern OWNER_UUID = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-"
                    + "[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern MAID_ID =
            Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{0,127}");
    private static final Pattern PREFIX = Pattern.compile("[A-Za-z0-9]{1,10}");

    private final Path globalConfigPath;
    private final Path selectionsPath;
    private GlobalConfig global;
    private Map<SelectionKey, String> selections;
    private Map<SelectionKey, String> instructionSelections;

    /**
     * 读取两个文件；文件缺失使用默认值，已存在但损坏时抛明确错误且不写回。
     */
    public VoiceSettingsStore(Path globalConfigPath, Path selectionsPath) {
        this.globalConfigPath = Objects.requireNonNull(globalConfigPath, "globalConfigPath")
                .toAbsolutePath().normalize();
        this.selectionsPath = Objects.requireNonNull(selectionsPath, "selectionsPath")
                .toAbsolutePath().normalize();
        this.global = loadGlobal(this.globalConfigPath);
        LoadedSelections loaded = loadSelections(this.selectionsPath);
        this.selections = loaded.voices();
        this.instructionSelections = loaded.instructions();
    }

    public synchronized Snapshot snapshot() {
        String configured = global.defaultVoiceId;
        String effective = configured == null || configured.isBlank()
                ? VoiceIds.DEFAULT_VOICE : configured;
        return new Snapshot(global.mode, hasIndependentKey(), global.workspaceId,
                effective, global.defaultInstruction, global.library);
    }

    public synchronized CredentialMode credentialMode() {
        return global.mode;
    }

    public synchronized boolean hasIndependentKey() {
        return global.independentApiKey != null && !global.independentApiKey.isBlank();
    }

    public synchronized String workspaceId() {
        return global.workspaceId;
    }

    /**
     * 只读取不写入的优先级解析：个人非空覆盖 &gt; 全局默认 &gt; 平台出厂默认。
     */
    public synchronized String resolveVoice(String ownerUuid, String maidStableId) {
        SelectionKey key = new SelectionKey(normalizeOwner(ownerUuid), normalizeMaid(maidStableId));
        String personal = selections.get(key);
        if (personal != null && !personal.isBlank()) {
            return personal;
        }
        String configured = global.defaultVoiceId;
        return configured == null || configured.isBlank()
                ? VoiceIds.DEFAULT_VOICE : configured;
    }

    /** Resolves the world selection without constructing a credential-bearing store. */
    static String selectionOnly(Path path, String ownerUuid, String maidStableId) {
        SelectionKey key = new SelectionKey(normalizeOwner(ownerUuid), normalizeMaid(maidStableId));
        return loadSelections(path).voices().getOrDefault(key, VoiceIds.DEFAULT_VOICE);
    }

    /** 当前女仆的个人覆盖；没有则空串。 */
    public synchronized String maidVoice(String ownerUuid, String maidStableId) {
        SelectionKey key = new SelectionKey(normalizeOwner(ownerUuid), normalizeMaid(maidStableId));
        String value = selections.get(key);
        return value == null ? "" : value;
    }

    /** 当前女仆的个人风格指令覆盖；没有则空串。 */
    public synchronized String maidInstruction(String ownerUuid, String maidStableId) {
        SelectionKey key = new SelectionKey(normalizeOwner(ownerUuid), normalizeMaid(maidStableId));
        String value = instructionSelections.get(key);
        return value == null ? "" : value;
    }

    /** 全局默认风格指令；未设置时为空串。 */
    public synchronized String defaultInstruction() {
        return global.defaultInstruction;
    }

    /**
     * 风格指令优先级：个人非空覆盖 &gt; 全局默认 &gt; 空串。{@code maidStableId} 为
     * null 时只读全局默认（用于平台级试听）；owner 仍必须为合法 UUID。
     */
    public synchronized String resolveInstruction(String ownerUuid, String maidStableId) {
        String owner = normalizeOwner(ownerUuid);
        if (maidStableId != null) {
            String personal = instructionSelections.get(
                    new SelectionKey(owner, normalizeMaid(maidStableId)));
            if (personal != null && !personal.isBlank()) {
                return personal;
            }
        }
        return global.defaultInstruction;
    }

    /**
     * 修改全局设置。{@code null} 表示保留原值；{@code apiKey} 空串表示清除；
     * {@code workspaceId} 空串表示清除；{@code defaultVoiceId} 空串表示恢复平台出厂默认。
     */
    public synchronized Snapshot editGlobal(CredentialMode mode, String independentApiKey,
                                            String workspaceId, String defaultVoiceId) {
        return editGlobal(mode, independentApiKey, workspaceId, defaultVoiceId, null);
    }

    /**
     * 修改全局设置，包含默认场景指令。{@code null} 表示保留原值；空串表示清除。
     */
    public synchronized Snapshot editGlobal(CredentialMode mode, String independentApiKey,
                                            String workspaceId, String defaultVoiceId,
                                            String defaultInstruction) {
        GlobalConfig next = global.copy();
        if (mode != null) {
            next.mode = mode;
        }
        if (independentApiKey != null) {
            String key = independentApiKey.trim();
            if (key.length() > MAX_API_KEY_CHARS) {
                throw validation("independent API key exceeds " + MAX_API_KEY_CHARS + " characters");
            }
            next.independentApiKey = key;
        }
        if (workspaceId != null) {
            String workspace = workspaceId.trim();
            if (!workspace.isEmpty() && !WORKSPACE.matcher(workspace).matches()) {
                throw validation("workspace id must be 1-" + MAX_WORKSPACE_CHARS
                        + " letters, digits or '-'");
            }
            next.workspaceId = workspace;
        }
        if (defaultVoiceId != null) {
            String voice = defaultVoiceId.trim();
            next.defaultVoiceId = voice.isEmpty() ? "" : VoiceIds.validate(voice);
        }
        if (defaultInstruction != null) {
            next.defaultInstruction = VoiceExpression.normalizeInstruction(defaultInstruction);
        }
        saveGlobal(next);
        global = next;
        return snapshot();
    }

    /**
     * 设置/清除个人覆盖。空或空白音色 ID 删除覆盖并继承全局默认。
     *
     * @return 是否实际改变并落盘
     */
    public synchronized boolean setMaidVoice(String ownerUuid, String maidStableId, String voiceId) {
        // 保留旧语义：null/空白都清除个人音色覆盖，不触碰 instruction。
        return setMaidSettings(ownerUuid, maidStableId,
                voiceId == null ? "" : voiceId, null);
    }

    /** 只修改个人 instruction，保留既有音色覆盖；null/空白清除。 */
    public synchronized boolean setMaidInstruction(String ownerUuid, String maidStableId,
                                                   String instruction) {
        return setMaidSettings(ownerUuid, maidStableId, null,
                instruction == null ? "" : instruction);
    }

    /**
     * 一次原子写入个人音色与 instruction。字段为 {@code null} 表示保留；空串表示清除
     * 对应覆盖。两项都 {@code null} 属于无效调用。只有文件写入成功后才同时发布两个
     * 内存 Map，失败不会出现只更新一半的状态。
     *
     * @return 是否实际改变并落盘
     */
    public synchronized boolean setMaidSettings(String ownerUuid, String maidStableId,
                                                String voiceId, String instruction) {
        if (voiceId == null && instruction == null) {
            throw validation("at least one of voiceId or instruction must be provided");
        }
        SelectionKey key = new SelectionKey(normalizeOwner(ownerUuid), normalizeMaid(maidStableId));
        Map<SelectionKey, String> nextVoices = new LinkedHashMap<>(selections);
        Map<SelectionKey, String> nextInstructions = new LinkedHashMap<>(instructionSelections);
        boolean changed = false;

        if (voiceId != null) {
            String cleaned = voiceId.trim();
            if (cleaned.isEmpty()) {
                if (nextVoices.remove(key) != null) {
                    changed = true;
                }
            } else {
                String valid = VoiceIds.validate(cleaned);
                if (!nextVoices.containsKey(key) && nextVoices.size() >= MAX_SELECTIONS) {
                    throw new VoiceException(VoiceException.Code.CONFLICT,
                            "voice selection limit of " + MAX_SELECTIONS + " was reached");
                }
                String previous = nextVoices.put(key, valid);
                if (!valid.equals(previous)) {
                    changed = true;
                }
            }
        }

        if (instruction != null) {
            String cleaned = VoiceExpression.normalizeInstruction(instruction);
            if (cleaned.isEmpty()) {
                if (nextInstructions.remove(key) != null) {
                    changed = true;
                }
            } else {
                if (!nextInstructions.containsKey(key)
                        && nextInstructions.size() >= MAX_SELECTIONS) {
                    throw new VoiceException(VoiceException.Code.CONFLICT,
                            "instruction selection limit of " + MAX_SELECTIONS
                                    + " was reached");
                }
                String previous = nextInstructions.put(key, cleaned);
                if (!cleaned.equals(previous)) {
                    changed = true;
                }
            }
        }

        if (!changed) {
            return false;
        }
        saveSelections(nextVoices, nextInstructions);
        selections = nextVoices;
        instructionSelections = nextInstructions;
        return true;
    }

    /**
     * 记录一次已成功的云端创建。同一 voiceId 幂等；只保留最近
     * {@value #MAX_LIBRARY_ENTRIES} 条元数据，不删除云端音色。
     *
     * @return 是否新增了记录
     */
    public synchronized boolean recordCreated(String voiceId, String targetModel,
                                              String prefix, VoiceKind kind) {
        String validId = VoiceIds.validate(voiceId);
        if (targetModel == null || !targetModel.equals(VoiceIds.MODEL)) {
            throw validation("created voice target model does not match");
        }
        if (prefix == null || !PREFIX.matcher(prefix).matches()) {
            throw validation("created voice prefix must be 1-" + MAX_PREFIX_CHARS
                    + " letters or digits");
        }
        if (kind == null) {
            throw validation("created voice kind must not be null");
        }
        for (VoiceEntry entry : global.library) {
            if (entry.voiceId().equals(validId)) {
                return false;
            }
        }
        List<VoiceEntry> nextLibrary = new ArrayList<>();
        nextLibrary.add(new VoiceEntry(validId, targetModel, prefix, kind,
                System.currentTimeMillis()));
        for (VoiceEntry entry : global.library) {
            if (nextLibrary.size() >= MAX_LIBRARY_ENTRIES) {
                break;
            }
            nextLibrary.add(entry);
        }
        GlobalConfig next = global.copy();
        next.library = List.copyOf(nextLibrary);
        saveGlobal(next);
        global = next;
        return true;
    }

    /**
     * 包内凭据解析：只有 {@link CredentialMode#INDEPENDENT} 且 key 非空时返回快照；
     * 其他情况明确失败，<b>不会</b>偷偷回退 TLM。
     */
    synchronized BailianVoiceCredentials credentials() {
        if (global.mode != CredentialMode.INDEPENDENT) {
            throw new VoiceException(VoiceException.Code.NO_CREDENTIALS,
                    "independent voice credential is not selected");
        }
        if (global.independentApiKey == null || global.independentApiKey.isBlank()) {
            throw new VoiceException(VoiceException.Code.NO_CREDENTIALS,
                    "independent voice credential key is empty");
        }
        return BailianVoiceCredentials.fromConfiguredKey(global.independentApiKey);
    }

    // ------------------------------------------------------------------
    // 读取
    // ------------------------------------------------------------------

    private static GlobalConfig loadGlobal(Path path) {
        if (!Files.exists(path)) {
            return GlobalConfig.defaults();
        }
        byte[] bytes = readBounded(path, MAX_GLOBAL_FILE_BYTES);
        try {
            JsonElement rootElement = GSON.fromJson(new String(bytes, StandardCharsets.UTF_8),
                    JsonElement.class);
            if (rootElement == null || !rootElement.isJsonObject()) {
                throw corrupt();
            }
            JsonObject root = rootElement.getAsJsonObject();
            requireSchema(root);
            CredentialMode mode;
            try {
                mode = CredentialMode.valueOf(requireString(root, "credentialMode"));
            } catch (IllegalArgumentException exception) {
                throw corrupt();
            }
            String independentApiKey = optionalString(root, "independentApiKey", "");
            if (independentApiKey.length() > MAX_API_KEY_CHARS) {
                throw corrupt();
            }
            String workspaceId = optionalString(root, "workspaceId", "");
            if (!workspaceId.isEmpty() && !WORKSPACE.matcher(workspaceId).matches()) {
                throw corrupt();
            }
            String defaultVoiceId = optionalString(root, "defaultVoiceId", "");
            if (!defaultVoiceId.isEmpty()) {
                validateLoadedVoice(defaultVoiceId);
            }
            String defaultInstruction = optionalString(root, "defaultInstruction", "");
            try {
                defaultInstruction = VoiceExpression.normalizeInstruction(defaultInstruction);
            } catch (VoiceException exception) {
                throw corrupt();
            }
            List<VoiceEntry> library = parseLibrary(root);
            return new GlobalConfig(mode, independentApiKey, workspaceId,
                    defaultVoiceId, defaultInstruction, library);
        } catch (VoiceException exception) {
            if (exception.code() == VoiceException.Code.VALIDATION) {
                throw corrupt();
            }
            throw exception;
        } catch (JsonParseException | IllegalStateException | UnsupportedOperationException
                 | IllegalArgumentException exception) {
            throw corrupt();
        }
    }

    private static List<VoiceEntry> parseLibrary(JsonObject root) {
        JsonElement element = root.get("library");
        if (element == null || element.isJsonNull()) {
            return List.of();
        }
        if (!element.isJsonArray()) {
            throw corrupt();
        }
        JsonArray array = element.getAsJsonArray();
        if (array.size() > MAX_LIBRARY_ENTRIES) {
            throw corrupt();
        }
        List<VoiceEntry> entries = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (JsonElement item : array) {
            if (item == null || !item.isJsonObject()) {
                throw corrupt();
            }
            JsonObject object = item.getAsJsonObject();
            String voiceId = requireString(object, "voiceId");
            validateLoadedVoice(voiceId);
            String targetModel = requireString(object, "targetModel");
            if (targetModel.isEmpty() || targetModel.length() > MAX_TARGET_MODEL_CHARS) {
                throw corrupt();
            }
            String prefix = requireString(object, "prefix");
            if (!PREFIX.matcher(prefix).matches()) {
                throw corrupt();
            }
            VoiceKind kind;
            try {
                kind = VoiceKind.valueOf(requireString(object, "kind"));
            } catch (IllegalArgumentException exception) {
                throw corrupt();
            }
            JsonElement createdAtElement = object.get("createdAt");
            if (createdAtElement == null || createdAtElement.isJsonNull()
                    || !createdAtElement.isJsonPrimitive()
                    || !createdAtElement.getAsJsonPrimitive().isNumber()) {
                throw corrupt();
            }
            long createdAt = createdAtElement.getAsLong();
            if (createdAt < 0L || !seen.add(voiceId)) {
                throw corrupt();
            }
            entries.add(new VoiceEntry(voiceId, targetModel, prefix, kind, createdAt));
        }
        return List.copyOf(entries);
    }

    private static LoadedSelections loadSelections(Path path) {
        if (!Files.exists(path)) {
            return new LoadedSelections(new LinkedHashMap<>(), new LinkedHashMap<>());
        }
        byte[] bytes = readBounded(path, MAX_SELECTIONS_FILE_BYTES);
        try {
            JsonElement rootElement = GSON.fromJson(new String(bytes, StandardCharsets.UTF_8),
                    JsonElement.class);
            if (rootElement == null || !rootElement.isJsonObject()) {
                throw corrupt();
            }
            JsonObject root = rootElement.getAsJsonObject();
            requireSchema(root);
            Map<SelectionKey, String> voices = parseVoiceSelections(root);
            Map<SelectionKey, String> instructions = parseInstructionSelections(root);
            return new LoadedSelections(voices, instructions);
        } catch (VoiceException exception) {
            if (exception.code() == VoiceException.Code.VALIDATION) {
                throw corrupt();
            }
            throw exception;
        } catch (JsonParseException | IllegalStateException | UnsupportedOperationException
                 | IllegalArgumentException exception) {
            throw corrupt();
        }
    }

    private static Map<SelectionKey, String> parseVoiceSelections(JsonObject root) {
        JsonElement element = root.get("selections");
        if (element == null || element.isJsonNull()) {
            return new LinkedHashMap<>();
        }
        if (!element.isJsonArray()) {
            throw corrupt();
        }
        JsonArray array = element.getAsJsonArray();
        if (array.size() > MAX_SELECTIONS) {
            throw corrupt();
        }
        Map<SelectionKey, String> out = new LinkedHashMap<>();
        for (JsonElement item : array) {
            if (item == null || !item.isJsonObject()) {
                throw corrupt();
            }
            JsonObject object = item.getAsJsonObject();
            String owner = requireString(object, "ownerUuid");
            String maid = requireString(object, "maidStableId");
            String voice = requireString(object, "voiceId");
            SelectionKey key;
            try {
                key = new SelectionKey(normalizeOwner(owner), normalizeMaid(maid));
                normalizeVoice(voice);
            } catch (VoiceException exception) {
                throw corrupt();
            }
            if (out.put(key, voice) != null) {
                throw corrupt();
            }
        }
        return out;
    }

    private static Map<SelectionKey, String> parseInstructionSelections(JsonObject root) {
        JsonElement element = root.get("instructionSelections");
        if (element == null || element.isJsonNull()) {
            return new LinkedHashMap<>();
        }
        if (!element.isJsonArray()) {
            throw corrupt();
        }
        JsonArray array = element.getAsJsonArray();
        if (array.size() > MAX_SELECTIONS) {
            throw corrupt();
        }
        Map<SelectionKey, String> out = new LinkedHashMap<>();
        for (JsonElement item : array) {
            if (item == null || !item.isJsonObject()) {
                throw corrupt();
            }
            JsonObject object = item.getAsJsonObject();
            String owner = requireString(object, "ownerUuid");
            String maid = requireString(object, "maidStableId");
            String instruction = requireString(object, "instruction");
            SelectionKey key;
            String normalized;
            try {
                key = new SelectionKey(normalizeOwner(owner), normalizeMaid(maid));
                normalized = VoiceExpression.normalizeInstruction(instruction);
            } catch (VoiceException exception) {
                throw corrupt();
            }
            if (normalized.isEmpty() || out.put(key, normalized) != null) {
                throw corrupt();
            }
        }
        return out;
    }

    private static byte[] readBounded(Path path, int maxBytes) {
        try {
            if (!Files.isRegularFile(path)) {
                throw corrupt();
            }
            long size = Files.size(path);
            if (size < 0L || size > maxBytes) {
                throw corrupt();
            }
            byte[] bytes = Files.readAllBytes(path);
            if (bytes.length > maxBytes) {
                throw corrupt();
            }
            return bytes;
        } catch (IOException exception) {
            throw new VoiceException(VoiceException.Code.IO,
                    "cannot read voice settings file");
        }
    }

    private static void requireSchema(JsonObject root) {
        JsonElement schema = root.get("schema");
        if (schema == null || schema.isJsonNull() || !schema.isJsonPrimitive()
                || !schema.getAsJsonPrimitive().isNumber() || schema.getAsInt() != SCHEMA) {
            throw corrupt();
        }
    }

    private static String requireString(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isString()) {
            throw corrupt();
        }
        return element.getAsString();
    }

    private static String optionalString(JsonObject object, String name, String defaultValue) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull()) {
            return defaultValue;
        }
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            throw corrupt();
        }
        return element.getAsString();
    }

    // ------------------------------------------------------------------
    // 写入
    // ------------------------------------------------------------------

    private void saveGlobal(GlobalConfig config) {
        JsonObject root = new JsonObject();
        root.addProperty("schema", SCHEMA);
        root.addProperty("credentialMode", config.mode.name());
        root.addProperty("independentApiKey", config.independentApiKey);
        root.addProperty("workspaceId", config.workspaceId);
        root.addProperty("defaultVoiceId", config.defaultVoiceId);
        root.addProperty("defaultInstruction", config.defaultInstruction);
        JsonArray library = new JsonArray();
        for (VoiceEntry entry : config.library) {
            JsonObject object = new JsonObject();
            object.addProperty("voiceId", entry.voiceId());
            object.addProperty("targetModel", entry.targetModel());
            object.addProperty("prefix", entry.prefix());
            object.addProperty("kind", entry.kind().name());
            object.addProperty("createdAt", entry.createdAtEpochMillis());
            library.add(object);
        }
        root.add("library", library);
        writeAtomic(globalConfigPath, GSON.toJson(root), MAX_GLOBAL_FILE_BYTES);
    }

    private void saveSelections(Map<SelectionKey, String> voices,
                                Map<SelectionKey, String> instructions) {
        JsonObject root = new JsonObject();
        root.addProperty("schema", SCHEMA);
        JsonArray array = new JsonArray();
        List<Map.Entry<SelectionKey, String>> ordered = new ArrayList<>(voices.entrySet());
        ordered.sort(Comparator
                .comparing((Map.Entry<SelectionKey, String> e) -> e.getKey().ownerUuid())
                .thenComparing(e -> e.getKey().maidStableId()));
        for (Map.Entry<SelectionKey, String> entry : ordered) {
            JsonObject object = new JsonObject();
            object.addProperty("ownerUuid", entry.getKey().ownerUuid());
            object.addProperty("maidStableId", entry.getKey().maidStableId());
            object.addProperty("voiceId", entry.getValue());
            array.add(object);
        }
        root.add("selections", array);

        JsonArray instructionArray = new JsonArray();
        List<Map.Entry<SelectionKey, String>> orderedInstructions =
                new ArrayList<>(instructions.entrySet());
        orderedInstructions.sort(Comparator
                .comparing((Map.Entry<SelectionKey, String> e) -> e.getKey().ownerUuid())
                .thenComparing(e -> e.getKey().maidStableId()));
        for (Map.Entry<SelectionKey, String> entry : orderedInstructions) {
            JsonObject object = new JsonObject();
            object.addProperty("ownerUuid", entry.getKey().ownerUuid());
            object.addProperty("maidStableId", entry.getKey().maidStableId());
            object.addProperty("instruction", entry.getValue());
            instructionArray.add(object);
        }
        root.add("instructionSelections", instructionArray);

        String content = GSON.toJson(root);
        if (content.getBytes(StandardCharsets.UTF_8).length > MAX_SELECTIONS_FILE_BYTES) {
            throw new VoiceException(VoiceException.Code.IO,
                    "voice settings selection file would exceed its size limit");
        }
        writeAtomic(selectionsPath, content, MAX_SELECTIONS_FILE_BYTES);
    }

    private static void writeAtomic(Path path, String content, int maxBytes) {
        if (content.getBytes(StandardCharsets.UTF_8).length > maxBytes) {
            throw new VoiceException(VoiceException.Code.IO,
                    "voice settings file would exceed its size limit");
        }
        Path parent = path.getParent();
        Path temp = null;
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
            String prefix = path.getFileName().toString() + ".tmp-";
            temp = parent == null
                    ? Files.createTempFile(prefix, ".tmp")
                    : Files.createTempFile(parent, prefix, ".tmp");
            Files.writeString(temp, content, StandardCharsets.UTF_8,
                    StandardOpenOption.TRUNCATE_EXISTING);
            try {
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            }
            temp = null;
        } catch (IOException exception) {
            throw new VoiceException(VoiceException.Code.IO,
                    "cannot save voice settings file");
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // 清理临时文件失败不改变“写入未成功”的事实。
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // 校验与内部类型
    // ------------------------------------------------------------------

    private static void validateLoadedVoice(String voiceId) {
        try {
            VoiceIds.validate(voiceId);
        } catch (VoiceException exception) {
            throw corrupt();
        }
    }

    private static void normalizeVoice(String voiceId) {
        VoiceIds.validate(voiceId == null ? null : voiceId.trim());
    }

    private static String normalizeOwner(String ownerUuid) {
        if (ownerUuid == null) {
            throw validation("owner UUID must not be null");
        }
        String trimmed = ownerUuid.trim();
        if (!OWNER_UUID.matcher(trimmed).matches()) {
            throw validation("owner UUID is invalid");
        }
        try {
            return UUID.fromString(trimmed).toString();
        } catch (IllegalArgumentException exception) {
            throw validation("owner UUID is invalid");
        }
    }

    private static String normalizeMaid(String maidStableId) {
        if (maidStableId == null) {
            throw validation("maid stable id must not be null");
        }
        String trimmed = maidStableId.trim();
        if (!MAID_ID.matcher(trimmed).matches()) {
            throw validation("maid stable id is invalid");
        }
        return trimmed;
    }

    private static VoiceException corrupt() {
        return new VoiceException(VoiceException.Code.CORRUPT,
                "voice settings file is corrupt or unsupported");
    }

    private static VoiceException validation(String message) {
        return new VoiceException(VoiceException.Code.VALIDATION, message);
    }

    public enum CredentialMode {
        LEGACY_ALIYUN,
        INDEPENDENT
    }

    public enum VoiceKind {
        DESIGNED,
        CLONED
    }

    /** 不含 key 的创建音色元数据。 */
    public record VoiceEntry(String voiceId, String targetModel, String prefix,
                             VoiceKind kind, long createdAtEpochMillis) {
        public VoiceEntry {
            Objects.requireNonNull(voiceId, "voiceId");
            Objects.requireNonNull(targetModel, "targetModel");
            Objects.requireNonNull(prefix, "prefix");
            Objects.requireNonNull(kind, "kind");
        }
    }

    /** 对外安全快照：没有 apiKey 字段，也没有可打印 key 的私有配置。 */
    public record Snapshot(CredentialMode mode, boolean hasIndependentKey,
                           String workspaceId, String defaultVoiceId,
                           String defaultInstruction, List<VoiceEntry> library) {
        public Snapshot {
            Objects.requireNonNull(mode, "mode");
            Objects.requireNonNull(workspaceId, "workspaceId");
            Objects.requireNonNull(defaultVoiceId, "defaultVoiceId");
            Objects.requireNonNull(defaultInstruction, "defaultInstruction");
            library = List.copyOf(library);
        }

        /** 兼容旧调用：未携带默认指令时为空串。 */
        public Snapshot(CredentialMode mode, boolean hasIndependentKey,
                        String workspaceId, String defaultVoiceId,
                        List<VoiceEntry> library) {
            this(mode, hasIndependentKey, workspaceId, defaultVoiceId, "", library);
        }
    }

    private record LoadedSelections(Map<SelectionKey, String> voices,
                                    Map<SelectionKey, String> instructions) {
    }

    private record SelectionKey(String ownerUuid, String maidStableId) {
    }

    private static final class GlobalConfig {
        private CredentialMode mode;
        private String independentApiKey;
        private String workspaceId;
        private String defaultVoiceId;
        private String defaultInstruction;
        private List<VoiceEntry> library;

        private GlobalConfig(CredentialMode mode, String independentApiKey, String workspaceId,
                             String defaultVoiceId, String defaultInstruction,
                             List<VoiceEntry> library) {
            this.mode = mode;
            this.independentApiKey = independentApiKey;
            this.workspaceId = workspaceId;
            this.defaultVoiceId = defaultVoiceId;
            this.defaultInstruction = defaultInstruction;
            this.library = library;
        }

        private static GlobalConfig defaults() {
            return new GlobalConfig(CredentialMode.LEGACY_ALIYUN, "", "", "", "",
                    List.of());
        }

        private GlobalConfig copy() {
            return new GlobalConfig(mode, independentApiKey, workspaceId,
                    defaultVoiceId, defaultInstruction, library);
        }
    }
}
