# Public release audit, part 2: feature inventory and module map

Issue #1626, Phase 1. Read-only. Source of truth: `Joshymc.onEnable()` (`Joshymc.kt:524-893`),
`CommandManager.registerAll()`, `ListenerManager.registerAll()`, `config.yml > features`.

**What "works" means here.** Every system below is compiled into the current build and ran on
JoshyMC's production servers; many have a Bukkit-free check task under `scripts/`
(`./gradlew -I scripts/<x>.init.gradle.kts <x>Check`, 156 init scripts, there is no
`src/test`). This audit did **not** start a server, so "works" is not a fresh runtime
verification. Phase 11 has to do that on a clean Paper install.

## 1. How enable/disable works today

There are three mechanisms, and none of them is a general module system:

1. **`features.<name>` flags** (`config.yml:26-59`, read by `Joshymc.isFeatureEnabled`,
   `Joshymc.kt:124`). Missing key = **enabled**. 30 flags. A disabled flag usually skips the
   manager's `start()`, so its tasks don't run. But:
   - the manager object is still constructed (every manager is built unconditionally,
     `Joshymc.kt:582-727`);
   - **listeners are not gated**: `ListenerManager` registers its ~141 listeners with no
     feature checks (only `GamemodeScopedListeners` for the gamemode lock);
   - **commands stay registered** in `plugin.yml` (206 commands). Only `/market` skips its
     executor (`CommandManager.kt:671`); about 14 executors check the flag themselves and say
     "disabled" (`CasinoCommand`, `GiftCommand`, `GiveawayCommand`, ...). The rest either work
     against an unstarted manager or print the plugin.yml usage line. They still show in tab
     completion.
2. **Gamemode hosting** (`gamemode-lock.server-gamemode`, `NetworkIdentityManager`,
   `DedicatedServer`). Every Lifesteal manager does nothing unless Lifesteal is hosted, and
   on a dedicated Lifesteal server the `DedicatedServerFeatures.SURVIVAL_ONLY` flags are forced
   off. This is the closest thing to a "profile" switch and it already works both ways.
3. **Per-system `enabled:` keys** inside their own sections or files (`voting.enabled`,
   `announcements.enabled`, `rotating-bossbar.enabled`, `auto-restart.enabled`,
   `lifesteal.yml > ranked-team-wars.enabled`, `advent-calendar.yml > enabled`, `chat.anti-spam`,
   `network.enabled`, ...). Inconsistent naming and placement.

Everything not covered by 1-3 **cannot be disabled**: economy, claims, homes, warps, TPA, RTP,
kits, crates, auction house, sign shops, `/shop`, vaults, teams (Survival), ranks, chat tags,
cosmetics, scoreboard sidebar, tab, punishments, staff tools, settings, playtime, AFK, combat
tag, spawn world, end manager, lag cleaner, the resource pack, Discord manager (it only stays
idle without a token).

## 2. Inventory

Columns: **Flag** = can be switched off today (`f:` = `features.*`, `k:` = other key,
`gm` = only runs where that gamemode is hosted, `—` = no). **Deps** = other JoshyMC systems it
needs. **Ext** = other plugins. **DB** = writes SQLite tables. **JMC** = JoshyMC-specific
assumptions worth fixing (see part 1 for the details).

### Core / foundation (always on, should stay always on)

| System | Main code | Flag | Ext | DB | Notes |
|---|---|---|---|---|---|
| Database (data.db + player DB) | `DatabaseManager`, `PlayerDatabaseManager` | — | — | yes | SQLite only, see part 3 |
| Messages / prefix | `CommunicationsManager`, `util/Msg` | — | — | — | prefix configurable (`prefix`), default "SERVER »" |
| Settings GUI | `SettingsManager` | — | — | yes | |
| GUI framework | `gui/GuiManager`, `GuiStyle` | — | — | — | |
| Player lookup / heads | `PlayerResolver`, `PlayerHeadManager` | — | — | yes | Mojang session server for heads |
| Custom items / recipes | `ItemManager`, `RecipeManager` | — | — | — | items need the resource pack to look right |
| Gamemode isolation | `GamemodeLockManager`, `gamemode/*` | k: `gamemode-lock` | — | yes | |
| Network identity / transfers | `NetworkIdentityManager`, `TransferManager` | k: `network.enabled` (off) | Velocity (only when on) | — | standalone by default: good |
| Shutdown sequence | `lifecycle/ShutdownSequence` | — | — | — | |

### Proposed public modules vs. what exists

| Proposed module (issue) | Real systems | Flag today | Deps | Ext | JMC assumptions |
|---|---|---|---|---|---|
| economy | `EconomyManager` (`economy`), `CreditsManager` (premium currency), `/pay`, `/baltop`, `/eco`, `/credits`, `CurrencyNamesManager` | — | DB | **no Vault provider**: other plugins can't see balances | currency names configurable (#1620) |
| ranks | `RankManager`, `DonorTiers`, `StaffRankManager`, `LifestealRankManager`, rank vouchers, `/freerank` | — | economy (vouchers), LuckPerms | **LuckPerms required** for any rank change | donor ladder + staff hierarchy are code (`DonorTiers`, `StaffRank`) |
| kits | `KitManager`, `kits.yml` | — | items | — | shipped kits are JoshyMC's |
| crates | `CrateManager`, `crate/*`, `CrateEditorCommand`, keys, models, animations | — | items, purchase queue, vouchers, resource pack (models, optional) | — | shipped crates/models are JoshyMC's monthly ones |
| lootboxes | `LootboxManager` | f: `lootboxes` | purchase queue, items | — | ships no live rewards (good) |
| cosmetics | trails, kill effects (f: `kill-effects`), join effects, glow, emotes, gadgets, chat colors, nicks, back cosmetics (f: `back-cosmetics`), chat tags (`ChatTagManager`, `tags.yml`) | partial | resource pack (back cosmetics) | — | 15 special tags are JoshyMC-themed |
| custom-items | ItemManager + ~100 item classes, custom enchants (f: `custom-enchants`), talismans (f), fishing (f: `custom-fishing`), spawners, beacon potions, furniture | partial | resource pack | Geyser optional (`BedrockPackManager`, f: `bedrock-pack`) | seasonal items are JoshyMC's |
| resource-pack | `ResourcePackManager` | **—** | — | — | always required; see part 4 |
| homes / warps / teleportation | `WarpManager`, `/home`, `/pwarp`, `/spawn`, `/rtp`, TPA, `/back`, `CombatTeleportGuard` | — | combat | — | world names (`spawn`, `afk`, `dungeon`) in RTP/spawn |
| auction-house | `AuctionManager`, `/ah` | — | economy, Overflow | — | |
| buy-orders | `OrderManager`, `/orders` | f: `orders` | economy, Overflow | — | |
| shops | `ServerShopManager` (`shop.yml`), `SellPriceManager` (`sell-prices.yml`), `SignShopManager`, `MarketManager` (f: `market`), `StockMarketManager`, Candy Shop (f), Event Shop (f), Credit Shop | partial | economy | — | |
| claims | `ClaimManager`, `ClaimProtectionListener` | **—** | DB | WorldGuard optional (furniture build checks) | default blocked worlds `resource/spawn/afk` |
| quests | `QuestCycleManager` (f: `quests`), `EventQuestManager` (f: `event-quests`), `MilestoneManager` (f: `milestones`), `LifestealQuestManager` (gm) | yes | economy, crates | — | |
| achievements | Lifesteal profiles/achievements only (`LifestealProfileManager`, gm) | gm | Lifesteal | — | no Survival achievements system exists |
| leaderboards | `LeaderboardManager` (holograms), `/baltop`, `/playtimetop`, Lifesteal ranked boards | — | holograms | — | |
| events | `EventManager` + `communityevent/*` (hosted Spleef/Sumo/Sharks/CPvP/Mob Waves, results, rewards) | — | purchase queue, event world | — | needs an existing event world (never creates one, good) |
| staff-tools | punishments (`PunishmentManager`, `RulePunishManager`, `punish-rules.yml`), `/admin`, Mod Mode, vanish, freeze, staff chat, alts, anti-dupe, anticheat (f: `anticheat`) + Grim bridge | partial | LuckPerms (staff ranks) | Grim optional | 73 rules are JoshyMC's rulebook |
| survival | everything Survival-scoped (`GamemodeAssignments` SURVIVAL) | via `server-gamemode` | | | |
| lifesteal | hearts, teams, combat NPC, progression, bank, bounties, social, quests, profiles, ranks, kits | gm | economy | — | config in `lifesteal*.yml`, already validated |
| ranked-pvp | `LifestealRankedManager`, queue, rating, stats | gm + `ranked-team-wars.enabled` (off) | Lifesteal teams, hearts | — | Lifesteal only; no Survival ranked |

### Systems the issue's list doesn't name

| System | Flag | Notes |
|---|---|---|
| Discord bridge, linking, punishment forum, alerts, update highlights | idle without token | JDA shaded; primary-server only |
| Voting (`VoteManager`, Votifier) | f: `voting` + `voting.enabled` | **on by default**, see part 1 S1 |
| Casino (coinflip, mines, roulette, crash, towers) | f: `casino`, `coinflip` | real-money-like gambling with in-game currency; public owners may want it off by default |
| Giveaways, gifts | f | |
| Chat games | f: `chat-games` | |
| Kill streaks / login streaks | f | |
| Mob stacking | f: `mob-stacking` (off) | |
| Arenas, Build PvP, portals, NPCs | f: `arenas`, `portals`, `npcs` (off); Build PvP — | Build PvP has no flag |
| Resource world | f: `resource-world` | creates/regenerates a world |
| Spawn world, End manager, End gateway beams, dungeon/pvp worlds | — | auto-creates `pvp` + `dungeon` on Survival |
| AFK system + rewards | — | |
| Playtime | — | |
| Scoreboard sidebar, tab, MOTD, welcome, announcements, rotating bossbar | announcement/bossbar have `enabled` | JoshyMC text by default |
| Lag cleaner, recipe blocker, mob visibility, auto-restart | auto-restart `enabled` (**on**) | |
| Tutorial | — | texts in `tutorial-walkthrough.yml` |
| Advent calendar | k: `advent-calendar.yml > enabled` | seasonal |
| Store fulfillment (`/purchase`) | — | console-only, generic |
| Flight time / fly vouchers | — | LuckPerms required |
| Stuck recovery | f: `stuck-recovery` | |
| Resurge / boosters / mutations / fake base | — | Survival-specific mechanics |

## 3. Plugin dependencies

`plugin.yml` declares **no** `depend`/`softdepend`, only `loadbefore: [Geyser-Spigot]`.
Integrations are detected at runtime:

| Plugin | How | Needed for | Without it |
|---|---|---|---|
| LuckPerms | `isPluginEnabled("LuckPerms")` + reflection, console `lp` commands | ranks, donor tiers, Discord verified group, fly vouchers, `/flytime`, staff rank detection | rank grants fail/pend; vouchers can't redeem; staff rank falls back to ops/records |
| WorldGuard | reflection (`util/WorldGuardBuild`, `SpawnWorldManager`) | furniture build checks, spawn region flags | owner/admin-only furniture edits |
| Geyser / Floodgate | `getPlugin`, reflection | Bedrock pack, Bedrock detection | Java-only features |
| GrimAC | `getPlugin("GrimAC")` | anticheat flags in `/admin` | internal checks only |
| Velocity | plugin messaging | `/lobby`, `/survival`, `/lifesteal` | off by default |
| Vault | **not supported** | — | shops/other plugins can't use JoshyMC money |
| PlaceholderAPI | **not supported** | — | no `%joshymc_...%` placeholders |

Missing Vault and PlaceholderAPI support is the biggest compatibility gap for a public
"replace dozens of plugins" release: owners will still run other plugins that expect them.

## 4. Gaps against Phase 2 requirements

| Requirement | Status |
|---|---|
| Each module can be disabled | ~30 of ~60 systems |
| Dependencies validated automatically | no (manual ordering in `onEnable`, comments only) |
| Disabled modules register no listeners/tasks | tasks mostly yes, listeners no |
| Disabled modules expose no unusable commands | no (except `/market`) |
| Shared services stay available | yes (managers are always constructed) |
| Invalid config warnings | per-system parsers do this well (Lifesteal, crates, sell catalog, lootboxes); `features.*` typos are silently ignored |
| Module changes never delete data | yes: no code path drops tables on disable |
| Not forcibly enabled silently | dedicated-server forcing is logged (`/jgamemode info`); `isFeatureEnabled` defaults missing keys to **true** |
