# Paradigm Essentials 
[![8,956 downloads across all platforms](https://www.modpackindex.com/badge/mod/60637/paradigm-essentials/downloads.svg?style=large)](https://www.modpackindex.com/mod/60637/paradigm-essentials) [![Used in 8 modpacks on Modpack Index](https://www.modpackindex.com/badge/mod/60637/paradigm-essentials/modpacks.svg?style=large)](https://www.modpackindex.com/mod/60637/paradigm-essentials) [![Supports Minecraft 1.12.2 – 1.21.11](https://www.modpackindex.com/badge/mod/60637/paradigm-essentials/version.svg?style=large)](https://www.modpackindex.com/mod/60637/paradigm-essentials)

**Paradigm Essentials** is a modular **server administration suite** for Minecraft.

**Version:** `2.5.4`
**Author:** Avalanche7CZ  
**License:** CC-BY-NC-ND-4.0

---

# One Mod, all the features you need

> Paradigm started because I needed a simple announcement mod for Forge (Thats why, older files are named "ForgeAnnouncements").
> 
> Then I needed another feature, and another. And eventually I got tired of installing a bunch of different mods just to do different things, each with its own configs, commands and way of working.
> 
> So Paradigm slowly became the mod I wanted to have from the start: server administration, communication and automation in one place.
> 
> And lately, that is also part of the goal. Give smaller servers and networks access to the kind of tools you usually see on much bigger modded networks, without needing a whole team of developers behind them.

---


### Local Server/Network Dashboard

Paradigm includes a built-in **local web dashboard** for server administration and configuration.

- Configuration editors for each module
**No external panel required. It runs with your server all localy.**

![dasboard_local_beta](https://cdn.modrinth.com/data/cached_images/0c3711b5d2973fb17ddf9948865c7fd6e53aa844.png)

---

### Server Administration

A collection of familiar server management and essential :3 commands (Inspired by EssentialsX Plugin).

- /home and `/back`
- /tpa

And plenty of admin utilities:

`/vanish`, `/god`, `/invsee`, `/repair`, `/enchant`, `/sudo`, `/near`, `/whois`, `/top`, `/jump`, `/jump`

Most built-in commands can be individually enabled or disabled.

---

### Built-In Permissions & Groups

Paradigm includes its own **permission and group system**. 

- Create and manage permission groups
- Group inheritance
- Prefixes, suffixes, weights, and descriptions
- Direct player permissions
- Explicit allow and deny nodes
- Temporary permissions and group assignments

Already using LuckPerms? Paradigm also includes **LuckPerms migration tools** for importing or exporting permission data.

---

### Moderation Tools

Standard Commands for Moderating Players

- Punishment history 
- Active punishment tracking
- Server and network punishment scopes (for Network bans , using MySQL)

---

### Communication Tools

Keep players and staff connected without needing another chat mods.

- Private messages with `/msg` and reply
- Player mentions using `@PlayerName` (inspired by discord mention system)
- Staff chat `/sc`
- Private group chats `/groupchat`
- **CUSTOM **Join and leave messages

![Private Messages](https://cdn.modrinth.com/data/cached_images/01608a40a5aec74de9368d89f7088b131e8fd9cc.png)

---

### Server Announcements

Create scheduled and richly (RGB Support) formatted server announcements.

- Chat broadcasts
- Actionbar messages
- Titles and subtitles
- Bossbars
- Independent schedules
- Random message rotation
- Interactive text components (Hover, click, command)

![Announcements](https://cdn.modrinth.com/data/cached_images/f8eb3598a0dc25f0f9c28bb5b2b3ed0f22390e76.png)

---

### Rich Message Formatting

Paradigm includes its own message formatting system (inspired by mini message format) for supported messages and editors.

- Minecraft colors
- Hex colors (`&#RRGGBB`)
- Gradients and styled text

![In-Game MOTD](https://cdn.modrinth.com/data/cached_images/d3310a386583c554820e482b251b4ab6978b0eb5.png)

---

### MOTD & Server List Customization

Make the server a little prettier before players even join.

- Dynamic server-list MOTDs
- Custom server icons
- Player-count hover customization

![Server List](https://cdn.modrinth.com/data/cached_images/b2a38e9b9fb07f3e41d56be4b947f235f92cb60b_0.webp)

---

### Restart Automation (THE SERVER NEEDS ITS OWN SCRIPT, more on WIKI)

Keep server restarts predictable and friendly.

- Scheduled automatic restarts
- Configurable warning times
- Countdown messages
- Pre-restart commands
- Manual restart scheduling and cancellation

![Restart Scheduler](https://cdn.modrinth.com/data/cached_images/95665b5516330e3b0b78da22bbcbf8f30022bfb6.png)

---

### Custom Commands

Create your own commands without writing a mod.

Custom commands can be configured with structured actions and managed through Paradigm's configuration or dashboard editor.

Perfect for server information, links, shortcuts, rules, and other small server-specific commands.

---

# Modular by Design

Dont need part of Paradigm? Turn it off.

Modules and commands can be configured individually, and built-in command roots can be enabled or disabled through the dashboard or in config.

---

## Economy (optional)

Economy gives each Minecraft server one virtual currency with UUID-based player accounts, offline payments, a balance leaderboard, and a persistent transaction ledger. It runs on Paradigm's configured SQLite (default), MySQL, or MariaDB provider. The module is disabled initially.

### Activation and configuration

Start Paradigm once to generate `config/paradigm/economy.json`. Set `enabled` to `true` and restart the server. Economy reads this file at startup. Changes to it require a restart, including changes to `enabled`. Invalid configuration disables Economy and preserves the file for correction.

| Setting | Default | Description |
| --- | --- | --- |
| `enabled` | `false` | Enables the module, commands, and API operations. |
| `currency.nameSingular`, `currency.namePlural` | `Dollar`, `Dollars` | Names used by the `{name}` format placeholder. |
| `currency.symbol`, `currency.format` | `$`, `{symbol}{amount}` | Display format. Use `{amount}` and optionally `{symbol}` and `{name}`. |
| `currency.decimalPlaces` | `2` | Monetary precision, from 0 to 9 places. Zero gives whole units. SQL records the precision on first use and rejects a different precision for that server. |
| `startingBalance` | `0` | Granted once when each known player first gets an account. |
| `maximumBalance` | `1000000000` | Limit for credits and balance assignments. Lowering it leaves existing balances intact. Withdrawals and outgoing transfers can reduce an existing balance. |
| `payments.enabled`, `payments.allowOfflinePlayers` | `true`, `true` | Controls player transfers through commands and the API. |
| `payments.minimumAmount` | One smallest unit | Minimum transfer. Accepts an exact currency amount, such as `0.01` for two decimal places. |
| `leaderboard.enabled` | `true` | Enables the public leaderboard. |
| `leaderboard.pageSize`, `transactions.pageSize` | `10`, `10` | Page sizes from 1 to 100. |

Money is parsed exactly and stored as signed 64-bit smallest units. At two decimal places, `15.50` is stored as `1550`. Use a decimal point in command arguments. Account balances cannot go negative. Starting balance changes affect new accounts and explicit resets. Existing accounts keep their balances after restarts, renames, and module deactivation.

### Commands and permissions

The table shows suffixes of `paradigm.economy.`. Player defaults follow Paradigm's normal permission rules. Private lookups and administrative actions default to operators. The server console can use commands with an explicit target and `/baltop`. Target arguments accept a known player name or UUID, including offline players. An ambiguous stored name requires a UUID. Transaction and leaderboard pages start at 1.

| Command | Permission suffix | Action |
| --- | --- | --- |
| `/balance`, `/bal`, `/money` | `balance` | View your balance. |
| `/balance <player>` (and aliases) | `balance` and `balance.others` | View another account's balance. |
| `/pay <player> <amount>` | `pay` | Transfer money from your account. |
| `/baltop [page]` | `baltop` | Show the leaderboard by balance descending, with UUIDs breaking ties. |
| `/transactions [page]` | `transactions` | View your transaction history. |
| `/eco give <player> <amount>` | `admin.give` | Deposit a positive amount. |
| `/eco take <player> <amount>` | `admin.take` | Withdraw a positive amount. |
| `/eco set <player> <amount>` | `admin.set` | Set a balance, including zero. |
| `/eco reset <player>` | `admin.reset` | Set the balance to the configured starting amount. |
| `/eco history <player> [page]` | `admin.history` | View another account's transaction history. |

### Companion API

Use `eu.avalanche7.paradigm.api.ParadigmAPI.economy()` from the existing companion API artifact. These asynchronous operations accept a known player's UUID and exact `BigDecimal` amounts in major units. Check `economy.available()` for module activation. Integration mutations are privileged server-side operations. An integration that accepts player input is responsible for authenticating and authorizing its caller.

```java
var economy = eu.avalanche7.paradigm.api.ParadigmAPI.economy();
var context = new eu.avalanche7.paradigm.api.EconomyService.Context(
        "quest_mod", "quest_engine", "Completed the tutorial");

economy.deposit(playerUuid, new java.math.BigDecimal("25.00"), context)
        .thenAccept(result -> {
            if (result.successful()) {
                // result.balance() and result.transactionId() describe the committed mutation.
            }
        });
```

The API also exposes `getBalance`, `has`, `withdraw`, `setBalance` and `transfer`. `has` is a snapshot and cannot reserve funds. Use `withdraw` to spend atomically. Use asynchronous continuations to consume results. Callbacks can run on the storage worker, and Minecraft operations must dispatch to the server thread. A disabled or missing module returns `MODULE_DISABLED`. If a storage error leaves the commit outcome uncertain, the API reports `OUTCOME_UNKNOWN`. Automatic idempotent retries are currently unavailable. Reconcile against the ledger before resubmitting a mutation.

### Storage guarantees

SQL migration V29 creates `economy_currencies`, `economy_accounts`, and `economy_transactions` with indexes for ranked balances and both sides of a transaction. The existing storage network and server IDs define a currency's scope within a database. Keep those IDs stable and include the economy tables in the SQL backup. Paradigm's existing data-provider copy command does not move economy data.

Account creation and its starting credit, transfers, and single-account mutations commit their balance changes and history together. SQLite uses its database write lock, and MySQL/MariaDB use an InnoDB row lock per economy scope. The ledger records before and after balances, the actual difference for set and reset, and the caller's source, actor, and optional reason. History is kept indefinitely.

## License

Paradigm is licensed under **CC-BY-NC-ND-4.0**.

See the [LICENSE](LICENSE) file for the full license terms.

Want to include Paradigm somewhere, create an integration, translate it, modify it, or use it in a way that may not be covered by the license? Feel free to ask :3

I am open to most reasonable requests. Any additional permission must be agreed to in writing first.
---

## Support & Community

Need help, found a bug, or have feature idea?

Come say hi ♡

[![Discord](https://img.shields.io/badge/Join%20our%20Discord-5865F2?logo=discord&logoColor=white)](https://discord.gg/bbqPQTzK7b)

---

## Support Development

Enjoying Paradigm and want to support its development?

[![ko-fi](https://ko-fi.com/img/githubbutton_sm.svg)](https://ko-fi.com/L3L4Z8L38)

Every bit of support helps me spend more time making it better and adding more server things. ♡

---

# Credits

**Paradigm** is developed and maintained by **Avalanche7CZ**.
```
