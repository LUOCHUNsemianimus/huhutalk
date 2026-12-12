package com.huhutalk.core.voice;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.huhutalk.common.voice.VoiceMessage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * 语音音频的内容寻址存储，与归档 PNG 的 {@code ArchiveAssetStore} <b>完全分离</b>。
 *
 * <h2>磁盘布局（root 由调用方传入，生产下一步建议 world/data/huhutalk_voice）</h2>
 * <pre>
 * &lt;root&gt;/assets/&lt;sha256&gt;.mp3
 * &lt;root&gt;/assets/&lt;sha256&gt;.wav
 * &lt;root&gt;/messages/&lt;ownerUuid&gt;/&lt;maidStableId&gt;/&lt;messageId&gt;.json
 * </pre>
 *
 * <p>音频按 SHA-256 去重；每条消息只保存自己的元数据（含 messageId / owner /
 * maidStableId / 文本 / 时间 / hash / MIME / 编码 / 采样率 / 字节数），不保存云端 URL。
 * 同一 messageId 重复写入同内容为幂等，不产生第二条消息；内容冲突明确拒绝。
 * MP3 走既有 TTS 头校验并只接受非空文本；WAV 走 {@link VoiceAudioInfo} 严格 PCM
 * 校验，允许空文本（原声可能尚未识别出文字）。</p>
 *
 * <h2>安全与有界性</h2>
 * <ul>
 *   <li>owner/maid/messageId 只能是严格格式；路径 normalize 后必须留在 root 内，
 *       并拒绝路径组件中的符号链接（避免逃逸到会话外）。</li>
 *   <li>读取必须同时传 owner + maid + messageId，并核对元数据归属与存储路径。</li>
 *   <li>音频 ≤ {@value #MAX_AUDIO_BYTES} 字节，元数据 ≤ 32KiB；读时重验长度、hash、
 *       codec/MIME/采样率白名单与实际音频格式。</li>
 *   <li>写入使用临时文件 + 原子替换；已存在的同 hash 资产必须字节一致，损坏资产
 *       绝不覆盖。</li>
 *   <li>{@link VoiceAsset#audio()} 返回防御性复制。</li>
 * </ul>
 *
 * <p><b>线程：</b>本类做同步磁盘 I/O，应由调用方在后台线程使用；它不访问 TLM
 * 注册表，也不依赖 Minecraft 类。</p>
 */
public final class VoiceAssetStore {

    private static final Logger LOG = Logger.getLogger("huhutalk.voice");

    public static final int MAX_AUDIO_BYTES = VoiceAudioInfo.MAX_AUDIO_BYTES;
    public static final int MAX_TEXT_CHARS = com.huhutalk.common.voice.VoiceProtocol.MAX_TEXT_CHARS;
    public static final String MIME_TYPE = VoiceAudioInfo.MIME_MP3;
    public static final String CODEC = VoiceAudioInfo.CODEC_MP3;
    public static final int SAMPLE_RATE = 24_000;

    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
    private static final Set<String> WINDOWS_RESERVED_NAMES = Set.of(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9");
    /** 同一 JVM 内所有 store 实例共享的 save 临界区；本阶段吞吐足够，避免无界 lock map。 */
    private static final Object SAVE_LOCK = new Object();
    private static final String ASSET_DIR = "assets";
    private static final String MESSAGE_DIR = "messages";
    private static final int MAX_METADATA_BYTES = 32 * 1024;
    private static final int SCHEMA_VERSION = 1;
    private static final Gson GSON = new Gson();

    private final Path root;
    private final Path assetsDir;
    private final Path messagesDir;

    public VoiceAssetStore(Path root) {
        if (root == null) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "voice asset root must not be null");
        }
        this.root = root.toAbsolutePath().normalize();
        this.assetsDir = this.root.resolve(ASSET_DIR).normalize();
        this.messagesDir = this.root.resolve(MESSAGE_DIR).normalize();
        if (!assetsDir.startsWith(this.root) || !messagesDir.startsWith(this.root)) {
            throw new VoiceException(VoiceException.Code.INVALID_IDENTIFIER,
                    "voice asset directories escape root");
        }
    }

    /**
     * 保存一条语音消息及其 MP3。同 messageId 同内容幂等；内容不同抛
     * {@link VoiceException.Code#CONFLICT}。
     *
     * @param createdAtEpochMillis 创建时间，调用方提供
     * @param mp3Bytes             MP3 字节（会被复制，调用方可立即丢弃）
     * @return 实际落盘的元数据（hash / MIME / 编码 / 采样率 / 字节数由本类填写）
     */
    public VoiceMessage save(String messageId, UUID ownerUuid, String maidStableId,
                             String text, long createdAtEpochMillis, byte[] mp3Bytes) {
        // 同一 JVM 内的多个 store 实例也串行化整段 save：检查 messageId、写资产、
        // 写元数据之间不存在无锁的检查后 REPLACE 窗口。
        synchronized (SAVE_LOCK) {
            return saveLocked(messageId, ownerUuid, maidStableId, text, createdAtEpochMillis, mp3Bytes);
        }
    }

    private VoiceMessage saveLocked(String messageId, UUID ownerUuid, String maidStableId,
                                    String text, long createdAtEpochMillis, byte[] audioBytes) {
        String id = requireMessageId(messageId);
        String owner = requireOwner(ownerUuid);
        String maid = requireMaid(maidStableId);
        if (createdAtEpochMillis < 0L) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "createdAtEpochMillis must not be negative");
        }
        byte[] audio = copyBoundedAudio(audioBytes);
        String codec;
        String mime;
        int sampleRate;
        String safeText;
        if (VoiceAudioInfo.looksLikeWav(audio)) {
            VoiceAudioInfo info = VoiceAudioInfo.parseWav(audio);
            codec = info.codec();
            mime = info.mimeType();
            sampleRate = info.sampleRate();
            safeText = requireOptionalText(text);
        } else {
            // 保持既有 MP3 保存边界：只校验头，不强制完整帧（既有测试使用最小样例）。
            validateStoredMp3(audio);
            codec = CODEC;
            mime = MIME_TYPE;
            sampleRate = SAMPLE_RATE;
            safeText = requireText(text);
        }
        String hash = sha256Hex(audio);
        VoiceMessage incoming = new VoiceMessage(id, ownerUuid, maid, safeText,
                createdAtEpochMillis, hash, mime, codec, sampleRate, audio.length);

        prepareDirectory(root);
        Path messageFile = messageFile(ownerUuid, maid, id);
        prepareDirectory(messageFile.getParent());
        VoiceMessage existing = loadMetadataIfExists(messageFile, ownerUuid, maid, id);
        if (existing != null) {
            if (!sameContent(existing, incoming)) {
                throw new VoiceException(VoiceException.Code.CONFLICT,
                        "messageId already exists with different content: " + id);
            }
            storeAsset(hash, audio, codec);
            return existing;
        }

        storeAsset(hash, audio, codec);
        writeMetadata(messageFile, incoming);
        return incoming;
    }

    /**
     * 按 owner + maid + messageId 读取一条语音消息，并重新校验元数据归属、资产
     * 长度、hash 与 MP3 头。
     *
     * @throws VoiceException NOT_FOUND / OWNERSHIP / CORRUPT / IO
     */
    public VoiceAsset read(UUID ownerUuid, String maidStableId, String messageId) {
        String owner = requireOwner(ownerUuid);
        String maid = requireMaid(maidStableId);
        String id = requireMessageId(messageId);
        Path messageFile = messageFile(ownerUuid, maid, id);
        if (Files.notExists(messageFile)) {
            throw new VoiceException(VoiceException.Code.NOT_FOUND,
                    "voice message does not exist: " + id);
        }
        rejectSymlinkComponents(messageFile);
        requireRealContained(messageFile);
        if (!Files.isRegularFile(messageFile)) {
            throw new VoiceException(VoiceException.Code.CORRUPT,
                    "voice message metadata is not a regular file: " + messageFile);
        }
        VoiceMessage message = readMetadata(messageFile);
        if (!owner.equals(message.ownerUuid().toString())
                || !maid.equals(message.maidStableId())
                || !id.equals(message.messageId())) {
            throw new VoiceException(VoiceException.Code.OWNERSHIP,
                    "voice message metadata does not match requested owner/maid/messageId");
        }
        byte[] audio = readAsset(message);
        return new VoiceAsset(message, audio);
    }

    private byte[] readAsset(VoiceMessage message) {
        String hash = requireHash(message.contentHash(), VoiceException.Code.CORRUPT);
        String codec = requireSupportedCodec(message.codec(), message.mimeType(),
                message.sampleRate(), VoiceException.Code.CORRUPT);
        Path file = assetFile(hash, codec);
        if (Files.notExists(file)) {
            throw new VoiceException(VoiceException.Code.CORRUPT,
                    "audio asset is missing for message: " + message.messageId());
        }
        rejectSymlinkComponents(file);
        requireRealContained(file);
        if (!Files.isRegularFile(file)) {
            throw new VoiceException(VoiceException.Code.CORRUPT,
                    "audio asset is not a regular file: " + file);
        }
        try {
            long size = Files.size(file);
            if (size <= 0L || size > MAX_AUDIO_BYTES || size != message.byteSize()) {
                throw new VoiceException(VoiceException.Code.CORRUPT,
                        "audio asset size does not match metadata: " + size);
            }
            byte[] bytes = Files.readAllBytes(file);
            if (bytes.length != message.byteSize()) {
                throw new VoiceException(VoiceException.Code.CORRUPT,
                        "audio asset changed while reading: " + file);
            }
            if (!sha256Hex(bytes).equals(hash)) {
                throw new VoiceException(VoiceException.Code.CORRUPT,
                        "audio asset hash does not match its name: " + hash);
            }
            validateActualFormat(codec, bytes);
            return bytes;
        } catch (VoiceException exception) {
            throw exception;
        } catch (IOException exception) {
            throw new VoiceException(VoiceException.Code.IO,
                    "cannot read audio asset: " + file, exception);
        }
    }

    private void storeAsset(String hash, byte[] audio, String codec) {
        Path file = assetFile(hash, codec);
        prepareDirectory(assetsDir);
        if (Files.exists(file)) {
            verifyExistingAsset(file, hash, audio, codec);
            return;
        }
        Path temp = null;
        try {
            temp = Files.createTempFile(assetsDir, ".voice-", ".tmp");
            Files.write(temp, audio, StandardOpenOption.TRUNCATE_EXISTING);
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException exception) {
                LOG.log(Level.WARNING, "Atomic voice asset move unsupported; falling back: " + file, exception);
                Files.move(temp, file);
            }
        } catch (FileAlreadyExistsException exception) {
            // 并发写入同一 hash：已有文件必须通过完整校验
            verifyExistingAsset(file, hash, audio, codec);
        } catch (IOException exception) {
            throw new VoiceException(VoiceException.Code.IO,
                    "cannot write audio asset: " + file, exception);
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException exception) {
                    LOG.log(Level.WARNING, "cannot delete voice asset temp file: " + temp, exception);
                }
            }
        }
    }

    private void verifyExistingAsset(Path file, String hash, byte[] incoming, String codec) {
        rejectSymlinkComponents(file);
        requireRealContained(file);
        if (!Files.isRegularFile(file)) {
            throw new VoiceException(VoiceException.Code.CONFLICT,
                    "audio asset path is not a regular file, refusing to overwrite: " + file);
        }
        try {
            long size = Files.size(file);
            if (size <= 0L || size > MAX_AUDIO_BYTES) {
                throw new VoiceException(VoiceException.Code.CONFLICT,
                        "existing audio asset has invalid size, refusing to overwrite: " + file);
            }
            byte[] existing = Files.readAllBytes(file);
            if (!sha256Hex(existing).equals(hash) || !Arrays.equals(existing, incoming)) {
                throw new VoiceException(VoiceException.Code.CONFLICT,
                        "existing audio asset differs from incoming bytes, refusing to overwrite: " + file);
            }
            validateActualFormat(codec, existing);
        } catch (VoiceException exception) {
            throw exception;
        } catch (IOException exception) {
            throw new VoiceException(VoiceException.Code.IO,
                    "cannot verify existing audio asset: " + file, exception);
        }
    }

    private VoiceMessage loadMetadataIfExists(Path file, UUID owner, String maid, String messageId) {
        if (Files.notExists(file)) {
            return null;
        }
        rejectSymlinkComponents(file);
        requireRealContained(file);
        if (!Files.isRegularFile(file)) {
            throw new VoiceException(VoiceException.Code.CORRUPT,
                    "voice message metadata is not a regular file: " + file);
        }
        VoiceMessage existing = readMetadata(file);
        if (!owner.toString().equals(existing.ownerUuid().toString())
                || !maid.equals(existing.maidStableId())
                || !messageId.equals(existing.messageId())) {
            throw new VoiceException(VoiceException.Code.OWNERSHIP,
                    "voice message metadata does not match its storage scope: " + file);
        }
        return existing;
    }

    private VoiceMessage readMetadata(Path file) {
        try {
            long size = Files.size(file);
            if (size <= 0L || size > MAX_METADATA_BYTES) {
                throw new VoiceException(VoiceException.Code.CORRUPT,
                        "voice message metadata has invalid size: " + size);
            }
            String json = Files.readString(file, StandardCharsets.UTF_8);
            if (json.getBytes(StandardCharsets.UTF_8).length > MAX_METADATA_BYTES) {
                throw new VoiceException(VoiceException.Code.CORRUPT,
                        "voice message metadata exceeds " + MAX_METADATA_BYTES + " bytes");
            }
            return parseMetadata(json);
        } catch (VoiceException exception) {
            throw exception;
        } catch (IOException exception) {
            throw new VoiceException(VoiceException.Code.IO,
                    "cannot read voice message metadata: " + file, exception);
        }
    }

    private static VoiceMessage parseMetadata(String json) {
        try {
            JsonElement element = GSON.fromJson(json, JsonElement.class);
            if (element == null || !element.isJsonObject()) {
                throw corrupt("voice message metadata is not a JSON object");
            }
            JsonObject object = element.getAsJsonObject();
            int schema = requireInt(object, "schemaVersion");
            if (schema != SCHEMA_VERSION) {
                throw new VoiceException(VoiceException.Code.UNSUPPORTED_SCHEMA,
                        "unsupported voice metadata schema: " + schema);
            }
            String messageId = requireString(object, "messageId");
            String ownerText = requireString(object, "ownerUuid");
            String maid = requireString(object, "maidStableId");
            String text = requireString(object, "text");
            long createdAt = requireLong(object, "createdAtEpochMillis");
            String hash = requireString(object, "contentHash");
            String mime = requireString(object, "mimeType");
            String codec = requireString(object, "codec");
            int sampleRate = requireInt(object, "sampleRate");
            int byteSize = requireInt(object, "byteSize");

            UUID owner;
            try {
                owner = UUID.fromString(ownerText);
            } catch (IllegalArgumentException exception) {
                throw corrupt("voice metadata ownerUuid is not a UUID");
            }
            if (!owner.toString().equals(ownerText)) {
                throw corrupt("voice metadata ownerUuid is not canonical");
            }
            if (!HASH.matcher(hash).matches()) {
                throw corrupt("voice metadata contentHash is not 64 lowercase hex chars");
            }
            if (!isWindowsSafeName(messageId)) {
                throw corrupt("voice metadata messageId is not a safe identifier");
            }
            if (!isWindowsSafeName(maid)) {
                throw corrupt("voice metadata maidStableId is not a safe identifier");
            }
            if (text.length() > MAX_TEXT_CHARS) {
                throw corrupt("voice metadata text length is invalid");
            }
            requireSupportedCodec(codec, mime, sampleRate, VoiceException.Code.CORRUPT);
            if (!VoiceAudioInfo.CODEC_WAV.equals(codec) && text.isBlank()) {
                throw corrupt("MP3 voice metadata text must not be blank");
            }
            try {
                return new VoiceMessage(messageId, owner, maid, text, createdAt,
                        hash, mime, codec, sampleRate, byteSize);
            } catch (IllegalArgumentException | NullPointerException exception) {
                throw corrupt("voice metadata has invalid field values");
            }
        } catch (VoiceException exception) {
            throw exception;
        } catch (JsonParseException | IllegalStateException exception) {
            throw new VoiceException(VoiceException.Code.CORRUPT,
                    "cannot parse voice message metadata", exception);
        }
    }

    private void writeMetadata(Path file, VoiceMessage message) {
        Path temp = null;
        try {
            JsonObject object = new JsonObject();
            object.addProperty("schemaVersion", SCHEMA_VERSION);
            object.addProperty("messageId", message.messageId());
            object.addProperty("ownerUuid", message.ownerUuid().toString());
            object.addProperty("maidStableId", message.maidStableId());
            object.addProperty("text", message.text());
            object.addProperty("createdAtEpochMillis", message.createdAtEpochMillis());
            object.addProperty("contentHash", message.contentHash());
            object.addProperty("mimeType", message.mimeType());
            object.addProperty("codec", message.codec());
            object.addProperty("sampleRate", message.sampleRate());
            object.addProperty("byteSize", message.byteSize());
            String json = GSON.toJson(object);
            if (json.getBytes(StandardCharsets.UTF_8).length > MAX_METADATA_BYTES) {
                throw new VoiceException(VoiceException.Code.VALIDATION,
                        "voice message metadata exceeds " + MAX_METADATA_BYTES + " bytes");
            }
            temp = Files.createTempFile(file.getParent(), ".voice-meta-", ".tmp");
            Files.writeString(temp, json, StandardCharsets.UTF_8, StandardOpenOption.TRUNCATE_EXISTING);
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException exception) {
                LOG.log(Level.WARNING, "Atomic voice metadata move unsupported; falling back: " + file, exception);
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (VoiceException exception) {
            throw exception;
        } catch (IOException exception) {
            throw new VoiceException(VoiceException.Code.IO,
                    "cannot write voice message metadata: " + file, exception);
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException exception) {
                    LOG.log(Level.WARNING, "cannot delete voice metadata temp file: " + temp, exception);
                }
            }
        }
    }

    private Path messageFile(UUID ownerUuid, String maidStableId, String messageId) {
        String owner = requireOwner(ownerUuid);
        String maid = requireMaid(maidStableId);
        String id = requireMessageId(messageId);
        Path file = messagesDir.resolve(owner).resolve(maid).resolve(id + ".json").normalize();
        if (!file.startsWith(messagesDir)) {
            throw new VoiceException(VoiceException.Code.INVALID_IDENTIFIER,
                    "voice message path escapes messages directory");
        }
        return file;
    }

    private Path assetFile(String hash, String codec) {
        String validated = requireHash(hash, VoiceException.Code.INVALID_IDENTIFIER);
        String extension = VoiceAudioInfo.CODEC_WAV.equals(codec) ? ".wav" : ".mp3";
        Path file = assetsDir.resolve(validated + extension).normalize();
        if (!file.startsWith(assetsDir)) {
            throw new VoiceException(VoiceException.Code.INVALID_IDENTIFIER,
                    "audio asset path escapes assets directory");
        }
        return file;
    }

    /** 创建目录并确保已存在路径中没有符号链接逃逸。 */
    private void prepareDirectory(Path directory) {
        try {
            Path normalized = directory.toAbsolutePath().normalize();
            if (!normalized.startsWith(root)) {
                throw new VoiceException(VoiceException.Code.INVALID_IDENTIFIER,
                        "voice directory escapes root: " + normalized);
            }
            rejectSymlinkComponents(directory);
            Files.createDirectories(directory);
            rejectSymlinkComponents(directory);
            Path realRoot = root.toRealPath();
            Path realDirectory = directory.toRealPath();
            if (!realDirectory.startsWith(realRoot)) {
                throw new VoiceException(VoiceException.Code.INVALID_IDENTIFIER,
                        "voice directory escapes root through symlink: " + directory);
            }
        } catch (VoiceException exception) {
            throw exception;
        } catch (IOException exception) {
            throw new VoiceException(VoiceException.Code.IO,
                    "cannot prepare voice directory: " + directory, exception);
        }
    }

    private void rejectSymlinkComponents(Path target) {
        Path normalized = target.toAbsolutePath().normalize();
        if (!normalized.startsWith(root)) {
            throw new VoiceException(VoiceException.Code.INVALID_IDENTIFIER,
                    "voice path escapes root: " + normalized);
        }
        Path current = root;
        for (Path part : root.relativize(normalized)) {
            current = current.resolve(part);
            if (Files.isSymbolicLink(current)) {
                throw new VoiceException(VoiceException.Code.INVALID_IDENTIFIER,
                        "voice path contains a symbolic link: " + current);
            }
        }
    }

    private void requireRealContained(Path target) {
        try {
            Path realRoot = root.toRealPath();
            Path realTarget = target.toRealPath();
            if (!realTarget.startsWith(realRoot)) {
                throw new VoiceException(VoiceException.Code.INVALID_IDENTIFIER,
                        "voice path escapes root through symlink: " + target);
            }
        } catch (VoiceException exception) {
            throw exception;
        } catch (IOException exception) {
            throw new VoiceException(VoiceException.Code.IO,
                    "cannot resolve voice path: " + target, exception);
        }
    }

    private static byte[] copyBoundedAudio(byte[] audioBytes) {
        if (audioBytes == null) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "audio bytes must not be null");
        }
        if (audioBytes.length == 0) {
            throw new VoiceException(VoiceException.Code.AUDIO_EMPTY, "audio is empty");
        }
        if (audioBytes.length > MAX_AUDIO_BYTES) {
            throw new VoiceException(VoiceException.Code.AUDIO_TOO_LARGE,
                    "audio exceeds " + MAX_AUDIO_BYTES + " bytes");
        }
        return audioBytes.clone();
    }

    /** WAV 原声允许空文本；非空时仍受统一长度上限约束。 */
    private static String requireOptionalText(String text) {
        if (text == null) {
            return "";
        }
        if (text.length() > MAX_TEXT_CHARS) {
            throw new VoiceException(VoiceException.Code.TEXT_TOO_LONG,
                    "voice message text exceeds " + MAX_TEXT_CHARS + " characters");
        }
        return text;
    }

    /**
     * 只接受 MP3 / WAV 两种受控 codec，并要求 MIME 与采样率逐一匹配，避免篡改
     * 元数据把任意扩展名或格式当成可播放音频。
     */
    private static String requireSupportedCodec(String codec, String mime, int sampleRate,
                                                VoiceException.Code failureCode) {
        if (VoiceAudioInfo.CODEC_MP3.equals(codec)) {
            if (MIME_TYPE.equals(mime) && sampleRate == SAMPLE_RATE) {
                return codec;
            }
            throw new VoiceException(failureCode,
                    "MP3 voice metadata MIME/sampleRate is not supported");
        }
        if (VoiceAudioInfo.CODEC_WAV.equals(codec)) {
            if (VoiceAudioInfo.MIME_WAV.equals(mime)
                    && sampleRate == VoiceAudioInfo.WAV_SAMPLE_RATE) {
                return codec;
            }
            throw new VoiceException(failureCode,
                    "WAV voice metadata MIME/sampleRate is not supported");
        }
        throw new VoiceException(failureCode,
                "voice metadata codec is not in the supported whitelist");
    }

    private static void validateActualFormat(String codec, byte[] audio) {
        if (VoiceAudioInfo.CODEC_WAV.equals(codec)) {
            if (!VoiceAudioInfo.looksLikeWav(audio)) {
                throw corrupt("WAV metadata points at bytes that are not a WAV file");
            }
            VoiceAudioInfo.parseWav(audio);
            return;
        }
        if (VoiceAudioInfo.CODEC_MP3.equals(codec)) {
            if (VoiceAudioInfo.looksLikeWav(audio)) {
                throw corrupt("MP3 metadata points at WAV bytes");
            }
            // 保持既有 MP3 头兼容边界；WAV 才要求完整严格解析。
            validateStoredMp3(audio);
            return;
        }
        throw corrupt("voice metadata codec is not in the supported whitelist");
    }

    private static void validateStoredMp3(byte[] audio) {
        if (audio == null || audio.length == 0) {
            throw new VoiceException(VoiceException.Code.AUDIO_EMPTY, "Stored audio is empty");
        }
        if (audio.length > MAX_AUDIO_BYTES) {
            throw new VoiceException(VoiceException.Code.AUDIO_TOO_LARGE, "Stored audio exceeds the byte limit");
        }
        boolean id3 = audio.length >= 3 && audio[0] == 'I' && audio[1] == 'D' && audio[2] == '3';
        boolean frameSync = audio.length >= 4 && (audio[0] & 0xFF) == 0xFF && (audio[1] & 0xE0) == 0xE0;
        if (!id3 && !frameSync) {
            throw new VoiceException(VoiceException.Code.AUDIO_INVALID, "Stored audio is missing an MP3 header");
        }
    }

    private static String requireMessageId(String value) {
        if (value == null) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "messageId must not be null");
        }
        if (!isWindowsSafeName(value)) {
            throw new VoiceException(VoiceException.Code.INVALID_IDENTIFIER,
                    "messageId is not a safe Windows file name: " + value);
        }
        return value;
    }

    private static String requireMaid(String value) {
        if (value == null) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "maidStableId must not be null");
        }
        if (!isWindowsSafeName(value)) {
            throw new VoiceException(VoiceException.Code.INVALID_IDENTIFIER,
                    "maidStableId is not a safe Windows file name: " + value);
        }
        return value;
    }

    /**
     * 同时适用于消息文件名与 maid 目录名：拒绝冒号/ADS、尾点/尾空格、路径分隔符
     * 以及 Windows 保留设备名（含扩展名）。
     */
    private static boolean isWindowsSafeName(String value) {
        if (value == null || value.isEmpty() || value.length() > 128) {
            return false;
        }
        char last = value.charAt(value.length() - 1);
        if (last == '.' || last == ' ') {
            return false;
        }
        if (value.indexOf(':') >= 0) {
            return false;
        }
        if (!SAFE_ID.matcher(value).matches()) {
            return false;
        }
        int dot = value.indexOf('.');
        String base = (dot < 0 ? value : value.substring(0, dot)).toUpperCase(Locale.ROOT);
        return !WINDOWS_RESERVED_NAMES.contains(base);
    }

    private static String requireOwner(UUID ownerUuid) {
        if (ownerUuid == null) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "ownerUuid must not be null");
        }
        return ownerUuid.toString();
    }

    private static String requireText(String text) {
        if (text == null || text.isBlank()) {
            throw new VoiceException(VoiceException.Code.TEXT_EMPTY,
                    "voice message text must not be blank");
        }
        if (text.length() > MAX_TEXT_CHARS) {
            throw new VoiceException(VoiceException.Code.TEXT_TOO_LONG,
                    "voice message text exceeds " + MAX_TEXT_CHARS + " characters");
        }
        return text;
    }

    private static String requireHash(String hash, VoiceException.Code failureCode) {
        if (hash == null || !HASH.matcher(hash).matches()) {
            throw new VoiceException(failureCode,
                    "audio hash must be 64 lowercase hex characters");
        }
        return hash;
    }

    private static boolean sameContent(VoiceMessage first, VoiceMessage second) {
        return first.messageId().equals(second.messageId())
                && first.ownerUuid().equals(second.ownerUuid())
                && first.maidStableId().equals(second.maidStableId())
                && first.text().equals(second.text())
                && first.createdAtEpochMillis() == second.createdAtEpochMillis()
                && first.contentHash().equals(second.contentHash())
                && first.mimeType().equals(second.mimeType())
                && first.codec().equals(second.codec())
                && first.sampleRate() == second.sampleRate()
                && first.byteSize() == second.byteSize();
    }

    private static String requireString(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isString()) {
            throw corrupt("voice metadata field is not a string: " + name);
        }
        return element.getAsString();
    }

    private static int requireInt(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isNumber()) {
            throw corrupt("voice metadata field is not a number: " + name);
        }
        try {
            return element.getAsInt();
        } catch (NumberFormatException exception) {
            throw corrupt("voice metadata field is not an int: " + name);
        }
    }

    private static long requireLong(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isNumber()) {
            throw corrupt("voice metadata field is not a number: " + name);
        }
        try {
            return element.getAsLong();
        } catch (NumberFormatException exception) {
            throw corrupt("voice metadata field is not a long: " + name);
        }
    }

    private static VoiceException corrupt(String message) {
        return new VoiceException(VoiceException.Code.CORRUPT, message);
    }

    static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(bytes);
            StringBuilder builder = new StringBuilder(hash.length * 2);
            for (byte value : hash) {
                builder.append(Character.forDigit((value >>> 4) & 0x0F, 16));
                builder.append(Character.forDigit(value & 0x0F, 16));
            }
            return builder.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new VoiceException(VoiceException.Code.IO,
                    "SHA-256 is not available", exception);
        }
    }

    /** 一条消息 + 其音频字节；{@link #audio()} 为防御性复制。 */
    public static final class VoiceAsset {
        private final VoiceMessage message;
        private final byte[] audio;

        private VoiceAsset(VoiceMessage message, byte[] audio) {
            this.message = Objects.requireNonNull(message, "message");
            this.audio = Objects.requireNonNull(audio, "audio").clone();
        }

        public VoiceMessage message() {
            return message;
        }

        public byte[] audio() {
            return audio.clone();
        }
    }
}
