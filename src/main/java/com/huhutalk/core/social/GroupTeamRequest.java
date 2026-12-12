package com.huhutalk.core.social;

import com.huhutalk.core.agent.AgentGoalProgress;
import com.huhutalk.core.agent.AgentCropAction;
import com.huhutalk.core.agent.AgentBookOrder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Items;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** The authenticated player text determines the deliverables before any model call. */
record GroupTeamRequest(Mode mode, Map<String, Integer> items, int minutes, String fertilizerCrop, boolean live,
                        Map<String, Integer> storedEnchantments) {
    private static final Pattern HUNTED_FERTILIZER = Pattern.compile(
            "；过程：请自行制作武器，猎取骷髅的骨头做骨粉给([^；，。]+)施肥$");
    GroupTeamRequest(Mode mode, Map<String, Integer> items, int minutes) {
        this(mode, items, minutes, null, false, Map.of());
    }

    boolean huntedFertilizer() { return fertilizerCrop != null; }

    static final String PREFIX = "【不限感知】";
    private static final Pattern LEADING = Pattern.compile(
            "^([0-9]{1,4})\\s*(?:[个块颗件枚根把桶份张粒瓶条])?\\s*(.+)$");
    private static final Pattern TRAILING = Pattern.compile(
            "^(.+?)\\s*[x×]?\\s*([0-9]{1,4})\\s*[个块颗件枚根把桶份张粒瓶条]?$");
    private static final Pattern SEPARATORS = Pattern.compile("[,，、;；\\n]|\\s+and\\s+|以及|和",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TIME = Pattern.compile(
            "(?i)^([0-9]{1,4})\\s*(?:分钟|min(?:ute)?s?)[：:]\\s*");
    private static final Pattern LIVE_COUNT_FIRST = Pattern.compile(
            "^([0-9]{1,4}|[一二两三四五六七八九十]{1,3})\\s*[头只匹]?\\s*(?:活体|活|live\\s+)(.+)$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern LIVE_SPECIES_FIRST = Pattern.compile(
            "^(?:活体|活|live\\s+)\\s*(.+?)\\s*[x×\\s]+\\s*([0-9]{1,4})$",
            Pattern.CASE_INSENSITIVE);
    private static final Map<String, String> LIVE_ALIASES = Map.ofEntries(
            Map.entry("牛", "cow"), Map.entry("羊", "sheep"), Map.entry("猪", "pig"),
            Map.entry("鸡", "chicken"), Map.entry("狐", "fox"), Map.entry("狐狸", "fox"),
            Map.entry("狼", "wolf"), Map.entry("狗", "wolf"), Map.entry("dog", "wolf"),
            Map.entry("兔", "rabbit"), Map.entry("兔子", "rabbit"));
    private static final Map<String, String> ALIASES = Map.ofEntries(
            Map.entry("小麦", "wheat"), Map.entry("牛奶桶", "milk_bucket"), Map.entry("牛奶", "milk_bucket"),
            Map.entry("奶", "milk_bucket"), Map.entry("铁", "raw_iron"),
            Map.entry("附魔书", "enchanted_book"), Map.entry("钻石", "diamond"), Map.entry("皮革", "leather"), Map.entry("粗铁", "raw_iron"),
            Map.entry("铁锭", "iron_ingot"), Map.entry("铁矿石", "iron_ore"), Map.entry("铁镐", "iron_pickaxe"),
            Map.entry("桶", "bucket"), Map.entry("木棍", "stick"), Map.entry("圆石", "cobblestone"),
            Map.entry("橡木原木", "oak_log"), Map.entry("云杉原木", "spruce_log"), Map.entry("白桦原木", "birch_log"),
            Map.entry("胡萝卜", "carrot"), Map.entry("马铃薯", "potato"), Map.entry("甜菜根", "beetroot"),
            Map.entry("沙子", "sand"), Map.entry("红沙", "red_sand"), Map.entry("黏土球", "clay_ball"),
            Map.entry("鳕鱼", "cod"), Map.entry("鲑鱼", "salmon"),
            Map.entry("热带鱼", "tropical_fish"), Map.entry("河豚", "pufferfish"),
            Map.entry("黏土", "clay_ball"), Map.entry("甜浆果", "sweet_berries"));

    record Bound(GroupTeamRequest request, Map<String, java.util.UUID> workers) {}

    record Plan(String reason, Map<String, String> after) {
        static Plan parse(com.google.gson.JsonElement element) {
            if (element == null || !element.isJsonObject()) return null;
            var object = element.getAsJsonObject();
            if (!java.util.Set.of("reason", "after").containsAll(object.keySet())) return null;
            var reason = object.get("reason");
            if (reason == null || !reason.isJsonPrimitive() || !reason.getAsJsonPrimitive().isString()) return null;
            String text = reason.getAsString();
            if (text.isBlank() || text.length() > 160 || text.codePoints().anyMatch(Character::isISOControl)) return null;
            var after = object.get("after");
            if (after == null) return new Plan(text, Map.of());
            if (!after.isJsonObject() || after.getAsJsonObject().size() >= AgentGoalProgress.MAX_REQUIREMENTS) return null;
            var dependencies = new LinkedHashMap<String, String>();
            for (var edge : after.getAsJsonObject().entrySet()) {
                var value = edge.getValue();
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) return null;
                dependencies.put(edge.getKey(), value.getAsString());
            }
            return new Plan(text, Map.copyOf(dependencies));
        }

        boolean validFor(GroupTeamRequest request) {
            for (var edge : after.entrySet()) {
                if (!request.items().containsKey(edge.getKey()) || !request.items().containsKey(edge.getValue())) return false;
                var visited = new java.util.HashSet<String>();
                for (String item = edge.getKey(); item != null; item = after.get(item)) {
                    if (!visited.add(item)) return false;
                }
            }
            return true;
        }
    }

    private static final String WORK_CLAUSE_VERB = "(?:请负责|负责|please collect|collect)";
    private static final String DIRECT_WORK_VERB = "(?:请)?(?:种植|种|采集|采|挖掘|挖|挤)";
    private static final Pattern WORK_CLAUSE = Pattern.compile(
            "(?i)^(.+?)[ \t]*" + WORK_CLAUSE_VERB + "[ \t]*(?<product>.+)$");
    private static final Pattern DIRECT_WORK = Pattern.compile(
            "^(.+?)\\s*" + DIRECT_WORK_VERB + "\\s*(?<product>.+)$");
    private static final String WORK_COLON = "\\s*(?:[:：]\\s*)?";
    private static final Pattern MENTION_WORK_CLAUSE = Pattern.compile(
            "(?i)" + WORK_COLON + WORK_CLAUSE_VERB + WORK_COLON + "(?<product>.+)");
    private static final Pattern MENTION_DIRECT_WORK = Pattern.compile(
            WORK_COLON + DIRECT_WORK_VERB + WORK_COLON + "(?<product>.+)");
    private static final Pattern WORK_SEPARATOR = Pattern.compile("[,，;；\n]");
    private static final Pattern WORK_VERB = Pattern.compile("^(?:种植|种|采集|采|挖掘|挖|挤)[ \t]*");

    static Bound parseBindings(String text, com.huhutalk.common.chat.GroupChat.Group group,
                               java.util.List<com.huhutalk.common.chat.GroupChat.Mention> mentions,
                               java.util.Set<com.huhutalk.common.chat.GroupChat.Actor> targets,
                               RegistryAccess registries) {
        return parseBindings(text, group, mentions, targets, registries, GroupTeamRequest::registeredItem);
    }

    static Bound parseBindings(String text, com.huhutalk.common.chat.GroupChat.Group group,
                               java.util.List<com.huhutalk.common.chat.GroupChat.Mention> mentions,
                               java.util.Set<com.huhutalk.common.chat.GroupChat.Actor> targets,
                               RegistryAccess registries, Predicate<String> registered) {
        var separator = WORK_SEPARATOR.matcher(text);
        var items = new LinkedHashMap<String, Integer>();
        var workers = new LinkedHashMap<String, java.util.UUID>();
        var invalid = new Bound(null, Map.of());
        int start = 0;
        int usedMentions = 0;
        while (true) {
            boolean more = separator.find();
            int end = more ? separator.start() : text.length();
            String raw = text.substring(start, end);
            String body = raw.strip();
            int offset = start + raw.length() - raw.stripLeading().length();
            var localMentions = mentions.stream().filter(mention -> mention.start() >= offset
                    && mention.start() < offset + raw.strip().length()).toList();
            var clause = WORK_CLAUSE.matcher(body);
            var direct = DIRECT_WORK.matcher(body);
            String mentionName = null;
            if (!localMentions.isEmpty() && localMentions.get(0).start() == offset) {
                var mentioned = group.member(localMentions.get(0).target());
                if (mentioned != null) {
                    String token = com.huhutalk.common.chat.GroupChat.mentionText(mentioned);
                    if (body.startsWith(token)) {
                        mentionName = token;
                        String command = body.substring(token.length());
                        clause = MENTION_WORK_CLAUSE.matcher(command);
                        direct = MENTION_DIRECT_WORK.matcher(command);
                    }
                }
            }
            boolean explicit = clause.matches();
            if (!explicit && !direct.matches()) return start == 0 ? null : invalid;
            if (!localMentions.isEmpty() && (localMentions.size() != 1
                    || localMentions.get(0).start() != offset)) return invalid;
            usedMentions += localMentions.size();
            var localTargets = localMentions.stream().map(com.huhutalk.common.chat.GroupChat.Mention::target)
                    .filter(targets::contains).collect(java.util.stream.Collectors.toSet());
            String name = mentionName != null ? mentionName : (explicit ? clause.group(1) : direct.group(1)).strip();
            var member = new GroupTeamRoles.Request(name, null).target(group, localMentions, localTargets);
            if (member == null || localMentions.isEmpty() && name.startsWith("@")) {
                return start == 0 && !explicit && mentions.isEmpty() && !name.startsWith("@") ? null : invalid;
            }
            String product = (explicit ? WORK_VERB.matcher(clause.group("product").strip()).replaceFirst("")
                    : direct.group("product").strip()).replaceFirst("[。！!]$", "").strip();
            var request = parse(PREFIX + product, registries, registered);
            if (request == null && !LEADING.matcher(product).matches() && !TRAILING.matcher(product).matches()) {
                request = parse(PREFIX + "1 " + product, registries, registered);
            }
            if (request == null || request.mode() != Mode.START || request.live() || request.minutes() != 0
                    || request.items().size() != 1 || request.huntedFertilizer()
                    || !request.storedEnchantments().isEmpty()) return invalid;
            var entry = request.items().entrySet().iterator().next();
            if (workers.putIfAbsent(entry.getKey(), member.actor().id()) != null) return invalid;
            items.put(entry.getKey(), entry.getValue());
            if (items.size() > AgentGoalProgress.MAX_REQUIREMENTS) return invalid;
            if (!more) break;
            start = separator.end();
        }
        return usedMentions == mentions.size()
                ? new Bound(new GroupTeamRequest(Mode.START, items, 0), Map.copyOf(workers)) : invalid;
    }

    static GroupTeamRequest naturalOrder(com.huhutalk.common.chat.GroupChat.Message message, RegistryAccess registries) {
        return naturalOrder(message, registries, GroupTeamRequest::registeredItem);
    }

    static GroupTeamRequest naturalOrder(com.huhutalk.common.chat.GroupChat.Message message, RegistryAccess registries,
                                         Predicate<String> registered) {
        if (message.type() != com.huhutalk.common.chat.GroupChat.MessageType.TEXT || message.quote() != null) return null;
        String text = message.text().strip();
        if (!text.matches("(?is)^(?:请(?:帮我|带回|收集|准备|拿到)|帮我|给我|带回|收集|准备|"
                + "please (?:bring|collect|get) |bring me |collect ).+")) return null;
        var order = parse(PREFIX + text, registries, registered);
        return order != null && order.mode() == Mode.START && !order.live()
                && !order.items().isEmpty() && order.storedEnchantments().isEmpty() ? order : null;
    }

    enum Mode { START, REVISE, STATUS, RECALL, CANCEL }

    static GroupTeamRequest parse(String text) {
        return parseRegistered(text, null);
    }

    static GroupTeamRequest parseRegistered(String text, RegistryAccess registries) {
        return parse(text, registries, GroupTeamRequest::registeredItem);
    }

    private static boolean registeredItem(String id) {
        var key = ResourceLocation.tryParse(id);
        return key != null && BuiltInRegistries.ITEM.containsKey(key) && BuiltInRegistries.ITEM.get(key) != Items.AIR;
    }

    static GroupTeamRequest parse(String text, Predicate<String> registered) {
        return parse(text, null, registered);
    }

    private static GroupTeamRequest parse(String text, RegistryAccess registries, Predicate<String> registered) {
        text = text.stripLeading();
        if (!text.startsWith(PREFIX)) return null;
        String body = text.substring(PREFIX.length()).strip();
        if (body.equals("状态") || body.equalsIgnoreCase("status")) return new GroupTeamRequest(Mode.STATUS, Map.of(), 0);
        if (body.equals("取消") || body.equalsIgnoreCase("cancel")) return new GroupTeamRequest(Mode.CANCEL, Map.of(), 0);
        if (body.equals("召回") || body.equalsIgnoreCase("recall")) return new GroupTeamRequest(Mode.RECALL, Map.of(), 0);
        Mode mode = Mode.START;
        if (body.startsWith("调整") || body.toLowerCase(Locale.ROOT).startsWith("revise ")) {
            mode = Mode.REVISE;
            body = body.substring(body.startsWith("调整") ? 2 : 7).strip();
        }
        int minutes = 0;
        var time = TIME.matcher(body);
        if (time.find()) {
            minutes = Integer.parseInt(time.group(1));
            if (minutes == 0) return null;
            body = body.substring(time.end());
        }
        var process = HUNTED_FERTILIZER.matcher(body);
        boolean huntedFertilizer = mode == Mode.START && process.find();
        String fertilizerCrop = null;
        if (huntedFertilizer) {
            fertilizerCrop = resolve(process.group(1), registered);
            if (fertilizerCrop == null || AgentCropAction.seedFor(fertilizerCrop) == null) return null;
            body = body.substring(0, process.start());
        }
        body = body.replaceFirst("(?i)^(?:(?:请|大家|你们|帮我|帮忙|给我|带回|收集|拿到|准备|获得|钓到|钓)\\s*|(?:please|bring me|bring|collect|get|fish for)\\s+)+", "")
                .replaceFirst("[。.!！]+$", "").strip();
        if (registries != null && !huntedFertilizer && AgentBookOrder.mentionsBook(body)) {
            var book = AgentBookOrder.parse(body, registries);
            if (book != null) {
                return new GroupTeamRequest(mode, Map.of(book.itemId(), book.count()), minutes, null, false,
                        book.storedEnchantments());
            }
        }
        var live = parseLive(body, mode, minutes);
        if (live != null && !huntedFertilizer) return live;
        var items = new LinkedHashMap<String, Integer>();
        for (String part : SEPARATORS.split(body, -1)) {
            String clause = part.strip();
            // Prefer an intact item ID in postfix clauses, even if its path contains digits.
            var trailing = TRAILING.matcher(clause);
            var leading = LEADING.matcher(clause);
            String item;
            int count;
            if (trailing.matches() && (item = resolve(trailing.group(1), registered)) != null) {
                count = Integer.parseInt(trailing.group(2));
            } else if (leading.matches() && (item = resolve(leading.group(2), registered)) != null) {
                count = Integer.parseInt(leading.group(1));
            } else {
                return null;
            }
            if (count <= 0 || items.merge(item, count, Integer::sum) > AgentGoalProgress.MAX_REQUIREMENT_COUNT
                    || items.size() > AgentGoalProgress.MAX_REQUIREMENTS) return null;
        }
        if (huntedFertilizer && !items.containsKey(fertilizerCrop)) return null;
        return new GroupTeamRequest(mode, java.util.Collections.unmodifiableMap(items), minutes, fertilizerCrop, false, Map.of());
    }

    private static GroupTeamRequest parseLive(String body, Mode mode, int minutes) {
        var first = LIVE_COUNT_FIRST.matcher(body);
        var last = LIVE_SPECIES_FIRST.matcher(body);
        int count;
        String name;
        if (first.matches()) {
            count = liveCount(first.group(1));
            name = first.group(2);
        } else if (last.matches()) {
            count = Integer.parseInt(last.group(2));
            name = last.group(1);
        } else {
            return null;
        }
        if (count <= 0 || count > AgentGoalProgress.MAX_REQUIREMENT_COUNT) return null;
        String label = name.strip().toLowerCase(Locale.ROOT);
        var key = ResourceLocation.tryParse(LIVE_ALIASES.getOrDefault(label, label));
        if (key == null || !acceptsLiveSpecies(key.toString())) return null;
        return new GroupTeamRequest(mode, Map.of(key.toString(), count), minutes, null, true, Map.of());
    }

    static boolean acceptsLiveSpecies(String species) {
        var id = ResourceLocation.tryParse(species);
        return id != null && BuiltInRegistries.ENTITY_TYPE.containsKey(id)
                && BuiltInRegistries.ENTITY_TYPE.get(id).getCategory() == MobCategory.CREATURE;
    }

    static boolean acceptsLiveSpecies(net.minecraft.server.level.ServerPlayer owner, String species) {
        return acceptsLiveSpecies(species)
                && BuiltInRegistries.ENTITY_TYPE.get(new ResourceLocation(species)).create(owner.serverLevel()) instanceof Animal animal
                && animal.canBeLeashed(owner);
    }

    private static int liveCount(String text) {
        if (Character.isDigit(text.charAt(0))) return Integer.parseInt(text);
        String digits = "零一二三四五六七八九";
        text = text.replace('两', '二');
        if (text.length() == 1) return text.equals("十") ? 10 : digits.indexOf(text.charAt(0));
        int tens = text.indexOf('十');
        if (tens < 0 || tens > 1 || text.length() > tens + 2) return 0;
        int head = tens == 0 ? 1 : digits.indexOf(text.charAt(0));
        int tail = text.length() == tens + 1 ? 0 : digits.indexOf(text.charAt(tens + 1));
        return head > 0 && tail >= 0 ? head * 10 + tail : 0;
    }

    private static String resolve(String label, Predicate<String> registered) {
        String name = label.strip().toLowerCase(Locale.ROOT);
        String path = ALIASES.getOrDefault(name, name.replaceAll("\\s+", "_"));
        String id = path.contains(":") ? path : "minecraft:" + path;
        if (registered.test(id)) return id;
        // English plurals for names whose registry ID uses the singular.
        if (id.endsWith("s") && registered.test(id.substring(0, id.length() - 1))) {
            return id.substring(0, id.length() - 1);
        }
        return null;
    }

    static String explicitItem(String label) {
        return resolve(label, id -> {
            var key = ResourceLocation.tryParse(id);
            return key != null && BuiltInRegistries.ITEM.containsKey(key) && BuiltInRegistries.ITEM.get(key) != Items.AIR;
        });
    }
}
