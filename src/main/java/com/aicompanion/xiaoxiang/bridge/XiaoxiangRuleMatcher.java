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
