package com.huhutalk.core.agent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 目标契约与只读验收进度。
 *
 * <p>契约只由玩家原话保守解析：所有要求都必须能被明确识别并带确定数量，否则整条
 * 原话保留为未核验，绝不悄悄只留下已识别子项。数量只来自原话，模型参数不能改写。</p>
 *
 * <p>进度只按物品注册 ID 汇总女仆当前可用背包与装备，并与开始库存对账；初始库存、
 * 动作受理、规划文本和模型主张都不计入。当前 Agent 没有目标物资交付证据来源，因此
 * 生产中已核验交付列表始终为空；这里只定义对账边界，不创建任何转移入口。</p>
 */
public final class AgentGoalProgress {
    static boolean provesProducedIngot(int provenFurnaceOutput, int initialBackpackIngots, int currentBackpackIngots) {
        return provenFurnaceOutput == 1 && currentBackpackIngots > initialBackpackIngots;
    }

    /** 单目标最多冻结的要求数量，避免异常长文本放大状态和输出。 */
    public static final int MAX_REQUIREMENTS = 8;
    /** 单项目标数量上限；超过视为不可靠原话而不是自动截断。 */
    public static final int MAX_REQUIREMENT_COUNT = 4096;
    /** 进度计数的明确范围；观察输出原样展示，避免把玩家/隙间箱误当女仆库存。 */
    public static final String COUNT_SCOPE =
            "maid available backpack plus equipped mainhand/offhand/armor; "
                    + "excludes player inventory, gap storage, world containers and creative items";

    public static final String CONTRACT_VERIFIED = "verified";
    public static final String CONTRACT_UNVERIFIED = "unverified";
    public static final String STAGE_COLLECTING = "collecting";
    /** 库存数量已到、但服务端完成证据尚未冻结时的只读展示阶段。 */
    public static final String STAGE_VERIFYING = "verifying";
    public static final String STAGE_COMPLETED = "completed";
    public static final String STAGE_UNVERIFIED = "unverified";

    private static final String QUANTITY_UNITS = "个块颗份件枚粒根把桶本张";
    private static final String FULL_WIDTH_DIGITS = "０１２３４５６７８９";
    /** 明确的计划动词与礼貌前缀；只作为完整子句的可选开头，不能掩盖残余词。 */
    private static final String VERB_PREFIX =
            "(?:(?:请|麻烦|帮我|帮忙|给我|帮|我|你|需要|想要|想|要|取得|获取|获得|"
                    + "拿到|拿|收集|搜集|采集|准备|凑齐|凑|找|找到|弄到|弄|制作|做))";
    private static final String NUMBER_TOKEN =
            "(\\d{1,4}|[零一二两三四五六七八九十百]+)";

    private static final List<Alias> ALIASES = List.of(
            new Alias("附魔书", AgentBookOrder.ITEM),
            new Alias("铁矿石", "minecraft:iron_ore"),
            new Alias("铁矿", "minecraft:iron_ore"),
            new Alias("铁锭", "minecraft:iron_ingot"),
            new Alias("粗铁", "minecraft:raw_iron"),
            new Alias("小麦", "minecraft:wheat"),
            new Alias("牛奶桶", "minecraft:milk_bucket"),
            new Alias("牛奶", "minecraft:milk_bucket"),
            new Alias("火药", "minecraft:gunpowder")
    );

    private static final String ITEM_ALTERNATION = buildItemAlternation();
    private static final Pattern CLAUSE = Pattern.compile(
            "^(?:" + VERB_PREFIX + ")*(?:"
                    + NUMBER_TOKEN + "(?:[" + QUANTITY_UNITS + "])?(" + ITEM_ALTERNATION + ")"
                    + "|(" + ITEM_ALTERNATION + ")" + NUMBER_TOKEN
                    + "(?:[" + QUANTITY_UNITS + "])?"
                    + ")(?:吧)?$");

    private AgentGoalProgress() {
    }

    /** 一项冻结要求，可附带精确的储存附魔约束。 */
    public record Requirement(String itemId, int count, Map<String, Integer> storedEnchantments) {
        public Requirement(String itemId, int count) {
            this(itemId, count, Map.of());
        }

        public boolean matches(net.minecraft.world.item.ItemStack stack) {
            return AgentBookOrder.matches(stack, itemId, storedEnchantments);
        }

        public Requirement {
            if (itemId == null || itemId.isBlank() || count <= 0 || count > MAX_REQUIREMENT_COUNT) {
                throw new IllegalArgumentException("invalid requirement");
            }
            storedEnchantments = AgentBookOrder.validatedLevels(itemId, storedEnchantments);
        }
    }

    /** 服务端冻结的契约；未核验契约不携带部分要求，避免降低原任务。 */
    public record Contract(String status, String reason, List<Requirement> requirements) {
        public Contract {
            status = status == null || status.isBlank() ? CONTRACT_UNVERIFIED : status;
            reason = reason == null ? "" : reason;
            requirements = requirements == null ? List.of() : List.copyOf(requirements);
            if (!CONTRACT_VERIFIED.equals(status)) {
                requirements = List.of();
            }
        }

        public static Contract verified(List<Requirement> requirements) {
            return new Contract(CONTRACT_VERIFIED, "", requirements);
        }

        public static Contract unverified(String reason) {
            return new Contract(CONTRACT_UNVERIFIED, reason, List.of());
        }

        public boolean isVerified() {
            return CONTRACT_VERIFIED.equals(status) && !requirements.isEmpty();
        }
    }

    /** 建立目标时同一计数范围内的真实库存快照。 */
    public record Baseline(boolean valid, String reason, Map<String, Integer> counts) {
        public Baseline {
            reason = reason == null ? "" : reason;
            Map<String, Integer> copy = new TreeMap<>();
            if (counts != null) {
                for (Map.Entry<String, Integer> entry : counts.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0) {
                        copy.put(entry.getKey(), entry.getValue());
                    }
                }
            }
            counts = Collections.unmodifiableMap(copy);
        }

        public static Baseline of(Map<String, Integer> counts) {
            return new Baseline(true, "", counts);
        }

        public static Baseline unavailable(String reason) {
            return new Baseline(false, reason, Map.of());
        }
    }

    /** 已从库存扣除、绑定所有者与目标的同一批交付证据；当前没有生产调用方。 */
    public record Delivery(String evidenceId, String goalId, UUID ownerUuid, UUID maidUuid,
                           String itemId, int count, boolean removedFromInventory) {
    }

    /** 单项要求的可读验收结果。 */
    public record ItemProgress(String itemId, int required, int startCount, int currentCount,
                               int delivered, int confirmed, int remaining, boolean satisfied) {
    }

    /** 一次只读对账结果；verified=false 时明确表示进度缺乏有效证据。 */
    public record Report(boolean verified, String reason, String stage, String blockedReason,
                         List<ItemProgress> items, int requiredTotal, int confirmedTotal,
                         boolean complete, int rejectedEvidence) {
        public Report {
            reason = reason == null ? "" : reason;
            stage = stage == null ? STAGE_UNVERIFIED : stage;
            items = items == null ? List.of() : List.copyOf(items);
        }
    }

    private record Alias(String text, String itemId) {
    }

    /**
     * 从玩家原话冻结契约。all-or-nothing：未知物品、缺数量、歧义或重复冲突都保留
     * 原话为未核验；不会返回只包含部分子项的“降低版”契约。
     */
    public static Contract freeze(String requestText) {
        if (requestText == null || requestText.isBlank()) {
            return Contract.unverified("request_empty");
        }
        String normalized = normalize(requestText);
        Map<String, Integer> found = new LinkedHashMap<>();
        // 分隔符后的每一个子句都必须是一条完整的“数量 + 物品”要求；任何残余词、
        // 负数、多个物品或额外要求都会让整条原话保持未核验，而不是降低为子集。
        for (String rawClause : normalized.split("[，,。；;！!？?、\\n\\r／/]|以及|还有|和|与|跟|加上")) {
            String clause = compact(rawClause);
            if (clause.isEmpty()) {
                continue;
            }
            Matcher matcher = CLAUSE.matcher(clause);
            if (!matcher.matches()) {
                return Contract.unverified("unknown_requirement");
            }
            String numberText = matcher.group(1) != null ? matcher.group(1) : matcher.group(4);
            String itemText = matcher.group(2) != null ? matcher.group(2) : matcher.group(3);
            String itemId = itemIdFor(itemText);
            if (itemId == null) {
                return Contract.unverified("unknown_requirement");
            }
            int count = parseNumber(numberText);
            if (count <= 0 || count > MAX_REQUIREMENT_COUNT) {
                return Contract.unverified("quantity_out_of_range");
            }
            if (found.containsKey(itemId)) {
                return Contract.unverified(found.get(itemId).equals(count)
                        ? "duplicate_requirement" : "conflicting_requirements");
            }
            found.put(itemId, count);
        }
        if (found.isEmpty()) {
            return Contract.unverified("no_requirement");
        }
        if (found.size() > MAX_REQUIREMENTS) {
            return Contract.unverified("too_many_requirements");
        }
        List<Requirement> requirements = new ArrayList<>(found.size());
        for (Map.Entry<String, Integer> entry : found.entrySet()) {
            requirements.add(new Requirement(entry.getKey(), entry.getValue()));
        }
        return Contract.verified(requirements);
    }

    /**
     * 用开始库存、当前库存与已接受交付对账。只有当前净增或已从库存扣除的有效交付
     * 才计入；重复/错目标/错所有者/错女仆/错物品证据全部拒绝且最多计一次。
     */
    public static Report evaluate(Contract contract, Baseline baseline, UUID ownerUuid,
                                  UUID maidUuid, String goalId, Map<String, Integer> currentCounts,
                                  List<Delivery> deliveries) {
        Contract frozen = contract == null ? Contract.unverified("missing_contract") : contract;
        Baseline start = baseline == null ? Baseline.unavailable("missing_baseline") : baseline;
        if (!frozen.isVerified()) {
            return new Report(false, frozen.reason(), STAGE_UNVERIFIED,
                    "contract_unverified:" + frozen.reason(), List.of(), 0, 0, false, 0);
        }
        if (!start.valid()) {
            return new Report(false, start.reason(), STAGE_UNVERIFIED,
                    "baseline_unverified:" + start.reason(), emptyProgress(frozen), 0, 0,
                    false, 0);
        }
        if (currentCounts == null) {
            return new Report(false, "inventory_unavailable", STAGE_UNVERIFIED,
                    "inventory_unverified", emptyProgress(frozen), 0, 0, false, 0);
        }

        Set<String> requiredIds = new LinkedHashSet<>();
        for (Requirement requirement : frozen.requirements()) {
            requiredIds.add(requirement.itemId());
        }
        Set<String> seenEvidence = new HashSet<>();
        Map<String, Integer> deliveredByItem = new HashMap<>();
        int rejected = 0;
        if (deliveries != null) {
            for (Delivery delivery : deliveries) {
                if (delivery == null || delivery.evidenceId() == null
                        || delivery.evidenceId().isBlank() || delivery.count() <= 0
                        || !delivery.removedFromInventory()
                        || !java.util.Objects.equals(goalId, delivery.goalId())
                        || !java.util.Objects.equals(ownerUuid, delivery.ownerUuid())
                        || !java.util.Objects.equals(maidUuid, delivery.maidUuid())
                        || !requiredIds.contains(delivery.itemId())
                        || !seenEvidence.add(delivery.evidenceId())) {
                    rejected++;
                    continue;
                }
                deliveredByItem.merge(delivery.itemId(), delivery.count(), AgentGoalProgress::addCapped);
            }
        }

        List<ItemProgress> items = new ArrayList<>(frozen.requirements().size());
        int requiredTotal = 0;
        int confirmedTotal = 0;
        boolean complete = true;
        for (Requirement requirement : frozen.requirements()) {
            int required = requirement.count();
            int startCount = Math.max(0, start.counts().getOrDefault(requirement.itemId(), 0));
            int currentCount = Math.max(0, currentCounts.getOrDefault(requirement.itemId(), 0));
            int delivered = deliveredByItem.getOrDefault(requirement.itemId(), 0);
            // 有符号净增：当前库存 + 已核验且实扣交付 - 起始库存，再取非负。
            // 只交付起始库存、只部分达标或库存回落都会得到较小的确认数量。
            long signedNet = (long) currentCount + (long) delivered - (long) startCount;
            int netIncrease = (int) Math.max(0L, Math.min(Integer.MAX_VALUE, signedNet));
            int confirmed = Math.min(required, netIncrease);
            int remaining = Math.max(0, required - confirmed);
            boolean satisfied = remaining == 0;
            requiredTotal = addCapped(requiredTotal, required);
            confirmedTotal = addCapped(confirmedTotal, confirmed);
            complete &= satisfied;
            items.add(new ItemProgress(requirement.itemId(), required, startCount, currentCount,
                    delivered, confirmed, remaining, satisfied));
        }
        return new Report(true, "", complete ? STAGE_COMPLETED : STAGE_COLLECTING,
                complete ? "" : null, items, requiredTotal, confirmedTotal, complete, rejected);
    }

    /**
     * 只读观察对活动目标的展示降级：真实库存可能已达到契约数量，但完成证据只在服务端
     * 生命周期入口冻结，因此观察不得把“数量已到”显示为完成。数量与逐项进度原样保留，
     * 仅把整体完成标志与阶段改为待核验，避免同一目标同时显示 active 与 completed。
     */
    public static Report pendingVerification(Report evaluated) {
        if (evaluated == null || !evaluated.complete()) {
            return evaluated;
        }
        return new Report(evaluated.verified(), "requirements_reached_pending_verification",
                STAGE_VERIFYING, null, evaluated.items(), evaluated.requiredTotal(),
                evaluated.confirmedTotal(), false, evaluated.rejectedEvidence());
    }

    /**
     * 完成终态的稳定证据：只从完成时保存的每项进度读出，不再访问当前库存。
     * 证据缺失、损坏或与冻结契约不一致时保守降级为未核验，不补猜完成。
     */
    public static Report completedReport(Contract contract,
                                         List<ItemProgress> completionEvidence) {
        Contract frozen = contract == null ? Contract.unverified("missing_contract") : contract;
        if (!frozen.isVerified()) {
            return new Report(false, frozen.reason(), STAGE_UNVERIFIED,
                    "contract_unverified:" + frozen.reason(), List.of(), 0, 0, false, 0);
        }
        if (completionEvidence == null || completionEvidence.isEmpty()) {
            return new Report(false, "completion_evidence_missing", STAGE_UNVERIFIED,
                    "completion_evidence_missing", emptyProgress(frozen), 0, 0, false, 0);
        }
        Map<String, ItemProgress> byItem = new HashMap<>();
        for (ItemProgress item : completionEvidence) {
            if (item == null || item.itemId() == null || byItem.containsKey(item.itemId())) {
                return new Report(false, "invalid_completion_evidence", STAGE_UNVERIFIED,
                        "invalid_completion_evidence", emptyProgress(frozen), 0, 0, false, 0);
            }
            byItem.put(item.itemId(), item);
        }
        List<ItemProgress> items = new ArrayList<>(frozen.requirements().size());
        int total = 0;
        for (Requirement requirement : frozen.requirements()) {
            ItemProgress item = byItem.get(requirement.itemId());
            if (item == null || item.required() != requirement.count()
                    || item.confirmed() < requirement.count() || !item.satisfied()) {
                return new Report(false, "invalid_completion_evidence", STAGE_UNVERIFIED,
                        "invalid_completion_evidence", emptyProgress(frozen), 0, 0, false, 0);
            }
            items.add(item);
            total = addCapped(total, requirement.count());
        }
        if (byItem.size() != items.size()) {
            return new Report(false, "invalid_completion_evidence", STAGE_UNVERIFIED,
                    "invalid_completion_evidence", emptyProgress(frozen), 0, 0, false, 0);
        }
        return new Report(true, "", STAGE_COMPLETED, "", items, total, total, true, 0);
    }

    /**
     * 取消/过期/失效等非完成终态：不读取可变库存，也不得因之后获得物品显示完成。
     */
    public static Report terminalReport(Contract contract) {
        Contract frozen = contract == null ? Contract.unverified("missing_contract") : contract;
        if (!frozen.isVerified()) {
            return new Report(false, frozen.reason(), STAGE_UNVERIFIED,
                    "contract_unverified:" + frozen.reason(), List.of(), 0, 0, false, 0);
        }
        List<ItemProgress> items = emptyProgress(frozen);
        int requiredTotal = 0;
        for (Requirement requirement : frozen.requirements()) {
            requiredTotal = addCapped(requiredTotal, requirement.count());
        }
        return new Report(false, "goal_not_active", STAGE_UNVERIFIED, "goal_not_active",
                items, requiredTotal, 0, false, 0);
    }

    private static List<ItemProgress> emptyProgress(Contract contract) {
        List<ItemProgress> items = new ArrayList<>(contract.requirements().size());
        for (Requirement requirement : contract.requirements()) {
            items.add(new ItemProgress(requirement.itemId(), requirement.count(), 0, 0,
                    0, 0, requirement.count(), false));
        }
        return items;
    }

    private static int addCapped(int left, int right) {
        long sum = (long) left + (long) right;
        return sum > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) sum;
    }

    private static String buildItemAlternation() {
        List<Alias> sorted = new ArrayList<>(ALIASES);
        sorted.sort(Comparator.comparingInt((Alias alias) -> alias.text().length()).reversed());
        StringBuilder pattern = new StringBuilder();
        for (Alias alias : sorted) {
            if (pattern.length() > 0) {
                pattern.append('|');
            }
            pattern.append(Pattern.quote(alias.text()));
        }
        return pattern.toString();
    }

    private static String itemIdFor(String itemText) {
        for (Alias alias : ALIASES) {
            if (alias.text().equals(itemText)) {
                return alias.itemId();
            }
        }
        return null;
    }

    private static String compact(String value) {
        StringBuilder out = new StringBuilder(value.length());
        for (int index = 0; index < value.length(); index++) {
            char c = value.charAt(index);
            if (!Character.isWhitespace(c)) {
                out.append(c);
            }
        }
        return out.toString();
    }

    static int parseNumber(String token) {
        if (token == null || token.isEmpty()) {
            return -1;
        }
        boolean ascii = true;
        for (int i = 0; i < token.length(); i++) {
            if (!Character.isDigit(token.charAt(i))) {
                ascii = false;
                break;
            }
        }
        if (ascii) {
            try {
                return Integer.parseInt(token);
            } catch (NumberFormatException ignored) {
                return -1;
            }
        }
        return parseChineseNumber(token);
    }

    /**
     * 只接受规范的整数中文数词；{@code 十十}、{@code 二三}、{@code 一百二} 等
     * 口语/异常写法返回 -1，避免猜成另一个数量。
     */
    private static int parseChineseNumber(String token) {
        if ("十".equals(token)) {
            return 10;
        }
        if (token.matches("[零一二两三四五六七八九]")) {
            return chineseDigit(token.charAt(0));
        }
        if (token.matches("十[一二三四五六七八九]")) {
            return 10 + chineseDigit(token.charAt(1));
        }
        if (token.matches("[一二两三四五六七八九]十[一二三四五六七八九]?")) {
            int tens = chineseDigit(token.charAt(0)) * 10;
            return token.length() == 2 ? tens : tens + chineseDigit(token.charAt(2));
        }
        if (token.matches("[一二两三四五六七八九]百")) {
            return chineseDigit(token.charAt(0)) * 100;
        }
        if (token.matches("[一二两三四五六七八九]百零[一二三四五六七八九]")) {
            return chineseDigit(token.charAt(0)) * 100 + chineseDigit(token.charAt(3));
        }
        if (token.matches("[一二两三四五六七八九]百[一二两三四五六七八九]?十[一二三四五六七八九]?")) {
            int total = chineseDigit(token.charAt(0)) * 100;
            int index = 2;
            if (index < token.length() && token.charAt(index) != '十') {
                total += chineseDigit(token.charAt(index)) * 10;
                index++;
            }
            index++;
            if (index < token.length()) {
                total += chineseDigit(token.charAt(index));
            }
            return total;
        }
        return -1;
    }

    private static int chineseDigit(char c) {
        return switch (c) {
            case '零' -> 0;
            case '一' -> 1;
            case '二', '两' -> 2;
            case '三' -> 3;
            case '四' -> 4;
            case '五' -> 5;
            case '六' -> 6;
            case '七' -> 7;
            case '八' -> 8;
            case '九' -> 9;
            default -> -1;
        };
    }

    private static String normalize(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            int digit = FULL_WIDTH_DIGITS.indexOf(c);
            if (digit >= 0) {
                out.append((char) ('0' + digit));
            } else {
                out.append(c);
            }
        }
        return out.toString().trim();
    }
}
