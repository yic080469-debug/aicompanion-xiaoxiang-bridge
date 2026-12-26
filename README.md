# AI Companion × Xiaoxiang Cultivation Bridge (`aicompanion_xiaoxiang`)

A Minecraft **1.20.1 (Forge 47.x)** bridge mod connecting **AI Companion** (LLM co-op AI players & offline maids) with **Xiaoxiang Cultivation World (`xiaoxiang_cultivation`)** and cultivation modpacks.

> **Security Note**: This repository contains **source code only**. No API keys, tokens, save files, or third-party mod JARs are included.

## Features

### 1. Cultivation World Integration
- **Ambient Qi Density, Cushion Meditation & Tribulation Care (`XiaoxiangActionHandler`, `CushionMountGuardMixin`)**:
  - `xx:meditate` / `xx:meditate:stop` — Evaluates live ambient spirit Qi (`NaturalQiSpawner.localReading`), finds (or places from bag) the highest-Qi unoccupied `CushionBlock` (蒲团), mounts a real `SeatEntity` for full native meditation bonuses (`+10` attract range & `+10` efficiency), and cleanly dismounts on stop/combat/teleport.
  - `xx:breakthrough` — Prefers sitting on an unoccupied cushion, auto-consumes matching breakthrough pills (`聚气丹`/`筑基丹`/`结丹丹` etc.) from inventory when hidden-root locked or below safe odds, reports missing requirements & live success/pity odds directly to owner chat, and stays anchored with automatic bastion-shield activation & healing care throughout heavenly tribulation waves.
  - **Autonomous Breakthroughs (`CultivationCompanionGuards`, `XiaoxiangActionHandler`)**: When a companion's cultivation reaches 100%, minor realm breakthroughs trigger automatically (and resume cushion meditation afterward); major realm tribulations trigger automatically once odds are safe (≥ 60%), or proactively remind the owner with exact required pills and live probability.
  - `xx:study` — Automatically equips starter technique (`BASIC_MIND`) and studies `TechniqueBookItem`, `SpellBookItem`, `CustomSpellBookItem`, `RefiningBlueprintItem`, and `RuneInsightItem` from the companion's backpack.
  - `xx:refine` / `xx:refine:<pill>` / `xx:refine:collect` — Continuous tending & auto-batch alchemy: auto-completes furnace structures, collects finished pills (overflowing into nearby chests if the bag is full), pulls spirit stones and herbs from companion inventory, equipped Storage Bag, and nearby chests/barrels within 8 blocks, reports exact missing herbs if short, crafts up to 6 pills per batch, and automatically starts the next batch until materials run out.
  - `xx:forge` / `xx:forge:<item>` / `xx:forge:collect` — Continuous tending Refining Furnace (`RefiningCoreBlockEntity`): checks blueprint knowledge (`RefiningKnowledgeService`) & `RefiningRank`, pulls materials/spirit stones from bag, Storage Bag, and nearby chests, crafts weapons/treasures/armor, and reports exact missing materials or rank blockers.
  - `xx:trade` / `xx:trade:<item>` / `xx:sell` / `xx:gift` — Native Xiaoxiang economy: scans nearby Wandering Cultivators & Trading Stalls within 24 blocks, buys requested pills/herbs/manuals with spirit stones or favorability (`CultivatorInteractionService`, `TradingStallBlockEntity`), sells sundry loot for spirit stones (`SundryPricing`), and gifts favorite items to boost favorability.
  - `xx:craft:<item>` / `xx:gather:<item>` (+ upgraded `CRAFT_ITEM`) — Smart modded crafting across all Minecraft + modpack `RecipeType.CRAFTING` recipes, pulling from bag + Storage Bag + nearby chests, recursively crafting intermediate parts (depth ≤ 4), printing exact missing-material lists, and optionally auto-dispatching to buy/harvest/mine missing items.
  - `xx:farm` / `xx:farm:<herb>` — Spirit-plant & herb garden management (`SpiritPlantCropBlock`, `HerbCropBlock`, `LingjieCropBlock`, `MojieSpiritCrop`, and vanilla crops): harvests mature herbs, replants seeds automatically, and plants empty spirit fields.
  - `xx:sect` (+ passive sync) — Automatically registers AI companions into your Xiaoxiang Sect (`SectSavedData.joinPlayer`) to share sect blueprint knowledge and sect harmony.
  - `xx:fly` / `xx:fly:stop` / `xx:sword` — Strictly realm-gated native **Sword Flight** (`Spell.SWORD_FLIGHT`, unlocked at **Foundation Building / 筑基期** with sword + native Qi upkeep via `SwordFlightHandler`, automatically flying beside an airborne owner) and **Natal Sword** (`Technique.NATAL_SWORD_ART`, native bonding ritual & combat sortie via `NatalSwordBondService` / `NatalSwordSortieHandler`).
  - `xx:talisman` / `xx:talisman:<type>` — Replenish paper/cinnabar and craft talismans at a Talisman Table.
  - `xx:formation:<inspect|on|off|supply|bind|setup>` — Manage formation plates and flags while always assigning the human teammate as owner.
  - `xx:pill` / `xx:pill:<name>` — Consume healing, qi, or cultivation pills / spirit stones.
  - `xx:spell` / `xx:spell:<name>` — Cast learned active cultivation spells (plus automatic spell/pill weaving in combat via `XiaoxiangCombatBridge`).
  - `xx:autobuild` — Auto-complete nearby alchemy or refining furnace structures from bag materials.
  - `xx:inspect` — Report cultivation stats, ambient Qi density, and nearby facilities.
- **Cultivation Perception (`XiaoxiangSensoryBridge`)**: Feeds realm, progress, qi, spirit root, ambient Qi density (`orbs/s` + dominant element), absorption efficiency multiplier, cushion/tribulation status, alchemy rank, learned active spells, nearby cultivation facilities, inventory supplies, and non-overworld dimension hints into the LLM sensory snapshot.
- **Offline Rule Matching (`XiaoxiangRuleMatcher`)**: Natural Chinese/English chat instructions work even in offline mode.

### 2. Interactive Equipment, Cultivation Panel & Roster UI
- **Drag-and-Drop Companion Equipment Screen (`CompanionEquipmentMenu` / `CompanionEquipmentScreen`)**:
  - Live Minecraft container menu to inspect and swap BOTH **6 vanilla slots** (Helmet, Chestplate, Leggings, Boots, Mainhand, Offhand) AND **14 Xiaoxiang Cultivation equipment slots** (4 Treasures, 8 Accessories/Tokens, 1 Natal Treasure, 1 Storage Bag) directly with your own inventory, with Shift-click routing, unlock-state indicators, tooltips, and 1-click **Auto-Equip Best**.
- **Cultivation & Technique Loadout Panel (`CompanionRosterScreen`)**:
  - Visual realm progress & Qi bars, live breakthrough success rate & blocker/pill hints (e.g., hidden spirit root lock warnings), live ambient Qi density & cushion/tribulation status, equipment summary, 8 one-click cultivation buttons, paginated technique manager (left-click to equip/promote to main technique, Shift+click to unequip), and clickable spell casting.
- **Direct Teleport, Revive & Roster Manager (`CompanionRosterScreen`, `AiDialogScreenMixin`)**:
  - Quick toolbar inside AI Companion's `F6` dialog screen (`到我身边` / `查看装备` / `修仙面板` / `人员管理` / `打开背包`) plus Pause menu shortcut (`伙伴人员管理`).
  - Manage up to 12 companions: 1-click **Add New Companion** (reusing primary API or custom API, 12 core 3D anime skins, custom names, role presets), 1-click **Teleport / Revive**, sleep/wake, edit, and remove.

### 3. Survival, Revive & Modpack Conflict Guards
- **Permanent-Death Fix & Guardian Rescue (`AiPlayerReviveMixin`, `CultivationCompanionGuards`)**:
  - Sanitizes `Health` and `DeathTime` on `AiPlayerEntity` NBT load/save so `playerdata/<uuid>.dat` is never poisoned with `Health = 0.0`, automatically reviving previously dead companions on world load.
  - Intercepts lethal blows with a cultivation guardian-talisman rescue (full HP, brief invulnerability/resistance, safe recall beside owner, preserving inventory & cultivation; cleanly interrupts active tribulations if overwhelmed).
- **Bidirectional Friendly-Fire Immunity**: Owner, AI companions, and sibling AI companions cannot accidentally damage each other via melee, spells, projectiles, or explosions.
- **Cross-Dimension Follow & Difu/Soul-State Guards (`SoulStateGuardMixin`, `DifuTransferGuardMixin`)**: Prevents difu/soul-state recall loops and automatically pulls owned AI companions across cultivation dimensions.
- **Persistent Block & Base-Zone Protection (`ProtectedBlockStore`, `AiActionExecutorMixin`, `TerrainNavigationHelperMixin`)**:
  - Persists both forbidden block types and **protected base/safe zones** (center + dimension + radius, default 32 blocks) per world in `<world>/aicompanion/xiaoxiang_protected_blocks.json`.
  - Recognizes natural Chinese/English chat instructions in both public chat and the `F6` dialog: say `这里是据点，不能破坏` / `这里方圆50格不能挖` / `解除这里保护` to manage base zones, or `别挖紫水晶` / `可以挖紫水晶了` for specific blocks.
  - Inside a protected base zone, companions never mine or break any block (hard-blocked across `findMiningTarget`, `findTopsoilCoveringStone`, `tryStartExploreActivity`, `mine`, `stepExploreMining`, `matchesBlock`, and `TerrainNavigationHelper.isProtectedBlock`) while still meditating, refining pills, drawing talismans, using chests, and defending you normally.
- **Origin, StarterKit, PlayerRevive & Formation Guards**: Automatically initializes cultivation identity/spirit root, prevents `PlayerRevive` bleeding locks (`PlayerReviveGuardMixin`), allows passing owner's sect protection domes (`FormationPassageMixin`), and offsets HUD overlays to avoid colliding with minimaps and custom health/XP bars (`HudOverlayOffsetMixin`).

## Commands
- `/xxai roster` or `/xxai ui` — Open the Companion Roster Management screen.
- `/xxai cult` — Open the Cultivation & Technique Loadout panel directly.
- `/xxai equip [name]` — Open the live drag-and-drop Companion Equipment & Cultivation Gear screen.
- `/xxai qi` — Inspect local ambient spirit Qi density, nearby cushions, and companions' Qi absorption efficiency.
- `/xxai craft <item>` / `/xxai gather <item>` — Smart modded crafting (chest + storage bag + recursive intermediates + exact missing list / auto-gather).
- `/xxai trade [item]` / `/xxai sell [item]` — Scan nearby cultivators/stalls, buy items, or sell sundry loot for spirit stones.
- `/xxai forge [item]` — Continuous Refining Furnace crafting.
- `/xxai farm [herb]` — Harvest & replant nearby spirit plants and herbs.
- `/xxai sect` — Sync AI companions into your Xiaoxiang Sect.
- `/xxai fly` / `/xxai land` / `/xxai sword` — Realm-gated Sword Flight (Foundation Building+) and Natal Sword bonding.
- `/xxai protect [block]` — View or add blocks to the permanent AI no-mine protection list.
- `/xxai allow <block|all>` — Remove blocks from the permanent AI no-mine protection list.
- `/xxai zone` / `/xxai zone add [radius] [name]` / `/xxai zone remove [here|name|all]` — View, create, or remove permanent no-break base/safe zones.
- `/xxai revive` — Purge any dead companion state, revive all enabled companions at full HP, and recall them to your side.
- `/xxai tp [name]` or `/xxai recall` — Teleport active companions directly to your side.
- `/xxai study` — Trigger immediate studying of cultivation manuals/scrolls in companions' backpacks.
- `/xxai status` — Show cultivation stats and dimension of all owned companions.
- `/xxai cmd <action>` — Dispatch a `xx:*` cultivation action directly.
- `/xxai purgebarriers [radius]` — Audit and clean up orphaned formation dome barriers near you.

## Building from Source

### Prerequisites
- **JDK 17**
- **Gradle 8.8+** (or Gradle Wrapper)
- Local `compileOnly` dependency JARs placed in `libs/` (not distributed in this repo):
  - `libs/aicompanion-1.0.0.jar`
  - `libs/xiaoxiang_cultivation_api-0.3.377.jar`
  - `libs/playerrevive-2.0.31.jar`
  - `libs/creativecore-2.12.0.jar`

### Build Command
```bash
gradle build --no-daemon
```
The reobfuscated mod JAR will be output to `build/libs/aicompanion_xiaoxiang-1.0.0.jar`.

## License
MIT — see [LICENSE](LICENSE).
