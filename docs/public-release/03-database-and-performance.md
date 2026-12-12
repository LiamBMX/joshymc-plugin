# Public release audit, part 3: data storage and performance

Issue #1626, Phase 1. Read-only.

## 1. Storage today

| Store | File | Owner | Notes |
|---|---|---|---|
| Server database | `plugins/Joshymc/data.db` | `DatabaseManager` | SQLite, WAL (`DatabaseManager.kt:59-77`), **one connection** guarded by a `ReentrantLock`; a single `JoshyMC-DB` worker thread runs `databaseManager.async { }` work; careful shutdown (issue #1325) |
| Player database | `plugins/Joshymc/playerdata.db` | `PlayerDatabaseManager` | SQLite, separate file, records its own migrations in `playerdata_migrations` |
| Config files | `config.yml` + 22 other bundled YAMLs | each manager | `migrateConfig()` backfills missing keys, never overwrites (good) |
| Per-install secrets/keys | DB rows (`premium_voucher_secret`, `fly_voucher_secret`, `lootbox_secret`), `votifier/` | | generated on first start |
| Legacy YAML data | `event_inventories.yml` | `EventInventoryKeeper.kt:454` | imported once and renamed |

Size of the schema: 264 `CREATE TABLE IF NOT EXISTS` statements in 119 files, 50 `ALTER TABLE`
migrations in 25 files, 40 `CREATE TRIGGER`s in 12 files.

**Good for a public release as-is:** zero setup. A fresh server creates both files on first
start, needs no database server, and never connects anywhere (no host, user or password exists
anywhere in the code or config). It cannot reach JoshyMC's production data because that data
is only ever a local file on JoshyMC's machines.

## 2. Portability problems

| # | Problem | Where | Impact |
|---|---|---|---|
| D1 | **SQLite-only SQL.** Triggers with `RAISE(ABORT, ...)`, partial `UNIQUE` indexes (`WHERE status = ...`), `INSERT OR IGNORE/REPLACE`, `ON CONFLICT`, `PRAGMA table_info` checks, `last_insert_rowid()` (wrapped in `insertReturningId`): 263 such statements in 93 files. Many correctness guarantees (one open match per team, append-only ledgers, "one PENDING row per player") live **in triggers and partial indexes**, not only in code. | `lifesteal/**/*Store.kt`, `crate/CratePendingStore.kt`, `communityevent/inventory/EventInventoryStore.kt`, `advent/AdventStore.kt`, ... | A MySQL/MariaDB/PostgreSQL backend is not a driver swap. It is a per-store port with re-implemented guarantees. **Recommendation: keep SQLite as the supported backend for the first public release**, document it, and only plan an external DB as a later, separate project (Phase 6) if owners ask for it. |
| D2 | **No schema version.** Migrations are "try `ALTER TABLE ... ADD COLUMN`, ignore the error" or `PRAGMA table_info` checks spread across managers (`RankedStore.kt:92,155,162`, `CrateManager.kt:303`, `CratePendingStore.kt:60`, ...). There is no `user_version` / `schema_version` anywhere (searched). | 25 files | Upgrades work forward-only and silently. Downgrading a JAR (e.g. a public user rolling back) leaves columns/triggers the old code doesn't know; usually harmless, but nothing detects it. Add a schema version table + a startup check that refuses to run an **older** JAR on a newer schema. |
| D3 | **No config version.** Only `lifesteal.yml`/`lifesteal-ranks.yml`/`kits.yml` carry a version key. `config.yml` relies on key backfill. | `Joshymc.migrateConfig()` | Fine for adding keys; renamed/moved keys need hand-written migrations (there are several, e.g. `DiscordConfig.migrate`, the #1618 port move). Add `config-version` so future migrations have a reliable trigger. |
| D4 | **Disabling a module never deletes data** (no `DROP TABLE` on disable anywhere). Tables are still created for many disabled systems because managers create tables in constructors/`createTables()` regardless of flags (e.g. `questCycleManager.createTables()` runs before the flag check, `Joshymc.kt:640-642`). | | Harmless empty tables. Fine. |
| D5 | **Backups**: config edits through commands write backups (`ConfigUtil.backupsDir`), but there is no database backup command or documented procedure. | | Document "stop server, copy `data.db`, `data.db-wal`, `playerdata.db`" in INSTALLATION/TROUBLESHOOTING; optionally add `/joshymc backup` using SQLite `VACUUM INTO`. |
| D6 | Rollback procedures for the few destructive migrations (legacy `overflow_storage` → `overflow_items`, `event_inventories.yml` import, Discord legacy keys) are described only in their docs/commit messages. | `docs/*` | Collect into a MIGRATIONS section of CHANGELOG.md. |

## 3. Performance

### 3.1 Main-thread database access (the main risk)

Most managers call `databaseManager.query/queryFirst/execute/transaction` **synchronously on
the server thread**. Only 49 call sites in 17 files use `databaseManager.async` (mostly the
newer Lifesteal systems). Examples of hot synchronous paths:

- `EconomyManager.getBalance` (`EconomyManager.kt:42-47`): a SELECT per call, no cache. It is
  called from GUIs, scoreboards, shops and sell paths.
- `VoteManager.processVote`, claim lookups, settings reads, quest progress writes.
- Many synchronous paths are synchronous **on purpose**: money and item moves must commit in the
  same tick as the inventory change (Lifesteal bank, heart items, crate/lootbox delivery). Those
  must stay synchronous.

SQLite on a local SSD answers simple indexed queries in microseconds, so JoshyMC ran fine, but
the single connection means a slow async job (leaderboard aggregation, profile stats) holding the
lock **blocks the main thread** at the next synchronous call. On cheap shared hosting with slow
disks this is the most likely public TPS complaint.

Recommendations (ordered by value):
1. Cache balances (write-through) in `EconomyManager`; it's the single hottest query.
2. Audit repeating tasks that query the DB on the main thread (scoreboard, leaderboards,
   playtime, AFK rewards) and move reads off-thread where no same-tick consistency is needed.
3. Add a slow-query log (>50 ms while holding the lock) so `/joshymc doctor` can report it.
4. Do **not** convert money/item transactions to async.

### 3.2 Repeating tasks

102 `runTaskTimer*` calls in 70 files. Every-tick tasks: `HopperPlusManager.kt:178`,
`PortalManager.kt:293`, `BackCosmeticManager.kt:96`, `ThrownTridentVisualListener.kt:66`, plus
transient ones that only run while something is animating (`CrateOpeningAnimator`,
`LootboxMenus`, `SpleefFloors`). 2-5 tick tasks: Discord queue (2), rotating bossbar (2),
roulette GUI (2), combat (5), flight (5), kits (5), quest notifications (5), spawn decorations
(5), talisman pets (5).

Most check "is there anything to do" first and are cheap when idle. The concern for a public
build is that **tasks of disabled systems still start** when the system has no feature flag
(hoppers, portals when `features.portals` is true by default, spawn decorations, bossbar,
back cosmetics' tick when nobody wears wings). Phase 2's module switch should stop them.

### 3.3 Listeners

~141 listener registrations, none gated by feature flags (part 2). Most bail out quickly, but
`PlayerMoveEvent` handlers exist in several systems (arenas, claims, combat, AFK, portals,
stuck recovery, ranked arena guard, exploration meters). Move handlers should stay O(1) per
event; arena polygon checks already short-circuit on unchanged x/z. Module gating would remove
the ones a server doesn't use.

### 3.4 World scans and entities

34 entity-scan calls (`getNearbyEntities`, `world.entities`, ...) in 17 files: lag cleaner,
mob stacking (off by default), mob visibility sweep (2s, only near players with Mobs OFF),
crate/furniture stray cleanup on chunk load. No full-world block scans on a timer. World
creation at startup (`pvp`, `dungeon`, spawn world, resource world) is the main **startup**
cost and also the most surprising one for a new owner (part 1).

### 3.5 Memory

In-memory caches are mostly bounded and keyed by UUID with quit cleanup (combat sessions,
ranked queue, back cosmetics, quest progress). Nothing found that obviously leaks, but this
audit did not run a profiler; Phase 11 should run a soak test with a few bots joining/leaving.

### 3.6 Startup

`onEnable` constructs every manager, registers every command/listener, builds the Bedrock pack
(only writes when bytes changed), hashes the bundled resource pack (tens of MB, SHA-1 once),
loads/creates worlds, and starts JDA asynchronously. A clean-install timing should be measured
in Phase 11.
