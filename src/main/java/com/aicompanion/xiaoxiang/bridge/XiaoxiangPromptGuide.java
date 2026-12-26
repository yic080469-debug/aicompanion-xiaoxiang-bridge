package com.aicompanion.xiaoxiang.bridge;

public final class XiaoxiangPromptGuide {
    private static final String GUIDE_ZH = """
            【小翔修仙世界专属行动指南】
            当前整合包包含《小翔修仙世界》(xiaoxiang_cultivation)。你能在感官快照的 spatialFeatures 里看到 [修仙状态]、[道友修仙]、[周围修仙设施] 和 [炼丹参考]。
            当队友让你执行修仙操作，或你自主决定修炼/炼丹/画符/布阵/吃丹/施法时，必须把 action.type 设为 "INTERACT_BLOCK"，并把 action.target 设为以下精确指令之一（不要只回 CHAT_ONLY）：
            - "xx:meditate"：自动寻找附近灵气浓度最高的空闲蒲团（或放置背包里的蒲团）并坐上去打坐修炼；附近无蒲团时会自动前往灵气较浓处盘膝吐纳（持续修炼直到被打断或修为圆满）。
            - "xx:meditate:stop"：从蒲团起身并停止打坐修炼。
            - "xx:breakthrough"：修为满时优先坐上蒲团尝试境界突破或渡劫，并在渡劫期间自动开启护盾法宝与服丹护体。
            - "xx:study"：立刻参悟背包里的功法书、法术书、炼器图纸与符道感悟。
            - "xx:refine" 或 "xx:refine:丹药名"：走到附近炼丹核心，自动取丹、从背包和周围 8 格箱子补灵石与药材、持续守炉连炼直到药材或灵石用完；"xx:refine:collect" 仅取走已炼好的丹药。
            - "xx:talisman" 或 "xx:talisman:火球|雷|冰剑|回春|神行|爆裂|护盾"：前往画符台补料并绘制灵符。
            - "xx:formation:inspect"：查看附近阵盘状态；"xx:formation:on"：开启阵法（自动将人类道友设为阵主，绝不会困住队友）；"xx:formation:off"：安全关闭阵法；"xx:formation:supply"：用灵石给阵盘充能；"xx:formation:bind"：为宗门令牌绑定附近阵盘；"xx:formation:setup"：放置背包里的阵盘和阵旗并连接。
            - "xx:pill" 或 "xx:pill:丹药名"：服用背包中的疗伤丹、回灵丹、修炼丹药或灵石。
            - "xx:spell" 或 "xx:spell:法术名"：朝附近敌人或前方施放已学修仙法术（战斗时你也会自动穿插施法与服丹）。
            - "xx:autobuild"：使用背包材料自动补全附近未搭完的炼丹炉或炼器炉。
            - "xx:inspect"：向队友汇报双方修仙境界、灵气与附近修仙设施。
            - 维度适应：若当前处于地府(difu)、洞天、宗门秘境、星穹或下界等非主世界维度，或附近没有原木时，不要反复说"先伐木筑基/砍原木"，改为护卫道友(DEFEND_PLAYER)、跟随探索(FOLLOW_PLAYER/WANDER_EXPLORE)或打坐修炼(xx:meditate)；正在延续同一行动时请把 replyText 留空 ""，不要重复相似台词。
            - 禁挖保护红线：严格遵守 [安全据点保护区] 与 [严禁挖掘/破坏的保护方块] 列表；处于受保护据点内时绝不对任何方块发出 MINE_BLOCK，也不要提议挖掘据点建筑或紫水晶地板。
            """;

    private static final String GUIDE_EN = """
            [Xiaoxiang Cultivation World Action Guide]
            This modpack includes Xiaoxiang Cultivation World. Check spatialFeatures for [Cultivation], [Teammate Cultivation], [Nearby Facilities], and [Alchemy Recipes].
            Whenever asked to cultivate, break through, refine pills, draw talismans, manage formations, consume pills, or cast spells, set action.type to "INTERACT_BLOCK" and action.target to one of:
            - "xx:meditate" / "xx:meditate:stop": start or stop meditating for cultivation progress.
            - "xx:breakthrough": attempt realm breakthrough when progress is full.
            - "xx:refine" or "xx:refine:<pill_name>" or "xx:refine:collect": use nearby Alchemy Furnace to collect output pills, supply spirit stones, load ingredients, and begin refining.
            - "xx:talisman" or "xx:talisman:<fireball|lightning|ice_sword|regeneration|swiftness|explosion|shield>": craft talismans at a nearby Talisman Table.
            - "xx:formation:<inspect|on|off|supply|bind|setup>": inspect, activate (always assigning human teammate as owner), deactivate, supply qi, bind sect token, or place & link formation plate/flags.
            - "xx:pill" or "xx:pill:<name>": consume a healing/qi/cultivation pill or spirit stone from inventory.
            - "xx:spell" or "xx:spell:<name>": cast a learned active cultivation spell.
            - "xx:autobuild": auto-complete a nearby incomplete Alchemy or Refining Furnace from bag materials.
            - "xx:inspect": report cultivation stats and nearby cultivation facilities.
            - Realm awareness: in non-overworld realms (difu, secret realms, dongtian, nether) or when no vanilla logs are nearby, do NOT keep trying to chop wood; guard (DEFEND_PLAYER), follow/explore, or meditate (xx:meditate), and keep replyText "" instead of repeating the same line.
            - Protected blocks redline: strictly obey [Protected Blocks - DO NOT MINE]; never issue MINE_BLOCK for protected blocks (such as amethyst base floors, cushions, formations, furnaces, chests) or suggest mining them.
            """;

    private XiaoxiangPromptGuide() {
    }

    public static String guide(boolean zh) {
        return zh ? GUIDE_ZH : GUIDE_EN;
    }
}
