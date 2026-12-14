# Vote listener security (issue #1628)

Follow-up to the public-release audit (issue #1626, finding **S1** in
`docs/public-release/01-security-and-hardcoded.md`).

## What was wrong

- `features.voting` and `voting.enabled` shipped `true`, so every fresh install bound an HTTP
  vote callback on port 8192, on all interfaces.
- Its key defaulted to a fixed placeholder that is printed in the bundled `config.yml`, i.e. in
  every public JAR and on GitHub. Anyone who could reach the port could therefore have the server
  record votes and pay vote rewards (money, claim blocks, items, streak bonuses) for any known
  player, once per player per day, and every request also wrote a `player_votes` row.
- The key was compared with `!=` (not constant time), had no failure rate limit, requests had no
  size limit, and handlers ran on the HTTP dispatcher thread.
- The optional Votifier listener (off by default) shipped a placeholder v2 token that was accepted
  as a real token once Votifier was enabled, used an unbounded thread pool, and processed a
  replayed v1 block (v1 has no challenge) every time it was sent.

## What changed

| Area | Behaviour now |
|---|---|
| HTTP callback | Off unless `voting.http-listener.enabled: true`. Even then it **refuses to bind** (fails closed, severe log explaining the fix) while `voting.secret-key` is blank, a known placeholder, shorter than 16 characters, contains whitespace/control characters, or is predictable (repeated characters, a sequence, a common word). Rules: `vote/VoteSecurity.kt`. |
| Authentication | Checked first, before the vote is read, with a constant-time comparison of SHA-256 digests. Key accepted from the `X-Vote-Key` header (preferred), a POST form field, or the `key` query parameter (compatibility). |
| Abuse limits | 10 failed authentications per address per 10 minutes, then HTTP 429 until the window passes; query ≤ 2048 chars, body ≤ 4096 bytes, no chunked bodies; only `GET`/`POST` on exactly `/vote`; handlers on a bounded pool of 4 workers, each request (request line, headers and body) gets 10 seconds before its connection is closed, so slow or stalled clients can't hold the workers. |
| Replays | The same player + site via HTTP within 10 minutes is answered but processed once; a Votifier v1 block is processed once per 24 h (v2 replays were already refused by the per-connection challenge). Rewards also stay once per player per day as before. |
| Inputs | Usernames must be 1-32 characters of letters, digits, `_ . * -` (Java names and Floodgate prefixes); site names are stripped of control characters and capped at 64. |
| Votifier | Placeholder/blank/weak v2 tokens are ignored (logged by token **name**, never value); v1 RSA (key pair generated per install) still works. Bounded pool of 4 workers (extra connections are closed), each connection closed after 10 seconds on top of the 5-second per-read timeout, `voting.votifier.bind-address`, the generated `private.key` is made owner-readable only on POSIX hosts. |
| Binding | `bind-address` (blank = all interfaces, needed for vote sites on the internet) for both listeners. No port is bound for a listener that is disabled or refused. |
| Logging | Secrets are never logged. Failed authentications log the remote address once per window. |

The bundled `config.yml` now ships `voting.http-listener.enabled: false`, `voting.secret-key: ""`,
`voting.votifier.enabled: false` and `voting.votifier.tokens.default: ""`. `/jvote` and pending
reward delivery keep working with both listeners off.

## Existing installations (migration)

Runs once in `Joshymc.migrateConfig()`, before the usual backfill, and only when the config has no
`voting.http-listener.enabled` key yet (`VoteSecurity.httpListenerMigration`):

- existing `voting.secret-key` passes the rules → `voting.http-listener.enabled: true`
  (the working HTTP integration keeps working, the key itself is untouched);
- otherwise (blank, old placeholder, weak) → `false`, with a console warning. The callback stays
  closed until the owner sets a strong key and enables it.

Nothing else is rewritten: `secret-key`, `port`, Votifier settings, tokens, the RSA key pair and
the `player_votes` / `vote_streaks` / `pending_vote_rewards` tables are left as they are (no data
or balance is touched). The usual `config.yml` backup is written before saving. A placeholder
Votifier token stays in the file but is ignored with a warning.

## Server owner instructions

1. Prefer Votifier (most vote sites): set `voting.votifier.enabled: true`, put a random token
   (e.g. `openssl rand -hex 32`) under `voting.votifier.tokens.<site or default>`, give the same
   token (v2) or `plugins/Joshymc/votifier/public.key` (v1) to the vote site, restart.
2. HTTP callback only if a site requires it: set `voting.secret-key` to a random value of at least
   16 characters, `voting.http-listener.enabled: true`, configure the site to send it (header
   `X-Vote-Key` if possible), restart.
3. Vote sites connect from the internet: the enabled port (8193 Votifier / 8192 HTTP by default)
   must be open/forwarded on your host. Leave unused listeners disabled; use `bind-address` to
   restrict the interface if your host has several.
4. If the console says `HTTP vote callback NOT started` or a Votifier token `is ignored`, follow
   the message: replace the secret, restart.
5. Never post your key/token in screenshots or support channels. If it leaked, replace it in both
   places and restart.

## Related endpoints reviewed

| Endpoint | Result |
|---|---|
| Resource pack HTTP server (`ResourcePackManager`) | Serves only the pack bytes, grants nothing. Exposure tracked as audit finding S2 (separate PR). |
| `/purchase fulfill` (store) | Console/RCON only (`isConsole`). No change. |
| `/jmc-violation` (anti-cheat bridge) | Not a reward path; players need `joshymc.violation.bridge`. No change. |
| Discord bot / linking | Outbound gateway connection, no inbound port; linking needs an in-game confirm (issue #1155). No change. |

No other inbound listener exists in the plugin.

## Remaining risks

- The HTTP callback is plain HTTP (vote-site protocol); the key can be observed on the network
  path. Prefer Votifier v2 (HMAC, the token never travels) or put the callback behind TLS.
- A vote site that holds a valid credential can still report any username; that is inherent to
  the protocols. Rewards stay once per player per day.
- Replay memory is in RAM, so a v1 block replayed after a restart is processed again; the daily
  reward limit still applies.

## Checks

`./gradlew -I scripts/vote-security-check.init.gradle.kts voteSecurityCheck` (credential rules,
migration decision, bundled defaults, and real requests to both listeners on loopback ports).
