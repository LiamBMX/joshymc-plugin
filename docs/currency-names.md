# Currency display names (issue #1620)

Survival shows **Coins** and **Credits**. A dedicated Lifesteal server shows **Dabloons** and
**Soulstones**. Only the names change. These things stay the same:

- balances and every stored value (`economy`, `credits`, bank, bounty, order, AH tables)
- table and column names, transaction maths, escrow
- reward ids (`coins`, `credits` in lootboxes.yml, lifesteal-quests.yml, advent-calendar.yml,
  event rewards and `/purchase fulfill`), reward amounts, weights and odds
- permissions, command names and gamemode scopes

## How the server picks its names

`currency/CurrencyNamesManager.load()` runs right after `networkIdentityManager.load()`, at startup
and on `/joshymc reload`. It passes `networkIdentityManager.hostedGamemodes` to
`CurrencyDisplay.gamemodeFor`:

| Server | Hosted gamemodes | Names |
|---|---|---|
| `gamemode-lock.server-gamemode: survival` | Survival (plus any mapped worlds) | Coins / Credits |
| `server-gamemode: lifesteal`, no world mapped to survival | Lifesteal only | Dabloons / Soulstones |
| `server-gamemode: lifesteal` with a world mapped to survival | both | Coins / Credits |

The last row uses the same rule as the bank, bounties and Lifesteal quests
(`TutorialRules.economyBelongsTo`): on a mixed server the one wallet belongs to Survival, so it keeps
Survival's names. World names and player locations are never used. You don't need to rename anything
after switching a server's gamemode; a restart (or reload) picks the new names.

## Configuration

`config.yml > currency-display` (bundled defaults; older configs without the section get the same
defaults from code, and `migrateConfig` adds the keys without touching anything else):

```yaml
currency-display:
  survival:
    main:    { singular: "Coin",    plural: "Coins",    symbol: "$" }
    premium: { singular: "Credit",  plural: "Credits" }
  lifesteal:
    main:    { singular: "Dabloon", plural: "Dabloons", symbol: "" }
    premium: { singular: "Soulstone", plural: "Soulstones" }
```

- `singular` is used for exactly 1, `plural` for everything else.
- `symbol` (main currency only, at most 3 characters): when set, amounts read `$500.00`, the way
  Survival always has. When empty, they read `500 Dabloons` / `1 Dabloon` / `12.50 Dabloons`.
- A blank, non-text, too long (over 24 characters) or colour-coded value falls back to the default.
  The server logs one `[Currency]` warning for it.

## Code

- `CurrencyDisplay` (Bukkit-free) holds the active names, `mainAmount` / `premiumAmount` /
  `mainAmountWord` / `amountOf`, `fill` (tokens `{coins}`, `{coin}`, `{credits}`, `{credit}` in fixed
  messages, read when the message is sent) and `relabel`.
- `economyManager.format(amount)` uses the names: `$1,234.56` on Survival, `1,234.56 Dabloons` /
  `500 Dabloons` on Lifesteal. `formatShortMoney` does the same for compact amounts, and
  `formatStockPrice` keeps the symbol rule.
- `BountyMoney.format(cents)` (Lifesteal bank, bounties, team bank) works the same way.
  `BountyMoney.formatNumber` gives the bare number for command buttons.
- `creditsManager.formatAmount(amount)` gives `100 Credits` / `100 Soulstones`.
- New player-facing currency text should use these helpers instead of writing "Coins" or "Credits".

## Systems that show the server's names

`/balance`, `/pay`, `/baltop`, `/eco`, `/worth`, `/sell` (including the GUI estimate), `/shop`,
`/ah`, `/orders`, `/overflow` and `/trade` all format through `economyManager.format`. Also covered:

- Lifesteal `/bank` (GUI, help, refusals, steal messages)
- Lifesteal `/bounty` (amounts, stats, boards, refusals)
- `/team bank` and the team upgrades menu
- `/lifesteal info`
- Lifesteal quest rewards and reroll prices
- achievement rewards
- Advent Calendar rewards and missed-day prices
- lootbox prize icons and chat lines
- event result rewards
- store delivery notices
- admin balance remove/set replies
- `/credits` replies and Credit Voucher lore/redeem text

**Lootbox names.** A Coins or Credits prize whose configured `name` is only the currency word
(`&6Coins`, `Credit`) is shown with this server's word (`&6Dabloons`), keeping its colours. Other
names (`&6Big Coin Bag`) are shown as written. lootboxes.yml and stored prize rows are never
rewritten.

## Premium currency on Lifesteal

A dedicated Lifesteal server has its own `credits` table in its own data.db. Nothing is shared with
or moved from Survival. Lifesteal systems already use this wallet:

- paid quest rerolls
- Advent missed-day recovery
- `credits` lootbox, quest, advent, achievement and store rewards

Those now say Soulstones.

The **player commands for the premium wallet stay Survival-only**: `/credits`, `/creditspay`,
`/cshop` and `/creditvoucher` are SURVIVAL-scoped and not in `LifestealSharedCommands.SHARED`. Their
text already goes through the service, so if one is ever shared it will say Soulstones. This update
does not unlock any of them, so Lifesteal players can't check their Soulstone balance with a command
yet. No `/dabloons` or `/soulstones` aliases were added: `/soulstones` would point at a command
Lifesteal can't use, and plugin.yml is near its size limit.

## Not renamed (intentionally or for later)

- **Survival-only systems**: casino, coinflips, stocks, Survival bounties, login streaks, milestones,
  the Credit Shop and the welcome reward. They only run where the names are Coins/Credits. Some still
  write `$` or "Credits" by hand, which is correct there.
- **Item names already given out**, such as an existing "100 Credit Voucher" emerald. Its lore line
  and redeem message use the service, but the item name stays as it was.
- **Logs, audit rows, config keys, staff diagnostics** (`/lifesteal admin diag` shows `$`), and docs.
- **Crate and kit rewards** written by hand with "Coins" in their display names in crates.yml/kits.yml.
  Those are the Owner's text.

Checks: `./gradlew -I scripts/currency-name-check.init.gradle.kts currencyNameCheck`.
