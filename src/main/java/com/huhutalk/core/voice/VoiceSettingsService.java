package com.huhutalk.core.voice;

import com.github.tartaricacid.touhoulittlemaid.util.GameModeUtil;
import com.huhutalk.core.archive.ArchiveAccess;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.fml.loading.FMLPaths;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 语音平台设置的服务端入口：按 server 实例隔离状态，负责权限、路径、凭据来源
 * 和共享 {@link QwenTtsClient} 缓存。
 *
 * <p>所有方法都应在服务端主线程调用。全局文件在 {@code config/huhutalk-voice.json}，
 * 世界选择文件在当前存档 {@code data/huhutalk_voice_settings.json}。对外快照与
 * 选定结果都不含 key。</p>
 */
public final class VoiceSettingsService {

    public static final String GLOBAL_FILE_NAME = "huhutalk-voice.json";
    public static final String SELECTIONS_FILE_NAME = "huhutalk_voice_settings.json";

    private static final Map<MinecraftServer, State> STATES = new HashMap<>();

    private VoiceSettingsService() {
    }

    /** 共享 client；workspace 变化时重建，进行中的请求保留旧快照。 */
    public static QwenTtsClient client(MinecraftServer server) {
        return stateFor(server).client();
    }

    /**
     * 当前凭据快照：LEGACY 明确读取 TLM；INDEPENDENT 只读本模组配置，空 key 直接
     * 抛出 {@link VoiceException.Code#NO_CREDENTIALS}，不回退 TLM。
     */
    public static BailianVoiceCredentials credentials(MinecraftServer server) {
        return stateFor(server).credentials();
    }

    /**
     * Resolves the current platform key for authorized server-side group voice slots.
     * Returns null when credentials are unavailable.
     */
    public static String inheritedPlatformKey(MinecraftServer server) {
        try {
            BailianVoiceCredentials snapshot = credentials(server);
            return snapshot.configured() ? snapshot.secretKey() : null;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    /** Reads the current world's selection for use by independently authorized synthesis. */
    public static String worldVoiceSelection(MinecraftServer server, UUID ownerUuid, String maidStableId) {
        Path path = server.getWorldPath(LevelResource.ROOT).resolve("data").resolve(SELECTIONS_FILE_NAME);
        return VoiceSettingsStore.selectionOnly(path, ownerUuid.toString(), maidStableId);
    }

    /** 本次合成采用的音色：个人覆盖 &gt; 全局默认 &gt; 平台出厂默认。 */
    public static String resolveVoiceId(MinecraftServer server, UUID ownerUuid, String maidStableId) {
        if (ownerUuid == null) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "owner UUID must not be null");
        }
        return stateFor(server).store.resolveVoice(ownerUuid.toString(), maidStableId);
    }

    /**
     * 本次合成采用的风格指令：个人女仆覆盖 &gt; 全局默认 &gt; 空串。
     * {@code maidStableId} 为 null 时只读全局默认（平台级试听）。
     */
    public static String resolveInstruction(MinecraftServer server, UUID ownerUuid,
                                           String maidStableId) {
        if (ownerUuid == null) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "owner UUID must not be null");
        }
        return stateFor(server).store.resolveInstruction(ownerUuid.toString(), maidStableId);
    }

    /**
     * 非敏感设置快照。只包含当前玩家有权看到的 maid 覆盖；权限字段供下一张 UI 卡
     * 展示，不包含 independentApiKey。
     */
    public static Snapshot snapshot(ServerPlayer player, String maidStableId) {
        Objects.requireNonNull(player, "player");
        MinecraftServer server = player.getServer();
        if (server == null) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "player is not attached to a server");
        }
        State state = stateFor(server);
        VoiceSettingsStore.Snapshot settings = state.store.snapshot();
        boolean canEditPlatform = canEditPlatform(player);
        boolean canEditMaid = mayRead(server, player, maidStableId);
        String maidVoice = "";
        String effectiveVoice = settings.defaultVoiceId();
        String maidInstruction = "";
        String effectiveInstruction = settings.defaultInstruction();
        if (canEditMaid) {
            String owner = player.getUUID().toString();
            maidVoice = state.store.maidVoice(owner, maidStableId);
            effectiveVoice = state.store.resolveVoice(owner, maidStableId);
            maidInstruction = state.store.maidInstruction(owner, maidStableId);
            effectiveInstruction = state.store.resolveInstruction(owner, maidStableId);
        }
        return new Snapshot(settings, maidVoice, effectiveVoice, maidInstruction,
                effectiveInstruction, canEditPlatform, canEditMaid);
    }

    /**
     * 平台级修改：凭据模式/独立 key/workspace/全局默认音色。参数 null 表示保留，
     * 空串表示清除（全局默认音色清除后回到平台出厂默认）。
     *
     * @throws VoiceException OWNERSHIP：当前玩家没有平台编辑权限
     */
    public static VoiceSettingsStore.Snapshot editGlobal(ServerPlayer player,
                                                         VoiceSettingsStore.CredentialMode mode,
                                                         String independentApiKey,
                                                         String workspaceId,
                                                         String defaultVoiceId) {
        return editGlobal(player, mode, independentApiKey, workspaceId, defaultVoiceId, null);
    }

    /**
     * 平台级修改，包含默认场景指令。{@code null} 表示保留，空串表示清除。
     */
    public static VoiceSettingsStore.Snapshot editGlobal(ServerPlayer player,
                                                         VoiceSettingsStore.CredentialMode mode,
                                                         String independentApiKey,
                                                         String workspaceId,
                                                         String defaultVoiceId,
                                                         String defaultInstruction) {
        requirePlatformEdit(player);
        return stateFor(player.getServer()).store.editGlobal(
                mode, independentApiKey, workspaceId, defaultVoiceId, defaultInstruction);
    }

    /**
     * 个人覆盖：只允许当前主人设置自己当前拥有的女仆；空白音色 ID 清除覆盖。
     *
     * @throws VoiceException OWNERSHIP：女仆已不属于该玩家或参数无法鉴权
     */
    public static boolean setMaidVoice(ServerPlayer player, String maidStableId, String voiceId) {
        Objects.requireNonNull(player, "player");
        MinecraftServer server = player.getServer();
        if (server == null || !mayRead(server, player, maidStableId)) {
            throw new VoiceException(VoiceException.Code.OWNERSHIP,
                    "player may not edit this maid's voice");
        }
        return stateFor(server).store.setMaidVoice(
                player.getUUID().toString(), maidStableId, voiceId);
    }

    /**
     * 一次原子设置个人音色与风格指令；字段 null 表示保留，空串清除对应覆盖。
     *
     * @throws VoiceException OWNERSHIP：女仆已不属于该玩家或参数无法鉴权
     */
    public static boolean setMaidSettings(ServerPlayer player, String maidStableId,
                                          String voiceId, String instruction) {
        Objects.requireNonNull(player, "player");
        MinecraftServer server = player.getServer();
        if (server == null || !mayRead(server, player, maidStableId)) {
            throw new VoiceException(VoiceException.Code.OWNERSHIP,
                    "player may not edit this maid's voice");
        }
        return stateFor(server).store.setMaidSettings(
                player.getUUID().toString(), maidStableId, voiceId, instruction);
    }

    /**
     * 记录一次创建成功的音色元数据；只有平台编辑权限可写。
     *
     * @throws VoiceException OWNERSHIP：无平台编辑权限
     */
    public static boolean recordCreated(ServerPlayer player, String voiceId, String targetModel,
                                        String prefix, VoiceSettingsStore.VoiceKind kind) {
        requirePlatformEdit(player);
        return stateFor(player.getServer()).store.recordCreated(
                voiceId, targetModel, prefix, kind);
    }

    /**
     * 仅供已通过 {@code canEditSite} 入口鉴权的服务端异步创建完成回调使用：
     * 玩家可能已离线，但云端已扣费并返回合法 id，必须在 server 仍运行时保存
     * metadata。不得作为客户端可直达的入口暴露。
     */
    public static boolean recordCreated(MinecraftServer server, String voiceId,
                                        String targetModel, String prefix,
                                        VoiceSettingsStore.VoiceKind kind) {
        return stateFor(server).store.recordCreated(voiceId, targetModel, prefix, kind);
    }

    /** 停服清理本 server 的 Store 与共享 client 缓存。 */
    public static void onServerStopping(MinecraftServer server) {
        if (server == null) {
            return;
        }
        State removed = STATES.remove(server);
        if (removed != null) {
            removed.clear();
        }
    }

    private static State stateFor(MinecraftServer server) {
        if (server == null) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "server must not be null");
        }
        State state = STATES.get(server);
        if (state == null) {
            state = new State(server);
            STATES.put(server, state);
        }
        return state;
    }

    private static boolean canEditPlatform(ServerPlayer player) {
        try {
            return player != null && GameModeUtil.canEditSite(player);
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private static void requirePlatformEdit(ServerPlayer player) {
        if (!canEditPlatform(player)) {
            throw new VoiceException(VoiceException.Code.OWNERSHIP,
                    "player may not edit voice platform settings");
        }
        if (player.getServer() == null) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "player is not attached to a server");
        }
    }

    private static boolean mayRead(MinecraftServer server, ServerPlayer player,
                                   String maidStableId) {
        if (server == null || player == null || maidStableId == null) {
            return false;
        }
        try {
            return ArchiveAccess.mayRead(server, player, maidStableId);
        } catch (RuntimeException exception) {
            return false;
        }
    }

    /** 不含 key 的对外快照。 */
    public record Snapshot(VoiceSettingsStore.Snapshot settings,
                           String maidVoiceId,
                           String effectiveVoiceId,
                           String maidInstruction,
                           String effectiveInstruction,
                           boolean canEditPlatform,
                           boolean canEditMaid) {
        public Snapshot {
            Objects.requireNonNull(settings, "settings");
            Objects.requireNonNull(maidVoiceId, "maidVoiceId");
            Objects.requireNonNull(effectiveVoiceId, "effectiveVoiceId");
            Objects.requireNonNull(maidInstruction, "maidInstruction");
            Objects.requireNonNull(effectiveInstruction, "effectiveInstruction");
        }

        /** 兼容旧调用/调试构造：两个 instruction 字段为空串。 */
        public Snapshot(VoiceSettingsStore.Snapshot settings,
                        String maidVoiceId,
                        String effectiveVoiceId,
                        boolean canEditPlatform,
                        boolean canEditMaid) {
            this(settings, maidVoiceId, effectiveVoiceId, "", "",
                    canEditPlatform, canEditMaid);
        }
    }

    private static final class State {
        private final MinecraftServer server;
        private final VoiceSettingsStore store;
        private QwenTtsClient client;
        private String clientWorkspace;

        private State(MinecraftServer server) {
            this.server = server;
            Path global = FMLPaths.CONFIGDIR.get().resolve(GLOBAL_FILE_NAME);
            Path selections = server.getWorldPath(LevelResource.ROOT)
                    .resolve("data").resolve(SELECTIONS_FILE_NAME);
            this.store = new VoiceSettingsStore(global, selections);
        }

        private QwenTtsClient client() {
            String workspace = store.workspaceId();
            if (client == null || !workspace.equals(clientWorkspace)) {
                Supplier<BailianVoiceCredentials> supplier = this::credentials;
                client = workspace.isEmpty()
                        ? QwenTtsClient.production(supplier)
                        : QwenTtsClient.productionForWorkspace(workspace, supplier);
                clientWorkspace = workspace;
            }
            return client;
        }

        private BailianVoiceCredentials credentials() {
            if (store.credentialMode() == VoiceSettingsStore.CredentialMode.LEGACY_ALIYUN) {
                return BailianVoiceCredentials.load();
            }
            return store.credentials();
        }

        private void clear() {
            client = null;
            clientWorkspace = null;
        }
    }
}
