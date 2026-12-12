# JoshyMC Core: public-readiness audit and roadmap

Issue #1626, **Phase 1 only** (read-only audit). No plugin code, config or build file was
changed. Audited commit: `main` @ `c507bea1` (v1.0.x, Paper 26.2).

| Part | Covers |
|---|---|
| [1. Security and hardcoded dependencies](01-security-and-hardcoded.md) | secrets + git history scan, security findings S1-S8, every JoshyMC address/link/world/port classified |
| [2. Features and modules](02-features-and-modules.md) | inventory of every system, what can be disabled today, plugin dependencies, Phase 2 gaps |
| [3. Data storage and performance](03-database-and-performance.md) | SQLite design, portability, schema versioning, main-thread DB use, tasks, listeners |
| [4. Resource pack, install, docs, packaging](04-resource-pack-install-docs-packaging.md) | pack delivery, first-install walkthrough, missing docs, build/licences/assets |

**Limits of this audit.** It is a code read. No server was started, so "works" means
"shipped to JoshyMC production and covered by the existing check tasks", not freshly verified.
Counts are from searches (e.g. 206 commands, 372 permission defaults, 264 tables, 102 repeating
tasks) and may be off by a few.

## Decisions needed from the Owner before any public distribution

1. **The GitHub repository is already public, with no license**, and every `v*` tag publishes a
   public GitHub release with the JAR (part 1 §1.3, part 4 §4). The issue says the source must
   not be made public: it already is. Choose: make the repo private, or keep it public and pick
   a license / "source-available, all rights reserved" statement. Nothing was changed.
2. Whether the public product keeps both gameplay profiles (Survival, Lifesteal) or ships
   Survival + core first with Lifesteal marked experimental.
3. External database support: recommend **SQLite only** for the first public release (part 3 D1).
4. Gambling features (casino, coinflip) default on or off for new installs.

## Ten things the issue asked for, in one place

1. **Already standalone**: economy, homes/warps/TPA/RTP, kits, crates, lootboxes, auction house,
   buy orders, shops/sell prices, claims, quests, chat tags/cosmetics, punishments, staff tools,
   hosted events (needs an event world), Lifesteal (whole stack, on a server with
   `server-gamemode: lifesteal`). Network mode is already off by default. No private database,
   no phone-home, no licence check. Currency names are configurable (#1620).
2. **Tightly coupled to JoshyMC**: rank ladders (`DonorTiers`, `StaffRank` are code), the
   73-rule punishment rulebook, branding strings, Discord IDs, `/live` and `/discord` links,
   world names `spawn`/`pvp`/`dungeon`/`afk` in code, sidebar/tab logo, shipped crates/kits/tags.
3. **Needs modularization**: ~30 systems have a `features.*` flag; the rest (economy, claims,
   homes, warps, kits, crates, AH, shops, teams, ranks, cosmetics, scoreboard, resource pack,
   staff tools) cannot be disabled; listeners and commands are never gated.
4. **Hardcoded dependencies**: part 1 §2 (tables with file:line and class 1-4).
5. **Security risks**: S1 vote HTTP endpoint on by default with a public default key (High);
   resource pack server always on + required; auto-restart on by default; Grim config
   auto-edit; LGPL Trove4j shaded. No leaked credentials in the tree or history.
6. **Database portability**: SQLite-specific triggers/partial indexes/`INSERT OR` everywhere,
   no schema version, no backup command (part 3).
7. **Resource pack**: delivery is already portable and diagnosable; missing `enabled`/`required`
   switches, an export/info command, and a wider client-version story (format pinned to 88).
8. **Missing documentation**: all nine public files except a JoshyMC-specific README;
   `permissions.txt` is hand-maintained.
9. **Install problems**: extra worlds created, two ports opened, JoshyMC branding everywhere,
   12h auto-shutdown, silent LuckPerms requirement, no setup/status/doctor command.
10. **Highest priority**: below.

## Prioritized roadmap

Each row is one PR, in order. "P0" = must be done before the first public JAR is handed out.

### PR 2 (P0): safe defaults for new installs + module switch foundation

- `voting.enabled: false`; refuse the vote HTTP listener with a blank/default key and refuse the
  placeholder Votifier token; constant-time key compare. `VoteManager.kt:25-61,148-163`,
  `config.yml:1462-1480`.
- `auto-restart.enabled: false` for new installs. `config.yml:1635-1640`.
- A `modules:` section read by one Bukkit-free `ModuleRules` (names from part 2's table,
  dependencies declared once, unknown names and missing dependencies logged at startup,
  nothing forced on silently). Existing `features.*` keys keep working and map onto it, so
  JoshyMC's live config is unchanged. Start by gating: manager `start()`, listener registration
  (`ListenerManager`), command executors (a "this feature is disabled" executor + hidden from
  tab via `PlayerCommandSendEvent`, reusing the gamemode-lock pattern in
  `GamemodeLockListener`). Files: `Joshymc.kt:124-129,582-893`, `ListenerManager.kt`,
  `CommandManager.kt`.
- Tests: a Bukkit-free `scripts/module-check.init.gradle.kts`.

### PR 3 (P0): remove JoshyMC infrastructure defaults

- `server:` / `branding:` sections (`name`, `ip`, `discord`, `store`, `website`, `footer`) with
  `{server_name}`/`{discord}`/`{store}`/`{ip}` placeholders; blank = line hidden.
  Replace: `Joshymc.kt:95`, `ServerConnectionInfo.kt:24`, `DiscordEmbeds.kt:15`,
  `DiscordManager.kt:704`, `LinkGuiListener.kt:62`, `DiscordCommand.kt:15`,
  `PunishmentManager.kt:623`, `LiveCommand.kt:19-20` (config list), welcome/MOTD/bossbar/
  appeal texts in `config.yml`, chat-game word pool `ChatGamesManager.kt:326`.
- Blank Discord IDs for new installs; `DiscordConfig.LEGACY_GUILD_ID` only for migration.
- World names to config (`worlds.spawn`, `worlds.pvp`, `worlds.dungeon`, ...), and stop
  auto-creating `pvp`/`dungeon` on new installs (`WorldCommand.kt:35,72`, `Joshymc.kt:853,879`,
  `RtpCommand.kt`, `EssentialsCommands.kt:223,233`, `FlightTimeManager.kt:329,424`,
  `SpawnCommand.kt:24`, `GenCaveCommand.kt:42`).
- Ship the current JoshyMC values as `examples/joshymc-profile/` so the server can return to
  them.

### PR 4 (P1): `/joshymc status | modules | doctor | help | setup`

- Extend `JoshyCommand.kt` (today `give`, `reload`). `status`: version, Paper version, modules,
  DB open (`databaseManager.isOpen`), pack status (`ResourcePackManager` state), integrations
  found. `doctor`: working / warning / failed list (missing LuckPerms with ranks on, default
  vote key, pack listener not started, unknown module names, missing event world, Java/Paper
  version). `setup`: chest GUI for server name, profile (survival/lifesteal), modules, pack
  hosting; no secrets in chat (Discord token stays YAML-only).
- First-start console + first-op-join message pointing at `/joshymc setup`.

### PR 5 (P1): resource pack portability

- `resource-pack.enabled`, `resource-pack.required`; `/joshymc pack` (path, size, SHA-1, URL,
  last client statuses); RESOURCE_PACK.md with singleplayer/Realms manual install and
  external-hosting steps; optional switch for the logo glyphs. `ResourcePackManager.kt`,
  `ScoreboardManager`.

### PR 6 (P1): storage safety

- `schema_version` table + refuse to run an older JAR on a newer schema; `config-version`;
  `/joshymc backup` (`VACUUM INTO`); document migrations and rollbacks. Keep SQLite.
- Write-through balance cache in `EconomyManager`; slow-query logging for `doctor`.

### PR 7 (P1): commands and permissions

- Generate COMMANDS.md / PERMISSIONS.md from `plugin.yml` (script, so they can't drift; retire
  the hand-written `permissions.txt`). Review defaults: no player command should need op by
  accident; staff commands stay op/false. Confirm `joshymc.gamemode.free` behaviour (#1622,
  #1624) is consistent across commands, GUIs and item grants and grants nothing else.
- Vault economy provider (soft-depend) and a small PlaceholderAPI expansion: the biggest
  compatibility gaps for owners running other plugins.

### PR 8 (P2): configurable ranks and content

- Rank ladder and staff hierarchy from config instead of `DonorTiers`/`StaffRank` code (keep
  current ids as defaults; LuckPerms group names already configurable for staff).
- Neutral shipped content for new installs (example crates/kits/tags), JoshyMC's in the
  example profile. Public docs: README, INSTALLATION, CONFIGURATION, MODULES, TROUBLESHOOTING,
  CHANGELOG, SECURITY.

### PR 9 (P2): QA and packaging

- Clean-server matrix from Phase 11 (fresh, minimal, survival, lifesteal, full, missing
  LuckPerms, broken YAML, pack failure, restart, upgrade from a JoshyMC config, permissions,
  TPS) using the existing `paper-smoke-test` CI label as the base.
- Reproducible shadow JAR (needs approval to touch `build.gradle.kts`), licence NOTICE file,
  Trove4j decision, JAR content listing check (no `.db`, no secrets), `plugin.yml` description/
  website. Keep `name: joshymc` (data folder and permission namespace).

## What remains after this PR

Nothing from Phase 1's list is left unstarted. Deeper items deliberately **not** done in a
read-only audit and left for the phases above: running a clean server, profiling, a
dependency-report-based licence list, and a line-by-line review of every one of the 372
permission defaults.
