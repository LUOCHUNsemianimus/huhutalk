package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 一个目标生命周期内的稳定编号绑定。
 *
 * <p>编号只为已经由真实视线确认过的对象签发：自放/已见的合成台和资源记忆里的原木、
 * 石头、铁矿、熔炉。号码按首次识别顺序递增，之后即使同轮观察被裁剪、候选顺序改变，
 * 同一真实坐标和用途仍保持原号码。对象被可见替换后旧号码只标记 {@code expired}，
 * 不会回收给另一棵树；解析编号时也绝不退化成“选最近的同类对象”。</p>
 *
 * <p>绑定同时保存女仆 UUID、目标 ID 和维度；任一变化都开始一份新注册表。这里只做纯
 * 状态判定，不导航、不写世界；实际执行仍由既有服务端校验入口负责。</p>
 */
final class AgentKnownTargetReference {

    static final int MAX_BINDINGS = 24;
    /** 已发布编号的用途；类型与编号共同确定对象，解析时必须同时匹配。 */
    static final String PURPOSE_WORKSTATION = "craft";
    static final String PURPOSE_LOG = "gather_log";
    static final String PURPOSE_STONE = "gather_stone";
    static final String PURPOSE_IRON = "mine";
    static final String PURPOSE_FURNACE = "smelt";

    /**
     * 模型协议里可用的编号对象类型。{@code kind} 与 {@code number} 共同确定对象，
     * 服务端据此选择用途；发布到观察里的 binding.kind 与 kind 同名，避免两套叫法。
     */
    enum ModelKind {
        WORKSTATION("workstation", PURPOSE_WORKSTATION,
                AgentReachInteract.Interaction.CRAFT),
        OAK("oak", PURPOSE_LOG, AgentReachInteract.Interaction.GATHER_LOG);

        private final String id;
        private final String purpose;
        private final AgentReachInteract.Interaction interaction;

        ModelKind(String id, String purpose, AgentReachInteract.Interaction interaction) {
            this.id = id;
            this.purpose = purpose;
            this.interaction = interaction;
        }

        String id() {
            return id;
        }

        String purpose() {
            return purpose;
        }

        AgentReachInteract.Interaction interaction() {
            return interaction;
        }

        static ModelKind fromId(String id) {
            if (id == null) {
                return null;
            }
            for (ModelKind kind : values()) {
                if (kind.id.equals(id)) {
                    return kind;
                }
            }
            return null;
        }
    }

    private AgentKnownTargetReference() {
    }

    /** 当前观察里可作为编号候选的真实对象。 */
    record Candidate(String kind, String id, String purpose, BlockPos position) {
        Candidate {
            position = position == null ? null : position.immutable();
        }
    }

    /** 一个已签发的号码；{@code expired} 的号码仍保留占位，避免被静默复用。 */
    record Binding(int number, String kind, String id, String purpose, BlockPos position,
                   boolean expired) {
        Binding {
            position = position.immutable();
        }

        Binding expire() {
            return expired ? this : new Binding(number, kind, id, purpose, position, true);
        }

        String toJson() {
            return "{\"number\":" + number + ",\"kind\":\"" + AgentGoalJson.escape(kind)
                    + "\",\"id\":\"" + AgentGoalJson.escape(id)
                    + "\",\"purpose\":\"" + AgentGoalJson.escape(purpose)
                    + "\",\"x\":" + position.getX() + ",\"y\":" + position.getY()
                    + ",\"z\":" + position.getZ()
                    + ",\"status\":\"" + (expired ? "expired" : "known") + "\"}";
        }
    }

    /** 解析结果；失败原因稳定，调用方不需要也不允许自行猜测替代对象。 */
    record Resolution(Binding binding, String failure) {
        static Resolution ok(Binding binding) {
            return new Resolution(binding, "");
        }

        static Resolution fail(String failure) {
            return new Resolution(null, failure);
        }

        boolean ok() {
            return binding != null;
        }
    }

    static final class Registry {
        private final UUID maidId;
        private final String goalId;
        private final String dimension;
        /** 每种类型独立递增，工作台#1 与原木#1 可同时存在；(类型, 编号) 共同确定对象。 */
        private final Map<String, Integer> nextByKind;
        private final List<Binding> bindings;

        private Registry(UUID maidId, String goalId, String dimension,
                         Map<String, Integer> nextByKind, List<Binding> bindings) {
            this.maidId = maidId;
            this.goalId = goalId;
            this.dimension = dimension;
            this.nextByKind = Map.copyOf(nextByKind);
            this.bindings = List.copyOf(bindings);
        }

        static Registry empty(UUID maidId, String goalId, String dimension) {
            return new Registry(maidId, goalId, dimension, Map.of(), List.of());
        }

        boolean matches(UUID expectedMaid, String expectedGoal, String expectedDimension) {
            return maidId != null && maidId.equals(expectedMaid)
                    && goalId != null && goalId.equals(expectedGoal)
                    && dimension != null && dimension.equals(expectedDimension);
        }

        String goalId() {
            return goalId;
        }

        UUID maidId() {
            return maidId;
        }

        String dimension() {
            return dimension;
        }

        List<Binding> published() {
            return bindings;
        }

        /**
         * 合并本轮真正识别出的对象。键是坐标加用途，不是列表下标；已有绑定只有在
         * 坐标和方块 ID 都相同时才保持号码，否则旧号码过期并为新对象发新号。
         */
        Registry observe(List<Candidate> candidates) {
            return observe(candidates, null, null);
        }

        /**
         * 合并本轮真正识别出的对象。{@code level/eye} 存在时，同坐标的旧号过期后只有
         * 当前真实目击到该方块本身才发新号，避免历史记忆反复发号填满表；表满时优先
         * 淘汰过期占位，保留仍在使用的实际工作台与原木。
         */
        Registry observe(List<Candidate> candidates, ServerLevel level, Vec3 eye) {
            if (candidates == null || candidates.isEmpty()) {
                return this;
            }
            Map<String, Candidate> unique = new LinkedHashMap<>();
            for (Candidate candidate : candidates) {
                if (candidate == null || candidate.position() == null || candidate.kind() == null
                        || candidate.id() == null || candidate.purpose() == null) {
                    continue;
                }
                unique.putIfAbsent(candidate.position().asLong() + ":" + candidate.purpose(), candidate);
            }
            List<Binding> merged = new ArrayList<>(bindings);
            Map<String, Integer> next = new LinkedHashMap<>(nextByKind);
            for (Candidate candidate : unique.values()) {
                Binding existing = find(merged, candidate.position(), candidate.purpose());
                boolean fresh = level != null && eye != null && visibleAs(level, eye, candidate);
                if (existing == null) {
                    if (level != null && hasExpiredAt(merged, candidate.position(), candidate.purpose())
                            && !fresh) {
                        continue;
                    }
                    if (merged.size() >= MAX_BINDINGS && !evictExpired(merged)) {
                        continue;
                    }
                    int number = next.getOrDefault(candidate.kind(), 1);
                    merged.add(new Binding(number, candidate.kind(), candidate.id(),
                            candidate.purpose(), candidate.position(), false));
                    next.put(candidate.kind(), number + 1);
                    continue;
                }
                int index = merged.indexOf(existing);
                if (existing.id().equals(candidate.id())) {
                    // 同一坐标同一方块再次被识别：号码不变。
                    merged.set(index, new Binding(existing.number(), candidate.kind(),
                            candidate.id(), candidate.purpose(), candidate.position(), false));
                } else {
                    // 同坐标换了对象：旧号码保留为过期占位，新对象另发号码。
                    merged.set(index, existing.expire());
                    if ((level != null && !fresh) || (merged.size() >= MAX_BINDINGS && !evictExpired(merged))) {
                        continue;
                    }
                    int number = next.getOrDefault(candidate.kind(), 1);
                    merged.add(new Binding(number, candidate.kind(), candidate.id(),
                            candidate.purpose(), candidate.position(), false));
                    next.put(candidate.kind(), number + 1);
                }
            }
            return new Registry(maidId, goalId, dimension, next, merged);
        }

        private static boolean hasExpiredAt(List<Binding> bindings, BlockPos position, String purpose) {
            for (Binding binding : bindings) {
                if (binding.expired() && binding.position().equals(position)
                        && binding.purpose().equals(purpose)) {
                    return true;
                }
            }
            return false;
        }

        private static boolean evictExpired(List<Binding> bindings) {
            for (int index = 0; index < bindings.size(); index++) {
                if (bindings.get(index).expired()) {
                    bindings.remove(index);
                    return true;
                }
            }
            return false;
        }

        /** 当前真实视线里该坐标仍是候选的同一方块；只有这样才能为旧坐标重新发号。 */
        private static boolean visibleAs(ServerLevel level, Vec3 eye, Candidate candidate) {
            if (!AgentOreObservation.isVisibleResource(level, eye, candidate.position())
                    && !AgentOreObservation.isVisibleTarget(level, eye, candidate.position())) {
                return false;
            }
            LevelChunk chunk = loadedChunk(level, candidate.position());
            if (chunk == null) {
                return false;
            }
            String observed = BuiltInRegistries.BLOCK.getKey(
                    chunk.getBlockState(candidate.position()).getBlock()).toString();
            return candidate.id().equals(observed);
        }

        /** 只有加载且有真实视线的坐标才能判定对象已被替换。 */
        Registry expireVisible(ServerLevel level, Vec3 eye) {
            if (level == null || eye == null || bindings.isEmpty()) {
                return this;
            }
            List<Binding> merged = new ArrayList<>(bindings.size());
            boolean changed = false;
            for (Binding binding : bindings) {
                if (binding.expired()) {
                    merged.add(binding);
                    continue;
                }
                LevelChunk chunk = loadedChunk(level, binding.position());
                if (chunk == null) {
                    merged.add(binding);
                    continue;
                }
                boolean visible = AgentOreObservation.isVisibleResource(level, eye, binding.position())
                        || AgentOreObservation.isVisibleTarget(level, eye, binding.position());
                if (!visible) {
                    merged.add(binding);
                    continue;
                }
                BlockState state = chunk.getBlockState(binding.position());
                String observed = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                if (state.isAir() || !observed.equals(binding.id())) {
                    merged.add(binding.expire());
                    changed = true;
                } else {
                    merged.add(binding);
                }
            }
            return changed ? new Registry(maidId, goalId, dimension, nextByKind, merged) : this;
        }

        /**
         * 解析并检查用途；类型与编号共同确定对象。未知、过期、类型不符都返回稳定失败，
         * 不猜测最近对象。编号按类型独立，因此必须先按用途定位再判过期。
         */
        Resolution resolve(Integer number, String purpose) {
            if (number == null || number <= 0) {
                return Resolution.fail("target_number_required");
            }
            Binding binding = byNumberAndPurpose(number, purpose);
            if (binding == null) {
                return byNumber(number) != null
                        ? Resolution.fail("target_number_type_mismatch")
                        : Resolution.fail("unknown_target_number");
            }
            if (binding.expired()) {
                return Resolution.fail("target_number_expired");
            }
            return Resolution.ok(binding);
        }

        Binding byNumber(int number) {
            for (Binding binding : bindings) {
                if (binding.number() == number) {
                    return binding;
                }
            }
            return null;
        }

        private Binding byNumberAndPurpose(int number, String purpose) {
            for (Binding binding : bindings) {
                if (binding.number() == number
                        && (purpose == null || purpose.equals(binding.purpose()))) {
                    return binding;
                }
            }
            return null;
        }

        Binding bindingAt(BlockPos position, String purpose) {
            return find(bindings, position, purpose);
        }

        private static Binding find(List<Binding> bindings, BlockPos position, String purpose) {
            for (Binding binding : bindings) {
                // 过期号只作占位，绝不再匹配任何对象；同一坐标换上旧方块也必须发新号。
                if (!binding.expired() && binding.position().equals(position)
                        && binding.purpose().equals(purpose)) {
                    return binding;
                }
            }
            return null;
        }

        String toJson() {
            StringBuilder json = new StringBuilder(256);
            json.append('[');
            for (int index = 0; index < bindings.size(); index++) {
                if (index > 0) {
                    json.append(',');
                }
                json.append(bindings.get(index).toJson());
            }
            return json.append(']').toString();
        }
    }

    private static LevelChunk loadedChunk(ServerLevel level, BlockPos position) {
        if (position == null || !level.isInWorldBounds(position)) {
            return null;
        }
        return level.getChunkSource().getChunkNow(position.getX() >> 4, position.getZ() >> 4);
    }

    /**
     * 从既有事实来源生成候选：已见/自放工作台与资源记忆。没有新扫描，也不把模型
     * 提供的坐标当作已知对象。
     */
    static List<Candidate> candidates(BlockPos rememberedTable, AgentResourceMemory.State memory) {
        List<Candidate> candidates = new ArrayList<>();
        if (rememberedTable != null) {
            candidates.add(new Candidate("workstation", "minecraft:crafting_table", PURPOSE_WORKSTATION,
                    rememberedTable));
        }
        if (memory != null) {
            for (AgentResourceMemory.Resource resource : memory.resources()) {
                if (resource == null || resource.position() == null || resource.id() == null) {
                    continue;
                }
                Candidate candidate = switch (resource.kind()) {
                    case "log" -> new Candidate("oak", resource.id(), PURPOSE_LOG, resource.position());
                    case "stone" -> new Candidate("stone", resource.id(), PURPOSE_STONE, resource.position());
                    case "iron" -> new Candidate("iron_ore", resource.id(), PURPOSE_IRON, resource.position());
                    case "station" -> station(resource);
                    default -> null;
                };
                if (candidate != null) {
                    candidates.add(candidate);
                }
            }
        }
        return candidates;
    }

    private static Candidate station(AgentResourceMemory.Resource resource) {
        if (Blocks.FURNACE.defaultBlockState().getBlock()
                == BuiltInRegistries.BLOCK.get(net.minecraft.resources.ResourceLocation.parse(resource.id()))) {
            return new Candidate("furnace", resource.id(), PURPOSE_FURNACE, resource.position());
        }
        if (Blocks.CRAFTING_TABLE.defaultBlockState().getBlock()
                == BuiltInRegistries.BLOCK.get(net.minecraft.resources.ResourceLocation.parse(resource.id()))) {
            return new Candidate("workstation", resource.id(), PURPOSE_WORKSTATION, resource.position());
        }
        return null;
    }
}
