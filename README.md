# AI Companion × Xiaoxiang Cultivation Bridge (`aicompanion_xiaoxiang`)

A Minecraft **1.20.1 (Forge 47.x)** bridge mod connecting **AI Companion** (LLM co-op AI players & offline maids) with **Xiaoxiang Cultivation World (`xiaoxiang_cultivation`)** and cultivation modpacks.

> **Security Note**: This repository contains **source code only**. No API keys, tokens, save files, or third-party mod JARs are included.

## Features

### 1. Cultivation World Integration
- **Cultivation Perception (`XiaoxiangSensoryBridge`)**: Feeds the AI companion's & player's realm, cultivation progress, qi, spirit root, alchemy rank, learned active spells, nearby cultivation facilities (alchemy/refining furnaces, formation plates, talisman tables, spirit veins), inventory supplies, and non-overworld dimension hints into the LLM sensory snapshot.
- **Cultivation Action Execution (`XiaoxiangActionHandler`)**:
  - `xx:meditate` / `xx:meditate:stop` — Meditate to absorb qi and gain cultivation progress.
  - `xx:breakthrough` — Attempt realm breakthrough when progress is full.
  - `xx:refine` / `xx:refine:<pill>` / `xx:refine:collect` — Collect pills, supply spirit stones, load ingredients, and start alchemy refining.
  - `xx:talisman` / `xx:talisman:<type>` — Replenish paper/cinnabar and craft talismans at a Talisman Table.
  - `xx:formation:<inspect|on|off|supply|bind|setup>` — Manage formation plates and flags while always assigning the human teammate as owner.
  - `xx:pill` / `xx:pill:<name>` — Consume healing, qi, or cultivation pills / spirit stones.
  - `xx:spell` / `xx:spell:<name>` — Cast learned active cultivation spells (plus automatic spell/pill weaving in combat via `XiaoxiangCombatBridge`).
  - `xx:autobuild` — Auto-complete nearby alchemy or refining furnace structures from bag materials.
  - `xx:inspect` — Report cultivation stats and nearby facilities.
- **Offline Rule Matching (`XiaoxiangRuleMatcher`)**: Natural Chinese/English chat instructions work even in offline mode.

### 2. Cross-Dimension Follow & Roster Management UI
- **Automatic Cross-Dimension Following (`CultivationCompanionGuards`)**: Automatically pulls owned AI companions across cultivation dimensions (e.g., `difu`, sect realms, secret realms, nether, end, overworld) after dimension transitions or cross-dimension respawns, with safe landing fallback and cooldown protection.
- **Direct Teleport-to-Me & Roster Manager (`CompanionRosterScreen`)**:
  - Added quick toolbar inside AI Companion's dialog screen (`到我身边` / `人员管理` / `打坐修炼` / `打开背包`) plus a Pause menu shortcut (`伙伴人员管理`).
  - View all configured companions (up to 12 slots): status, 3D persona skin, cultivation realm, HP, active task, distance/dimension.
  - 1-click **Teleport to Me** (per companion or all at once, cross-dimension supported).
  - 1-click **Add New Companion**: reuse your primary API slot (no need to re-enter API keys) or configure a custom API, choose any of the 12 core 3D anime skins, set a custom name, and pick a role/personality preset.
  - Edit name/skin/prompt, sleep/wake extra companions (preserving inventory & cultivation data), open chat/backpack, or remove slots.

### 3. Modpack Conflict Guards
- **Origin & StarterKit Guards**: Automatically initializes `AiPlayerEntity` cultivation identity/spirit root, strips reincarnation fate plates, and clears invulnerability locks.
- **PlayerRevive Compatibility (`PlayerReviveGuardMixin`)**: Prevents simulated `AiPlayerEntity` companions from getting stuck in bleeding-out revive states (conditionally loaded only when `PlayerRevive` is present).
- **Formation Passage (`FormationPassageMixin`)**: Allows owned AI companions to pass through their owner's sect protection dome barriers.
- **HUD Overlap Offset (`HudOverlayOffsetMixin`)**: Repositions the AI Companion tracker HUD to avoid colliding with top-right minimaps (e.g. Xaero's Minimap).

## Commands
- `/xxai roster` or `/xxai ui` — Open the Companion Roster Management screen.
- `/xxai tp` or `/xxai recall` — Teleport all active companions directly to your side.
- `/xxai tp <name>` — Teleport a specific companion by name to your side.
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
