package com.aicompanion.xiaoxiang.bridge;

import com.aicompanion.llm.AiActionCommand;
import com.aicompanion.llm.AiDecision;
import com.aicompanion.util.AiLocale;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;

/**
 * Matches Chinese and English Xiaoxiang Cultivation commands for both offline mode
 * and API-fallback mode before vanilla OfflineRuleBrain runs.
 */
public final class XiaoxiangRuleMatcher {
    private XiaoxiangRuleMatcher() {
    }

    public static AiDecision match(String playerInput, String errorSummary, boolean zh) {
        if (playerInput == null || playerInput.isBlank()) {
            return null;
        }
        String input = Normalizer.normalize(playerInput, Normalizer.Form.NFKC)
                .strip()
                .toLowerCase(Locale.ROOT);
        if (input.isEmpty()) {
            return null;
        }

        // 0. Base / safe-zone protection chat acknowledgment (offline fallback)
        if (ProtectedBlockStore.isZoneProtectionSentence(input)) {
            return new AiDecision(
                    AiLocale.tr(zh, "明白！这里已设为永久据点保护区，我绝不会破坏这里的任何方块！",
                            "Understood! This base is now a protected safe zone—I won't break any block here!"),
                    AiActionCommand.of(AiActionCommand.ActionType.FOLLOW_PLAYER),
                    true,
                    errorSummary);
        }

        // 0B. Squad Leader Auto-Schedule Toggle & Direct Squad / Named Delegation (works offline too!)
        if (containsAny(input, List.of("关闭自动排班", "关掉自动排班", "停止自动排班", "别自动排班", "disable auto schedule"))) {
            return decision(
                    AiLocale.tr(zh, "明白，已关闭队长空闲自动排班，以后只在你吩咐时才调度队友！", "Squad auto-scheduling disabled!"),
                    "xx:squad_auto:off",
                    errorSummary);
        }
        if (containsAny(input, List.of("开启自动排班", "打开自动排班", "启用自动排班", "自动排班", "enable auto schedule"))) {
            return decision(
                    AiLocale.tr(zh, "好！已开启队长空闲自动排班，我会帮发呆的队友安排打坐/灵田/宗门任务/护卫！", "Squad auto-scheduling enabled!"),
                    "xx:squad_auto:on",
                    errorSummary);
        }
        AiDecision squadMatch = matchSquadDelegation(input, errorSummary, zh);
        if (squadMatch != null) {
            return squadMatch;
        }

        // 1. Stop meditation explicitly
        if (containsAny(input, List.of(
                "停止打坐", "结束打坐", "退出打坐", "别打坐", "不要打坐", "停止修炼", "别修炼", "结束修炼",
                "stop meditating", "stop meditation", "stop cultivating"))) {
            return decision(
                    AiLocale.tr(zh, "好，我收功退出打坐状态！", "Got it, ending meditation now!"),
                    "xx:meditate:stop",
                    errorSummary);
        }

        // 2. Deactivate formation explicitly
        if (containsAny(input, List.of(
                "关闭阵法", "关掉阵法", "关阵", "撤阵", "停阵", "关护宗大阵", "关闭大阵", "关闭聚灵阵",
                "deactivate formation", "turn off formation", "stop formation", "disable formation"))) {
            return decision(
                    AiLocale.tr(zh, "好，我这就去把阵法安全关闭！", "On it, deactivating the formation safely!"),
                    "xx:formation:off",
                    errorSummary);
        }

        // 2B. Zhenyuan Auto-Allocation, Realm Sedimentation & Autonomous Book Shopping
        if (containsAny(input, List.of("关闭自动沉淀", "关掉自动沉淀", "关闭沉淀", "关掉沉淀", "停止沉淀", "别沉淀", "disable sediment"))) {
            return decision(
                    AiLocale.tr(zh, "明白，已关闭自动境界沉淀，修为满后将直接突破！", "Auto sedimentation disabled!"),
                    "xx:sediment:off",
                    errorSummary);
        }
        if (containsAny(input, List.of("开启自动沉淀", "打开自动沉淀", "开启沉淀", "自动沉淀", "enable sediment", "auto sediment"))) {
            return decision(
                    AiLocale.tr(zh, "好！已开启自动境界沉淀，突破前会先夯实根基把修为沉淀为真元并自动加点！", "Auto sedimentation enabled!"),
                    "xx:sediment:on",
                    errorSummary);
        }
        if (containsAny(input, List.of("境界沉淀", "沉淀真元", "沉淀一下", "立即沉淀", "sediment now"))) {
            return decision(
                    AiLocale.tr(zh, "我这就把当前富余修为沉淀为真元并按流派分配！", "Sedimenting excess cultivation into Zhenyuan now!"),
                    "xx:sediment:now",
                    errorSummary);
        }
        if (containsAny(input, List.of("真元加点", "自动加点", "分配真元", "真元流派", "切换流派", "加点流派", "allocate zhenyuan"))) {
            String styleArg = "";
            if (input.contains("保命") || input.contains("肉")) styleArg = "tank";
            else if (input.contains("剑修") || input.contains("剑")) styleArg = "sword";
            else if (input.contains("法修") || input.contains("法")) styleArg = "spell";
            else if (input.contains("均衡")) styleArg = "balanced";
            else if (input.contains("手动")) styleArg = "manual";
            else if (input.contains("智能")) styleArg = "smart";
            else if (input.contains("切换")) styleArg = "cycle";
            return decision(
                    AiLocale.tr(zh, "好，我这就整理并分配我的真元属性点！", "Updating my Zhenyuan build and allocating points!"),
                    styleArg.isEmpty() ? "xx:zhenyuan:now" : "xx:zhenyuan:" + styleArg,
                    errorSummary);
        }
        if (containsAny(input, List.of("宗门淘书", "宗门换功法", "宗门买功法", "宗门换法术", "宗门宝库换", "藏经阁换", "sect shop", "sect books"))) {
            return decision(
                    AiLocale.tr(zh, "我去宗门宝库看看有没有能用贡献换的高阶功法或法术秘籍！", "Checking the Sect Treasury for learnable manuals!"),
                    "xx:sect_shop",
                    errorSummary);
        }
        if (containsAny(input, List.of("去买功法", "买功法", "买法术", "去买法术", "淘功法", "买秘籍", "buy technique", "buy spell"))) {
            return decision(
                    AiLocale.tr(zh, "我用自带灵石去附近散修和摊位淘一淘可学的高阶功法或法术书！", "Scanning nearby traders for learnable technique or spell books!"),
                    "xx:buy_book",
                    errorSummary);
        }
        if (containsAny(input, List.of("找宝箱", "摸宝箱", "摸箱子", "摸奖励箱", "找奖励箱", "开宝箱", "探宝", "搜宝箱", "loot chest", "find treasure"))) {
            return decision(
                    AiLocale.tr(zh, "好！我这就搜寻周围未开启的奖励箱和遗迹宝箱去探宝摸箱！", "Searching for unopened reward chests nearby!"),
                    "xx:loot",
                    errorSummary);
        }
        if (containsAny(input, List.of("存箱子", "归仓", "把东西放箱子", "把战利品放箱子", "存战利品", "清理背包", "清包", "stash loot", "deposit loot"))) {
            return decision(
                    AiLocale.tr(zh, "好，我这就把背包和储物袋里的多余战利品按同类存进附近箱子里！", "Stashing surplus loot into nearby home chests!"),
                    "xx:stash",
                    errorSummary);
        }

        // 3. Meditation / Cushion
        if (containsAny(input, List.of(
                "打坐", "修炼", "入定", "吐纳", "调息", "闭关", "坐蒲团", "去蒲团", "蒲团",
                "meditate", "cultivate", "cushion"))) {
            return decision(
                    AiLocale.tr(zh, "好，我这就找灵气最浓的蒲团盘膝打坐吸收天地灵气！", "Alright, heading to the richest Qi cushion to meditate!"),
                    "xx:meditate",
                    errorSummary);
        }

        // 4. Breakthrough
        if (containsAny(input, List.of(
                "突破", "渡劫", "破境", "冲击境界", "筑基", "结丹",
                "breakthrough", "tribulation"))) {
            return decision(
                    AiLocale.tr(zh, "准备完毕，我这就尝试冲击瓶颈突破境界！", "Attempting a realm breakthrough now!"),
                    "xx:breakthrough",
                    errorSummary);
        }

        // 5. Alchemy collect
        if (containsAny(input, List.of("取丹", "收丹", "拿丹药", "取出丹药", "collect pills", "take pills from furnace"))) {
            return decision(
                    AiLocale.tr(zh, "我去丹炉里把炼好的丹药取出来！", "Heading to the alchemy furnace to collect finished pills!"),
                    "xx:refine:collect",
                    errorSummary);
        }

        // 6. Auto-build alchemy / refining furnace
        if (containsAny(input, List.of(
                "建丹炉", "搭丹炉", "补全丹炉", "自动建丹炉", "建炼丹炉", "修丹炉",
                "建炼器炉", "搭炼器炉", "补全炼器炉", "自动建炉",
                "build alchemy furnace", "build refining furnace", "autobuild furnace"))) {
            String sub = (input.contains("炼器") || input.contains("refining")) ? "xx:autobuild:refining" : "xx:autobuild:alchemy";
            return decision(
                    AiLocale.tr(zh, "我去检查附近的炉芯，用背包材料帮你补全！", "Checking the nearby furnace core to complete its structure!"),
                    sub,
                    errorSummary);
        }

        // 7. Alchemy refine (continuous tending + nearby chest supply)
        if (containsAny(input, List.of(
                "连续炼丹", "一直炼丹", "守炉炼丹", "连炼", "炼丹", "炼制", "开炉", "炼一炉", "炼药",
                "refine pill", "start alchemy", "brew pill"))) {
            String query = extractAfter(input, List.of("连续炼制", "炼制", "炼一炉", "连续炼丹", "一直炼丹", "守炉炼丹", "炼丹", "炼药", "refine pill ", "refine ", "alchemy "));
            String target = query.isEmpty() ? "xx:refine" : "xx:refine:" + query;
            String reply = query.isEmpty()
                    ? AiLocale.tr(zh, "好，我去丹炉自动从背包和周围箱子补料，持续守炉连炼！", "Heading to the alchemy furnace for continuous refining!")
                    : AiLocale.tr(zh, "好，我去丹炉持续守炉炼制「" + query + "」！", "Heading to continuously refine " + query + "!");
            return decision(reply, target, errorSummary);
        }

        // 7B. Refining Furnace (continuous forging)
        if (containsAny(input, List.of("取器", "收法宝", "取炼器", "collect refining"))) {
            return decision(
                    AiLocale.tr(zh, "我去炼器炉把成品法宝取出来！", "Collecting finished items from the refining furnace!"),
                    "xx:forge:collect",
                    errorSummary);
        }
        if (containsAny(input, List.of("炼器", "锻造", "炼法宝", "炼制法宝", "开炼器炉", "refine artifact", "forge weapon"))) {
            String query = extractAfter(input, List.of("炼制法宝", "炼法宝", "炼器", "锻造", "forge ", "refine artifact "));
            String target = query.isEmpty() ? "xx:forge" : "xx:forge:" + query;
            return decision(
                    AiLocale.tr(zh, "好，我去炼器炉自动补料并守炉炼器！", "Heading to the refining furnace!"),
                    target,
                    errorSummary);
        }

        // 7C. Cultivator & Stall Trading / Selling / Gifting
        if (containsAny(input, List.of("卖杂物", "卖东西", "卖给修士", "出售杂物", "换灵石", "sell loot", "sell sundry"))) {
            String query = extractAfter(input, List.of("卖掉", "卖给修士", "出售", "sell "));
            if (query.equals("杂物") || query.equals("东西")) {
                query = "";
            }
            return decision(
                    AiLocale.tr(zh, "我去附近找修士把背包杂物换成灵石！", "Heading to sell sundry items to a nearby cultivator!"),
                    query.isEmpty() ? "xx:sell" : "xx:sell:" + query,
                    errorSummary);
        }
        if (containsAny(input, List.of("送礼", "赠礼", "刷好感", "gift cultivator"))) {
            String query = extractAfter(input, List.of("送礼", "赠礼", "送", "gift "));
            return decision(
                    AiLocale.tr(zh, "我去找附近修士送上心仪礼物提升好感度！", "Going to gift a nearby cultivator!"),
                    query.isEmpty() ? "xx:gift" : "xx:gift:" + query,
                    errorSummary);
        }
        if (containsAny(input, List.of("去买", "买点", "买一颗", "买个", "买些", "采购", "跟修士买", "找修士买", "修士交易", "逛摊位", "看摊位", "trade with", "buy "))) {
            String query = extractAfter(input, List.of("跟修士买", "找修士买", "去买", "买一颗", "买个", "买点", "买些", "采购", "buy "));
            if (query.equals("东西") || query.equals("交易")) {
                query = "";
            }
            return decision(
                    query.isEmpty()
                            ? AiLocale.tr(zh, "我去探查一下附近修士和交易摊位卖什么好东西！", "Scanning nearby cultivators and stalls!")
                            : AiLocale.tr(zh, "好，我去找附近修士或摊位采购「" + query + "」！", "Going to buy " + query + "!"),
                    query.isEmpty() ? "xx:trade" : "xx:trade:" + query,
                    errorSummary);
        }

        // 7D. Spirit Plant Farming
        if (containsAny(input, List.of("收灵草", "采灵草", "收灵植", "打理灵田", "种灵草", "灵田", "harvest herbs", "farm spirit"))) {
            String target = input.contains("种灵草") ? "xx:farm:plant" : "xx:farm";
            return decision(
                    AiLocale.tr(zh, "好，我去打理附近灵田，采收成熟灵草并补种！", "Tending the nearby spirit herb garden!"),
                    target,
                    errorSummary);
        }

        // 7E. Sect Task Board & Sect Sync
        if (containsAny(input, List.of(
                "宗门任务", "任务板", "交宗门任务", "接宗门任务", "去任务板", "做宗门任务", "看任务板", "查看任务板", "宗门悬赏",
                "sect task", "task board", "sect board"))) {
            boolean listOnly = containsAny(input, List.of("看任务板", "查看任务板", "任务列表", "有哪些任务", "list task"));
            String query = listOnly ? "list" : extractAfter(input, List.of("交宗门任务", "接宗门任务", "做宗门任务", "宗门任务", "任务板", "sect task "));
            if (query.equals("列表") || query.equals("清单")) {
                query = "list";
            }
            return decision(
                    listOnly
                            ? AiLocale.tr(zh, "我去宗门任务板看看有哪些挂单悬赏！", "Checking the sect task board!")
                            : AiLocale.tr(zh, "好，我去宗门任务板自动交付凑齐材料的任务并接取新悬赏！", "Heading to the sect task board to accept and turn in tasks!"),
                    query.isEmpty() ? "xx:sect_task" : "xx:sect_task:" + query,
                    errorSummary);
        }
        if (containsAny(input, List.of("加入宗门", "入宗", "同步宗门", "宗门状态", "join sect"))) {
            return decision(
                    AiLocale.tr(zh, "我来检查并同步加入你所在的宗门！", "Syncing into your sect now!"),
                    "xx:sect",
                    errorSummary);
        }

        // 7F. Realm-Gated Sword Flight & Natal Sword
        if (containsAny(input, List.of("收剑", "落地", "降落", "别飞", "停止御剑", "stop flying", "land"))) {
            return decision(
                    AiLocale.tr(zh, "好，我这就收剑降落！", "Landing from sword flight now!"),
                    "xx:fly:stop",
                    errorSummary);
        }
        if (containsAny(input, List.of("御剑", "御剑飞行", "飞起来", "起飞", "sword flight", "fly with me"))) {
            return decision(
                    AiLocale.tr(zh, "让我检查境界与佩剑，准备御剑升空！", "Checking realm and sword to launch sword flight!"),
                    "xx:fly",
                    errorSummary);
        }
        if (containsAny(input, List.of("本命剑", "本命飞剑", "温养飞剑", "绑定飞剑", "natal sword"))) {
            return decision(
                    AiLocale.tr(zh, "我来检查《本命剑诀》和本命飞剑的温养绑定状态！", "Checking Natal Sword art and bonding!"),
                    "xx:sword",
                    errorSummary);
        }

        // 7G. Smart Gather & Craft
        if (containsAny(input, List.of("收集材料做", "凑材料做", "自动收集合成", "gather and craft"))) {
            String query = extractAfter(input, List.of("收集材料做", "凑材料做", "自动收集合成", "gather and craft "));
            if (!query.isEmpty()) {
                return decision(
                        AiLocale.tr(zh, "好，我来核算「" + query + "」的配方，缺材料就自己去买或采！", "Planning and gathering for " + query + "!"),
                        "xx:gather:" + query,
                        errorSummary);
            }
        }

        // 7H. Combat Stance & Channel-A Targeted Material Hunting
        if (containsAny(input, List.of(
                "保守姿态", "保守保命", "别乱打怪", "不要乱打怪", "别主动打怪", "别惹怪", "谨慎点",
                "defensive stance", "passive stance"))) {
            return decision(
                    AiLocale.tr(zh, "明白！已切换为「保守保命」姿态，绝不主动惹野怪，血量低于45%立刻撤退保命！",
                            "Switching to defensive stance!"),
                    "xx:stance:defensive",
                    errorSummary);
        }
        if (containsAny(input, List.of("均衡护道", "均衡姿态", "正常姿态", "balanced stance"))) {
            return decision(
                    AiLocale.tr(zh, "明白！已切换为「均衡护道」姿态，不惹高危强敌，残血自动开盾撤退！",
                            "Switching to balanced stance!"),
                    "xx:stance:balanced",
                    errorSummary);
        }
        if (containsAny(input, List.of("主动清怪", "主动姿态", "激进姿态", "aggressive stance"))) {
            return decision(
                    AiLocale.tr(zh, "好！已切换为「主动清怪」姿态（仍会保留残血保命撤退和强敌风筝）！",
                            "Switching to aggressive stance!"),
                    "xx:stance:aggressive",
                    errorSummary);
        }
        if (containsAny(input, List.of("去刷", "刷点", "狩猎", "去猎杀", "猎杀", "hunt "))) {
            String target = extractAfter(input, List.of("去刷", "刷点", "去猎杀", "猎杀", "狩猎", "hunt "));
            if (!target.isEmpty() && !target.contains("好感")) {
                return decision(
                        AiLocale.tr(zh, "好，我这就去狩猎「" + target + "」收集材料（打不过的强敌会先提醒你）！",
                                "Hunting " + target + " for materials!"),
                        "xx:hunt:" + target,
                        errorSummary);
            }
        }

        // 8. Talisman drawing
        if (containsAny(input, List.of("画符", "绘符", "制符", "符箓", "draw talisman", "craft talisman", "make talisman"))) {
            String preset = detectTalismanPreset(input);
            String target = preset.isEmpty() ? "xx:talisman" : "xx:talisman:" + preset;
            return decision(
                    AiLocale.tr(zh, "我去画符台铺好符纸朱砂，这就开始绘符！", "Heading to the talisman table to draw talismans!"),
                    target,
                    errorSummary);
        }

        // 9. Formation management
        if (containsAny(input, List.of("绑令牌", "绑定令牌", "绑定宗门令", "bind token", "link sect token"))) {
            return decision(
                    AiLocale.tr(zh, "我去把宗门令牌绑定到附近的阵盘上！", "Going to bind the sect token to the nearby formation plate!"),
                    "xx:formation:bind",
                    errorSummary);
        }
        if (containsAny(input, List.of("充灵石", "阵盘充能", "给阵法充能", "补阵法灵气", "supply formation", "charge formation"))) {
            return decision(
                    AiLocale.tr(zh, "我这就去用灵石给阵盘补充灵气！", "Going to supply spirit stones to the formation plate!"),
                    "xx:formation:supply",
                    errorSummary);
        }
        if (containsAny(input, List.of("摆阵", "布阵", "放阵盘", "设阵", "setup formation", "place formation"))) {
            return decision(
                    AiLocale.tr(zh, "好，我来放置阵盘并连接周围阵旗！", "Setting up the formation plate and linking nearby flags!"),
                    "xx:formation:setup",
                    errorSummary);
        }
        if (containsAny(input, List.of("开阵", "开启阵法", "激活阵法", "开护宗大阵", "开聚灵阵", "activate formation", "turn on formation"))) {
            return decision(
                    AiLocale.tr(zh, "我这就去激活阵盘，并把你设为阵主避免误拦！", "Activating the formation with you as the owner!"),
                    "xx:formation:on",
                    errorSummary);
        }
        if (containsAny(input, List.of("查阵", "查看阵法", "阵盘状态", "检查阵法", "inspect formation", "check formation"))) {
            return decision(
                    AiLocale.tr(zh, "我去查看一下附近阵盘的状态！", "Checking the nearby formation plate status!"),
                    "xx:formation:inspect",
                    errorSummary);
        }

        // 10. Consume pill / spirit stone
        if (containsAny(input, List.of(
                "吃丹", "服丹", "嗑丹", "嗑药", "吃药", "服用丹药", "吃灵石", "补灵气", "回灵",
                "eat pill", "take pill", "consume pill", "use spirit stone"))) {
            String query = extractAfter(input, List.of("服用", "吃一颗", "吃个", "吃", "服", "take pill ", "eat pill "));
            String target = query.isEmpty() ? "xx:pill" : "xx:pill:" + query;
            return decision(
                    AiLocale.tr(zh, "好，我从背包里找合适的丹药服下！", "Taking a suitable pill from my bag!"),
                    target,
                    errorSummary);
        }

        // 11. Cast spell
        if (containsAny(input, List.of(
                "放法术", "施法", "用法术", "放技能", "放个法术", "火球术", "冰枪", "剑气", "掌心雷",
                "cast spell", "use spell"))) {
            String query = extractAfter(input, List.of("施放", "施展", "放个", "放", "用", "cast spell ", "use spell "));
            String target = query.isEmpty() ? "xx:spell" : "xx:spell:" + query;
            return decision(
                    AiLocale.tr(zh, "看我施展修仙法术！", "Casting a cultivation spell!"),
                    target,
                    errorSummary);
        }

        // 12. Inspect cultivation status
        if (containsAny(input, List.of(
                "修仙状态", "查看修为", "什么境界", "修为多少", "灵根是什么", "看看修为",
                "cultivation status", "my realm", "check cultivation"))) {
            return decision(
                    AiLocale.tr(zh, "我来查看一下我们现在的修为和周围修仙设施！", "Inspecting our cultivation stats and nearby facilities!"),
                    "xx:inspect",
                    errorSummary);
        }

        return null;
    }

    private static AiDecision matchSquadDelegation(String input, String errorSummary, boolean zh) {
        // Group orders: "全队打坐", "大家去打坐", "全队护卫", "全队跟随", "全队保守", "全队开沉淀", "全队淘书"
        String groupPrefix = null;
        for (String p : List.of("全队", "全体", "大家都", "大家去", "大家", "所有人都", "所有人去", "所有人", "队友们")) {
            if (input.startsWith(p) || input.contains("让" + p)) {
                groupPrefix = p;
                break;
            }
        }
        if (groupPrefix != null) {
            int idx = input.indexOf(groupPrefix);
            String tail = input.substring(idx + groupPrefix.length()).strip();
            String sub = parseNaturalSubOrder(tail);
            if (!sub.isEmpty()) {
                return decision(
                        AiLocale.tr(zh, "明白！我这就传达给全队执行！", "Relaying that order to the whole squad!"),
                        "xx:squad:all=" + sub,
                        errorSummary);
            }
        }

        // Named delegation: "让哈吉米去打坐", "叫哈吉米护卫", "派哈吉米收灵草"
        for (String lead : List.of("让", "叫", "派", "安排")) {
            int idx = input.indexOf(lead);
            if (idx < 0 || idx > 6) {
                continue;
            }
            String rest = input.substring(idx + lead.length()).strip();
            if (rest.length() < 3) {
                continue;
            }
            for (String splitter : List.of("去", "开始", "切换", "切", "打开", "开启", "关闭", "帮忙", "帮我")) {
                int sIdx = rest.indexOf(splitter);
                if (sIdx >= 1 && sIdx <= 10) {
                    String targetName = rest.substring(0, sIdx).strip();
                    String actionPart = rest.substring(sIdx).strip();
                    if (targetName.isEmpty() || targetName.equals("我") || targetName.equals("你")) {
                        continue;
                    }
                    String sub = parseNaturalSubOrder(actionPart);
                    if (!sub.isEmpty()) {
                        return decision(
                                AiLocale.tr(zh, "好，我这就安排「" + targetName + "」去执行！",
                                        "Assigning " + targetName + " right away!"),
                                "xx:squad:" + targetName + "=" + sub,
                                errorSummary);
                    }
                }
            }
        }
        return null;
    }

    private static String parseNaturalSubOrder(String tail) {
        if (tail == null || tail.isBlank()) {
            return "";
        }
        if (containsAny(tail, List.of("停止打坐", "别打坐", "起身", "收功"))) return "meditate:stop";
        if (containsAny(tail, List.of("打坐", "修炼", "蒲团"))) return "meditate";
        if (containsAny(tail, List.of("突破", "渡劫", "破境"))) return "breakthrough";
        if (containsAny(tail, List.of("炼丹"))) return "refine";
        if (containsAny(tail, List.of("炼器"))) return "forge";
        if (containsAny(tail, List.of("灵草", "灵田", "灵植"))) return "farm";
        if (containsAny(tail, List.of("宗门淘书", "宗门换功法"))) return "sect_shop";
        if (containsAny(tail, List.of("宗门任务", "任务板"))) return "sect_task";
        if (containsAny(tail, List.of("画符"))) return "talisman";
        if (containsAny(tail, List.of("服丹", "吃丹", "嗑丹"))) return "pill";
        if (containsAny(tail, List.of("护卫", "保护"))) return "defend";
        if (containsAny(tail, List.of("跟随", "过来", "集合"))) return "follow";
        if (containsAny(tail, List.of("待命", "休息"))) return "rest";
        if (containsAny(tail, List.of("整理箱子"))) return "organize";
        if (containsAny(tail, List.of("保守"))) return "stance:defensive";
        if (containsAny(tail, List.of("主动清怪", "主动姿态"))) return "stance:aggressive";
        if (containsAny(tail, List.of("均衡姿态", "均衡护道"))) return "stance:balanced";
        if (containsAny(tail, List.of("关闭沉淀", "关沉淀"))) return "sediment:off";
        if (containsAny(tail, List.of("开沉淀", "开启沉淀", "自动沉淀"))) return "sediment:on";
        if (containsAny(tail, List.of("沉淀"))) return "sediment:now";
        if (containsAny(tail, List.of("穿装", "换装"))) return "equip";
        if (containsAny(tail, List.of("参悟", "学功法"))) return "study";
        if (containsAny(tail, List.of("宝箱", "奖励箱", "摸箱", "探宝"))) return "loot";
        if (containsAny(tail, List.of("存箱", "归仓", "清包", "存战利品"))) return "stash";
        if (tail.contains("刷") && !tail.contains("好感")) {
            String mob = extractAfter(tail, List.of("去刷", "刷点", "刷"));
            if (!mob.isEmpty()) {
                return "hunt:" + mob;
            }
        }
        return "";
    }

    private static AiDecision decision(String reply, String target, String errorSummary) {
        return new AiDecision(
                reply,
                AiActionCommand.target(AiActionCommand.ActionType.INTERACT_BLOCK, target),
                true,
                errorSummary);
    }

    private static boolean containsAny(String input, List<String> phrases) {
        for (String phrase : phrases) {
            if (input.contains(phrase)) {
                return true;
            }
        }
        return false;
    }

    private static String extractAfter(String input, List<String> prefixes) {
        for (String prefix : prefixes) {
            int idx = input.indexOf(prefix);
            if (idx >= 0) {
                String tail = input.substring(idx + prefix.length())
                        .replaceAll("^(一下|一颗|一粒|一份|一炉|个|点|丹药|丹|法术|术|\\s)+", "")
                        .replaceAll("[。！？!?,，.～~\\s吧呀啊哦啦]+$", "")
                        .strip();
                if (!tail.isEmpty() && tail.length() <= 32) {
                    return tail;
                }
            }
        }
        return "";
    }

    private static String detectTalismanPreset(String input) {
        if (input.contains("雷") || input.contains("lightning") || input.contains("thunder")) {
            return "lightning";
        }
        if (input.contains("冰") || input.contains("剑") || input.contains("ice")) {
            return "ice_sword";
        }
        if (input.contains("回春") || input.contains("治疗") || input.contains("疗伤") || input.contains("heal") || input.contains("regen")) {
            return "regeneration";
        }
        if (input.contains("神行") || input.contains("加速") || input.contains("swift") || input.contains("speed")) {
            return "swiftness";
        }
        if (input.contains("爆") || input.contains("炸") || input.contains("explosion")) {
            return "explosion";
        }
        if (input.contains("盾") || input.contains("护") || input.contains("shield")) {
            return "shield";
        }
        if (input.contains("火") || input.contains("fire")) {
            return "fireball";
        }
        return "";
    }
}
