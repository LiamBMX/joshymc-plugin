# Public release audit, part 4: resource pack, installation, documentation, packaging

Issue #1626, Phase 1. Read-only.

## 1. Resource pack

### How it works today

- Source: `resourcepack/` (`pack.mcmeta` + `assets/`, ~49 MB unpacked; namespaces `joshymc`
  and `minecraft/font/default.json` for logo glyphs). Item art is generated from Python
  modules (`resourcepack/art/`), all original work, no vanilla textures copied.
- Gradle `resourcePackZip` (`build.gradle.kts:75-84`) zips it reproducibly (fixed timestamps
  and order) into the JAR on every build.
- `ResourcePackManager.start()` (`ResourcePackManager.kt:63-127`) extracts it to
  `plugins/Joshymc/resourcepack.zip` (replaced when the bundled one differs), computes the
  SHA-1, runs `ResourcePackContents.inspect`, then either uses `resource-pack.url` (external
  hosting) or starts the built-in HTTP server on `resource-pack.port` (8163) with
  `ResourcePackPort` fallback to the next free port. URL resolution is `ResourcePackUrls.resolve`
  (`url` → `host` → `server-ip` → the player's own connection host; localhost only as a logged
  last resort). Failed client statuses are explained by `ResourcePackDiagnostics`.
- Sent on join with a fixed pack id, **`required(true)`** (`ResourcePackManager.kt:254-257`).

### Already in place (from the issue's list)

| Requirement | Status |
|---|---|
| Automatic generation | yes (build time; the plugin extracts it) |
| Standalone ZIP export | effectively yes: `plugins/Joshymc/resourcepack.zip` is the exact pack. Not advertised as such |
| External HTTPS hosting | yes (`resource-pack.url`) |
| Built-in HTTP hosting | yes |
| Configurable port / bind address / public URL | yes (#1613, #1618) |
| Automatic SHA-1 | yes |
| Validation | yes (`ResourcePackContents.inspect`, URL problems logged) |
| Automatic distribution | yes |
| Failure diagnostics | yes (startup summary + per-status explanations) |
| Assets don't depend on IP/port | yes: the pack has no address in it |

### Problems for a public release

| # | Problem | Where | Fix (later phase) |
|---|---|---|---|
| R1 | **Pack format pinned to exactly 88** (`min_format: 88, max_format: 88` in `pack.mcmeta`). Clients on any other version see the pack as incompatible. | `resourcepack/pack.mcmeta` | Document the exact supported client version (26.2) and that ViaVersion clients on other versions will get a warning/incompatible pack. Only widen the range after testing. |
| R2 | **No way to turn the pack off or make it optional.** Always `required(true)`; a server whose host can't open a second port has every player stuck at "download failed" unless they set an external URL. | `ResourcePackManager.kt:254-257`, no `resource-pack.enabled` | Add `resource-pack.enabled` and `resource-pack.required` (Phase 5). When disabled, custom items still work (only the look changes). |
| R3 | The built-in server is plain HTTP. Minecraft accepts HTTP, but some owners want HTTPS behind their own domain. | | Document `resource-pack.url` + reverse proxy/CDN; nothing to build. |
| R4 | **No `/joshymc pack export|info` command.** Owners of singleplayer/Realms/other servers can't discover where the ZIP is or that it exists. | | `/joshymc pack` printing path, size, SHA-1, URL; RESOURCE_PACK.md explaining manual installation (singleplayer: `resourcepacks/` folder; Realms: Realms has no server-side plugin, so only textures for items given by other means). |
| R5 | Merging with other plugins' packs (ItemsAdder, Oraxen, ModelEngine, server-wide packs) is not supported; Paper allows multiple packs per player, but JoshyMC always sends its own. | | Document; optionally allow "don't send, I merge it myself" (`resource-pack.enabled: false` + the exported ZIP). |
| R6 | The sidebar/tab **logo glyphs** are JoshyMC branding and appear on every server that loads the pack. | `ScoreboardManager.LOGO_ROWS`, `..` | Config switch for the logo (text title fallback already exists for Bedrock). |
| R7 | Pack description "JoshyMC Custom Items" | `pack.mcmeta` | Fine as plugin branding (class 4). |

## 2. First-time installation (what a new owner experiences today)

Walking through `onEnable` on a clean Paper 26.2 server with no other plugins:

1. `config.yml` and the other YAMLs are written. Good.
2. **Two extra worlds are created** (`pvp`, `dungeon`) and the spawn world logic runs; with
   `features.resource-world: true` a `resource` world too (`Joshymc.kt:777,853,879`). Surprising
   and slow on first start.
3. **Port 8163** (resource pack) and **port 8192** (vote HTTP, default secret) are opened.
   On most shared hosts neither is allocated: the pack fails for every player (and is required),
   the vote listener may log a bind error.
4. The bossbar, welcome, MOTD, announcements and `/discord`, `/ip`, `/live` all advertise
   JoshyMC (part 1).
5. `auto-restart` shuts the server down after 12 hours.
6. Ranks and several vouchers silently need LuckPerms.
7. There is no first-start message telling the owner what to configure, and no
   `/joshymc status|doctor|setup|help` (`JoshyCommand.kt` only has `give` and `reload`).

### Recommended first-start defaults for the public build

| Setting | JoshyMC value | Public default |
|---|---|---|
| `voting.enabled` | true | false |
| `auto-restart.enabled` | true | false |
| `resource-pack` | required, built-in server | enabled, built-in server, **not required** until the owner confirms the URL works (or `required` after a successful download is seen) |
| `pvp`/`dungeon` auto-creation | always on Survival | off; created by `/joshymc setup` or `/world create` |
| `features.resource-world` | true | false |
| `features.casino`, `coinflip` | true | false (gambling; owner opt-in) |
| branding strings | JoshyMC | `{server_name}`, links blank and hidden when blank |
| Discord IDs | JoshyMC's | blank |

These must be applied **only to new installs** (missing config), never by rewriting an
existing JoshyMC config: `migrateConfig` backfills missing keys only, which preserves that.
Keeping a "JoshyMC profile" (current values) as a separate example file satisfies principle 10
("run the original configuration if the server returns").

## 3. Documentation

| Required file (issue) | Exists? | Source material |
|---|---|---|
| README.md | yes, but describes "Joshy's server", links to GitHub Releases, says `/jmcreload` | rewrite |
| INSTALLATION.md | no | part 2 above, `docs/resource-pack.md`, `docs/network.md` |
| CONFIGURATION.md | no | `config.yml` comments are good; 23 YAMLs, `config.yml` alone is 2,196 lines |
| COMMANDS.md | no | 206 commands in `plugin.yml`; `docs/gamemode-scopes.md` has the scope matrix |
| PERMISSIONS.md | partly: `permissions.txt` (1,106 lines, hand-maintained) + `docs/staff-permissions.md` + `docs/rank-perks.md` | 372 permission defaults in `plugin.yml`; regenerate from plugin.yml so it can't drift |
| MODULES.md | no | part 2 |
| RESOURCE_PACK.md | `docs/resource-pack.md` (JoshyMC/PebbleHost oriented) | generalize |
| TROUBLESHOOTING.md | no | `ResourcePackDiagnostics` texts, startup log lines |
| CHANGELOG.md | no (release notes live in GitHub releases + `update-highlights.yml`) | start at the first JoshyMC Core version |
| SECURITY.md (Phase 12) | no | |

The 55 files in `docs/` are internal design records (Lifesteal beta QA, release gates, Owner
decisions). They are accurate but written for JoshyMC staff; public docs should link to few of
them and live in a separate, shorter set.

`plugin.yml` is ~65 KB, close to Groovy's 65,535-char template limit (CLAUDE.md, issue #1429):
documentation must not be added there.

## 4. Packaging

| Item | Today | Public release |
|---|---|---|
| Build | `./gradlew build` → `jar/joshymc-<version>-all.jar`, version from `-PreleaseVersion` (`build.gradle.kts:8`) | fine; name the artifact `JoshyMC-Core-<version>.jar` at release time |
| Reproducibility | resource pack zip reproducible; shadow JAR timestamps not pinned | set `isPreserveFileTimestamps = false`/`isReproducibleFileOrder = true` on `shadowJar` too (build.gradle.kts change needs explicit approval) |
| Target | Paper 26.2 only (`api-version: '26.2'`, Java 25 runtime) | state exactly this; Spigot is **not** supported (Paper API: Adventure, `AsyncChatEvent`, `Mannequin`, `ResourcePackRequest`, Paper events) |
| plugin.yml metadata | `name: joshymc`, "Custom plugin for Joshy's server", `authors: [liam]`, no `website` | description/website/authors for JoshyMC Core. **Keep `name: joshymc`**: renaming it moves the data folder (`plugins/Joshymc`) and breaks every existing install and permission namespace |
| Bundled data | no player data, no DB, no secrets in the JAR (secrets are generated at runtime) | verify in Phase 12 with a JAR listing |
| Telemetry / licence checks / phone-home | none found (outbound: Mojang session server for head skins only) | document |
| Discord dependency | JDA shaded, idle without a token | fine |
| Release channel | every `v*` tag publishes a **public GitHub release** via `release.yml`; repo is public (part 1, 1.3) | Owner decision needed before distributing "only via Discord" |

### Third-party licences in the fat JAR

| Library | Licence | Note |
|---|---|---|
| Kotlin stdlib | Apache-2.0 | include NOTICE |
| JDA 5.2.3 | Apache-2.0 | |
| OkHttp / Okio | Apache-2.0 | |
| nv-websocket-client | Apache-2.0 | |
| Apache Commons Collections 4 | Apache-2.0 | |
| Jackson, SLF4J API (JDA deps) | Apache-2.0 / MIT | |
| **Trove4j** (relocated to `com.liam.joshymc.libs.trove`) | **LGPL-2.1** | shading + relocating LGPL code into a closed JAR has obligations (users must be able to swap the library). Check whether JDA still needs it at runtime; if yes, document and ship the licence text + source pointer, or exclude it |

Phase 12 should generate the full list from the resolved runtime classpath (this table is from
the shadow relocation list and JDA's published POM, not from a dependency report).

### Asset rights

- Item models/textures: generated by the repository's own Python art modules (original work by
  the project). Logo: `resourcepack/art/logo/joshymc_logo.webp` (JoshyMC's own brand).
- No vanilla textures are copied into the pack (only a `minecraft/font/default.json` that adds
  glyphs).
- Seasonal item names reference real brands loosely ("Joshy's Bar", "Rurus", "Link Pops"): they
  are parody names, but worth a quick Owner check before wider distribution.
