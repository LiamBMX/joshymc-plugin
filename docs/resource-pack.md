# JoshyMC resource pack: generation and delivery

Issue #1613. Applies to both Survival and Lifesteal servers.

## How the pack is generated

1. Item art is code in `resourcepack/art/items/<id>.py`; `python3 -m art.build` writes the
   textures, models and item definitions into `resourcepack/assets/` (committed).
2. `./gradlew build` zips `resourcepack/pack.mcmeta` + `resourcepack/assets/**` reproducibly
   (task `resourcePackZip`) and puts `resourcepack.zip` inside the plugin JAR.
3. On startup `ResourcePackManager` copies that zip to `plugins/Joshymc/resourcepack.zip`
   whenever the JAR's copy differs, computes its SHA-1 and runs a self-check
   (`resourcepack/ResourcePackContents`): pack.mcmeta and format, JSON validity, every item
   definition's model, parents and textures. The console shows one line, e.g.

   `[ResourcePack] Pack check: 6097 KB, 3300 files, format 88, 214 item models, no problems.`

   Any broken reference is listed underneath it.

## How players receive it

- A built-in HTTP server serves `GET /pack.zip` on `resource-pack.port` (default 8163). If that
  port is taken (for example Survival and Lifesteal on one machine) the next free port up to +9 is
  used and a warning names it. Give each server its own port (8163 / 8164) and open it.
- On join every player is sent the pack as **required**, with one fixed pack id for all JoshyMC
  servers, so moving between Survival and Lifesteal replaces the pack instead of stacking two,
  and a client only re-downloads when the SHA-1 changed.
- The download URL (`resourcepack/ResourcePackUrls`), in order:
  1. `resource-pack.url`: a full public URL when the pack is hosted elsewhere (the built-in
     server is then not started; upload `plugins/Joshymc/resourcepack.zip` after each update);
  2. `resource-pack.host`: this machine's public IP or domain, with the pack server's port;
  3. `server-ip` from server.properties when it is a public address;
  4. the address the player connected with (Velocity forwards it), with the pack server's port.

  Before this fix a blank `host` meant `http://localhost:8163/pack.zip`: every client tried to
  download the pack from its own computer, so no custom texture ever loaded.
- Nothing is needed in server.properties (`resource-pack=` stays empty).

## Client responses

`PlayerResourcePackStatusEvent` for the JoshyMC pack is logged when it fails, with the cause:

| Status | Console explanation |
|---|---|
| `FAILED_DOWNLOAD` | URL is localhost; or the request never reached the pack server (port closed / wrong host, port named); or it did and the file was rejected (SHA-1, size, a proxy changing it) |
| `INVALID_URL` | fix `resource-pack.url` / `resource-pack.host` |
| `FAILED_RELOAD` | downloaded but failed to load (pack format / broken asset; see the self-check) |
| `DECLINED` | the player declined the required pack and is disconnected by the client |
| `DISCARDED` | replaced by another pack request |

Successful loads are logged at FINE. Crate models and back cosmetics still only show to players
whose pack reported `SUCCESSFULLY_LOADED` (they compare against `resourcePackManager.packId`).

## Verifying in game

1. Start the server and read the `[ResourcePack]` lines: the pack check must say "no problems"
   and the serving line must show a public URL (or "per player").
2. From a computer outside the server network open the URL in a browser; it must download a zip.
3. Join and accept the prompt. Check a Lootbox (`/lootbox give <you> 1` … `10`), a crate key, a
   custom item (`/joshymc give token`), a Heart item on Lifesteal (`/lifesteal hearts give`) and a
   placed crate; all must show their custom models.
4. If something fails the console line for that player says why.

Checks: `./gradlew -I scripts/resource-pack-check.init.gradle.kts resourcePackCheck`.
