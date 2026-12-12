# Public release audit, part 1: security and hardcoded dependencies

Issue #1626, Phase 1 (read-only audit). Nothing in the plugin was changed to write this.
Line numbers are from `main` at `c507bea1`.

## 1. Secrets

### Result: no live credentials found

| Check | How | Result |
|---|---|---|
| Discord bot tokens in the current tree | regex for the bot-token shape over `src/main` | none |
| Discord bot tokens in **all** git history | `git log --all -G '<bot token regex>'` | no commit ever added one |
| `token` / `secret` / `password` / `webhook` keys with values in YAML/JSON/properties history | `git log --all -i -G ...` | one commit (`cd36ffbc`, initial commit) and only placeholders: `token: "YOUR_BOT_TOKEN_HERE"`, `secret-key: "change-me..."` |
| Database files, `.env`, `.pem`, `.key`, `usercache.json`, `playerdata`, `ops.json`, `whitelist.json` ever committed | `git log --all --diff-filter=A` on those patterns | none |
| JARs/zips ever committed | same | `jar/joshymc-1.0-SNAPSHOT*.jar`, an old `src/main/resources/resourcepack.zip`, `gradle-wrapper.jar` (normal). The old built JARs are only our own code, but they are still in history (see 1.3) |

Secrets the plugin creates at runtime are generated per install and stored in that install's
data folder / database, never bundled: `premium_voucher_secret`, `fly_voucher_secret`,
`lootbox_secret`, the Votifier RSA key pair (`plugins/Joshymc/votifier/`). A fresh public
install gets its own. **Nothing needs revocation or rotation based on this audit.** If the
JoshyMC bot token was ever pasted anywhere outside the repo (Discord screenshots, issues),
rotate it before the hiatus anyway, since it won't be used again.

### 1.1 Not secret, but JoshyMC-specific and present in history: Discord IDs

Guild and channel IDs are public snowflakes (not credentials), but they point a fresh install's
features at JoshyMC's Discord. A public install without its own bot token never connects, so
the practical risk is only confusion; they still must not ship as defaults.

| Where | Value kind | Class |
|---|---|---|
| `src/main/resources/config.yml:316` `discord.guild-id` | JoshyMC guild | 1 configurable, default must be blank |
| `src/main/kotlin/.../discord/DiscordConfig.kt:31` `LEGACY_GUILD_ID` | JoshyMC guild as a code fallback | 3 remove (or only use for the legacy-key migration) |
| `config.yml:373,375,381` `discord.channels.staff-anticheat/staff-reports/punishments-forum` | JoshyMC channels | 1, blank default |
| `config.yml:404` `update-highlights.discord-channel` | JoshyMC channel | 1, blank default |
| `config.yml:417,444,461,469` anti-dupe / combat-alerts / pvp-kill-logs / ancient-debris channels | JoshyMC channels | 1, blank default |

### 1.2 Security findings (code)

| # | Severity | Finding | Where | Recommendation |
|---|---|---|---|---|
| S1 | **High (public)** | Fresh installs start an unauthenticated-by-default **HTTP vote endpoint**: `features.voting: true` and `voting.enabled: true` are the shipped defaults, it binds port 8192 on all interfaces, and the key defaults to `change-me-to-a-random-string`, which is public once the JAR is public. Anyone can then forge one vote per known player per day (25,000 money + 50 claim blocks by default, streak bonuses up to 1,000,000) and every request inserts a `player_votes` row. The key travels in the query string and is compared with `!=` (not constant time). | `VoteManager.kt:25,40-41,148-163`; `config.yml:37,1463,1467-1468` | Ship `voting.enabled: false`; refuse to start the HTTP listener while the key is blank or the default (log why); compare with `MessageDigest.isEqual`; prefer the Votifier listener. Same check for `votifier.tokens.default: "change-me-..."` (`config.yml:1480`): refuse the placeholder token. |
| S2 | Medium | The built-in resource-pack HTTP server always starts (no feature flag) and binds all interfaces on 8163. It only serves the pack bytes, so the exposure is small, but public hosts often cannot open extra ports and the pack is always `required(true)`, so a broken URL kicks/blocks every player. | `ResourcePackManager.kt:115,144,254-257`; `config.yml:15-19` | Add `resource-pack.enabled` and `resource-pack.required` (default required only when reachable); see part 4. |
| S3 | Medium | `auto-restart.enabled: true` by default calls `spigot().restart()` every 12h. Without a restart script (common on fresh installs) that is a plain shutdown twice a day. | `AutoRestartManager.kt:81`; `config.yml:1635-1640` | Default `false` for public builds. |
| S4 | Low-Medium | `GrimIntegration` edits another plugin's `punishments.yml` automatically 2s after startup. Fine for JoshyMC; a public owner may not expect a plugin to rewrite a third-party config. | `GrimIntegration.kt:52-64`, scheduled in `Joshymc.kt:888-890` | Make it opt-in (`integrations.grim.auto-install`), keep a backup, log what changed. |
| S5 | Low | SQL built with string templates: all interpolated parts reviewed are compile-time constants or enum-derived (`$columns`, `$table` from code, `ORDER BY $order` from a `when` over an enum in `BountyStore.kt:796-801`, `ALTER TABLE ... ADD COLUMN $column` from constant lists). No user input reaches SQL text. | `EventKit.kt:76-82`, `BountyStore.kt:801`, `RankedStore.kt:92,155,162`, `CrateManager.kt:303`, `AdminBalanceLedger.kt:64`, `PurchaseDeliveryStore.kt:198`, `ProfileStore.kt` | No change needed; keep the rule "interpolate only constants" and add it to the contributor docs. |
| S6 | Low | `dispatchCommand` is used in 15 files (27 calls). The risky paths (portal `console` actions, voucher commands, NPC commands, `/sudo`) are already console-only / policy-checked (`DelegatedCommandRules`, issue #1353). Config-driven reward commands (`kits.yml`, crates, vote item rewards, lootbox command prizes) run as console by design: whoever edits the YAML is already trusted. | e.g. `PortalManager.kt`, `VoucherManager.kt`, `LootboxManager.kt`, `RankManager.kt` | Document in CONFIGURATION.md that reward `command:` lines run as console. |
| S7 | Low | Outbound HTTP: only Mojang's session server for head textures (`PlayerHeadManager.kt:151,168`, bounded, backoff) and `mc-heads.net` avatar URLs placed in Discord embeds (`DiscordManager.kt:699`, `DiscordChatListener.kt:102`, `LinkGuiListener.kt:61`; Discord fetches them, the server doesn't). No other downloads, no telemetry, no licence check. | | Document both; optionally make the avatar URL template configurable. |
| S8 | Info | LuckPerms rank changes are console `lp user ... parent add/remove` commands and reflective LuckPerms API calls; never `parent set` (issue #1167). Safe, but a hard dependency for ranks (see part 2). | `RankManager.kt:487`, `link/LuckPermsGroups.kt`, `flight/LuckPermsFly*.kt` | Document LuckPerms as "required for ranks". |

### 1.3 Git history exposure: **the repository is already public**

The issue says not to make the repository public. **It already is**:
`gh repo view LiamBMX/joshymc-plugin` reports `visibility: PUBLIC` and **no license**
(`licenseInfo: null`, so legally "all rights reserved": people can read the code but have no
permission to reuse it). Every `v*` tag also runs `.github/workflows/release.yml`, which
publishes a **public GitHub release with the JAR attached** (v1.0.48 and later already exist).

So today the source, the full history, every issue/PR (with Discord screenshots, staff names
and internal design discussion) and the built JARs are publicly readable. History contains the
old built JARs, the JoshyMC Discord IDs above, staff/owner names in CLAUDE.md and issues, and
years of internal design notes. **No credentials** were found (section 1), so nothing needs
rotating because of this, but it is a decision the Owner has to make explicitly:

- **Keep it public** (choose a license, or state "source-available, all rights reserved" in the
  README), or
- **Make it private** in the GitHub settings (this also stops anonymous access to existing
  releases/issues; forks that already exist stay out of our control), and distribute the JAR
  only through Discord as the issue intends. Note that the auto-merge / release automation
  would then need to keep working on a private repo (Actions minutes).

This audit did not change the visibility (no authorization). A future public **source**
release should be a fresh repository (squashed export), not this history.

## 2. Hardcoded JoshyMC dependencies

Classes: **1** must become configurable, **2** keep as a default example, **3** remove for
security/privacy, **4** may stay as intentional branding.

### 2.1 Addresses, links and names

| Where | What | Class | Note |
|---|---|---|---|
| `util/ServerConnectionInfo.kt:24` `DEFAULT_IP = "play.joshymc.net"` | code fallback for `server-info.ip` | 1 | default should be blank / the server's own address |
| `config.yml:306` `server-info.ip: "play.joshymc.net"` | used by `/ip`, bossbar `{ip}` | 1 | blank default |
| `Joshymc.kt:95` | hardcoded bossbar line with `play.joshymc.net` and port 25565 | 1 | read from `server-info` |
| `discord/DiscordEmbeds.kt:15` `PUBLIC_FOOTER = "play.joshymc.net"` | every public embed footer | 1 | `branding.footer` / `server-info.ip` |
| `discord/DiscordManager.kt:704` | bot presence text `... | play.joshymc.net` | 1 | |
| `listener/LinkGuiListener.kt:62` | link embed footer | 1 | |
| `command/DiscordCommand.kt:15` `https://discord.gg/joshymc` | `/discord` link | 1 | `branding.discord` |
| `manager/PunishmentManager.kt:623` `Appeal: discord.gg/joshymc` | ban screen | 1 | config message |
| `config.yml:1759,1785` appeal lines | ban/mute messages | 2 | example, but must point at `{discord}` |
| `command/LiveCommand.kt:19-20` tbjoshy TikTok/Twitch | `/live` | 1 (or 3) | owner's personal channels; make a config list or remove the command from public defaults |
| `config.yml:1417-1419` bossbar store/discord lines (`store.joshymc.net`, `discord.gg/joshymc`) | | 1 | `{store}` / `{discord}` placeholders, blank by default = line skipped |
| `config.yml:1483-1485` vote links (`.../joshymc/vote`) | | 2 | example only, shipped empty |
| `config.yml:1425-1445` welcome/MOTD "Welcome to JoshyMC" | | 1 | `{server_name}` |
| `manager/ChatGamesManager.kt:326` word "tbjoshy is GOATED" | chat game pool | 3/4 | in-joke; move pool to config |
| `plugin.yml:5-6` "Custom plugin for Joshy's server", author `liam` | | 4 | rename to JoshyMC Core description |
| ~57 player-facing strings containing "JoshyMC" in 37 files (e.g. `WelcomeListener.kt`, `RankCommand.kt`, `DatabaseManager.kt`, `ResourcePackManager.kt`, `Msg.kt`) | | 4 mostly | the plugin may keep its own name; strings that name *the server* should use `{server_name}` |
| `resourcepack/art/logo/joshymc_logo.webp` + logo glyphs `..`, sidebar/tab logo | | 4 | branding of the plugin; a public server needs a way to switch the sidebar/tab logo off or replace it |

### 2.2 Worlds

The plugin assumes specific world names in code (not only config):

| Where | Assumption | Class |
|---|---|---|
| `command/WorldCommand.kt:35,72` + `Joshymc.kt:853,879` | creates/imports `dungeon` (void) and `pvp` worlds **on every Survival startup** | 1 (opt-in; a fresh server gets two extra worlds it never asked for) |
| `command/EssentialsCommands.kt:223,233`, `flight/FlightTimeManager.kt:329,424`, `Joshymc.kt:1424` | special flight/border rules for worlds literally named `pvp` and `spawn` | 1 |
| `command/RtpCommand.kt:139-142,205-208` | RTP excludes `spawn`, `afk`, `dungeon` by name | 1 |
| `command/SpawnCommand.kt:24` | falls back to world `spawn` | 1 |
| `command/GenCaveCommand.kt:42`, `WorldCommand.kt:243-246` | protected/blocked world name lists | 1 |
| `endgateway/EndGatewayBeamRules.kt:48` | default spawn world list `["spawn"]` | 2 (already config) |
| `ClaimManager` blocked worlds `resource`, `spawn`, `afk` (CLAUDE.md) | | 1 |
| `resource-world.world-name`, `afk.world`, `event.yml > world` | already configurable | ok |

### 2.3 Network / gamemode assumptions

- `network.server-id: survival`, `primary: true`, `gamemode-lock.server-gamemode: survival`
  (`config.yml:109-150`): standalone defaults already work (network mode is off by default,
  issue #1331). Class 2. The words "Survival" / "Lifesteal" are JoshyMC's two products; the
  public build should describe them as two gameplay profiles.
- Currency names are already configurable per gamemode (`currency-display`, issue #1620,
  `CurrencyDisplay`), with stable internal ids `coins`/`credits`. Requirement met; only the
  docs need to say so.
- `rank-perks`, `ranks.list`, `staff-ranks.groups` (`config.yml:1222,1567,1617`) ship
  JoshyMC's rank names (Scout and the donor ladder in `DonorTiers`, the 12 staff ranks in
  `StaffRank`). The donor tier list and the staff hierarchy are **code** (`DonorTiers`,
  `StaffRank`), not config: class 1, the largest branding refactor in the list.
- Tebex: `/purchase fulfill` is generic (console command any store can call). Class 2; docs only.

### 2.4 Ports

| Port | Default | Where | Note |
|---|---|---|---|
| 8163 | resource pack HTTP | `config.yml:16` | configurable; see part 4 |
| 8192 | vote HTTP | `config.yml:1467` | **on by default**, see S1 |
| 8193 | Votifier TCP | `config.yml:1474` | off by default |
| 25565 | text only in `Joshymc.kt:95` | | |

No database host, filesystem path outside the server folder, or private API endpoint is
hardcoded anywhere.
