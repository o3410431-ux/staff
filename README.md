# StaffMode

A staff plugin for Spigot / Paper / Purpur servers (including Aternos). Built for Minecraft 1.17+ (compiled against the 1.20.4 API).

## How it works

Every staff command starts with `s`, and **none of them work until you run `/smode`** (the only exception is the server console, which isn't a player and so can't enter staff mode). Run `/smode` again to leave staff mode.

| Command | What it does |
|---|---|
| `/smode` (`/sm`) | Toggle staff mode. Unlocks everything below. |
| `/svanish` (`/sv`) | Toggle vanish: invisible, hidden from the tab list, and you can walk/fly through blocks (spectator mode). Fake leave/join messages are sent to normal players. |
| `/srtp` | **Only while vanished.** Teleports you to a random online player (never the same one twice in a row; skips vanished players and other staff by default). |
| `/slog [username]` | Opens the log panel (see below). With a username it jumps straight to that player's logs. |
| `/swarn <player> <reason>` | Warn a player (they see it if online). Logged. |
| `/skick <player> [reason]` | Kick. Logged. |
| `/sban <player> [reason]` | Permanent ban (goes into the normal server ban list). Logged. |
| `/sunban <player>` | Unban. Logged. |

| `/sinv <player>` | Opens a **read-only** view of an online player's inventory, hotbar, armor, offhand and basic info (health, food, level, mode, world). Click the clock to refresh. |
| `/sinredo <player>` | Gives an online player back the inventory they had when they **last died**. Logged as `INVREDO`. |
| `/smod <player>` | **Owner only.** Add a mod. Works without staff mode. |
| `/sunmod <player>` | **Owner only.** Remove a mod (kicks them out of staff mode immediately). |
| `/slist` | **Owner only.** Show the owner and all mods. |

Staff in staff mode are told when another staff member warns/kicks/bans someone.

## Inventory view and death restore

- **`/sinv`** shows main inventory (top 3 rows), hotbar (4th row), then helmet / chestplate / leggings / boots, offhand, the player's head with info, and a refresh clock. Every click is cancelled, so staff can look but not take or move items. The target must be online.
- **`/sinredo`** uses a snapshot saved at each death (`plugins/StaffMode/deaths/<uuid>.yml`, only the last death is kept; a death with an empty inventory never overwrites it; nothing is saved when `keepInventory` is on). Restoring **never replaces** what the player holds now: items go back to their old slot if free, otherwise any free slot, otherwise they drop at the player's feet. The snapshot is deleted after use, so it can't be run twice. The target must be online.
- Warning about `/sinredo`: the items the player dropped when they died still exist on the ground for 5 minutes. Only use it if the items were really lost (lava, void, despawned), otherwise they can be duplicated.

## The log panel (`/slog`)

A clickable chat panel (title bar, buttons, pages) instead of a chest menu. Everything is a button: hover for details, click to act.

- **Main menu:** `[Search a player]` (fills in `/slog ` for you to type a name), `[All punishments]`, `[Command log]`, and a clickable list of online players (vanished staff aren't shown).
- **Log views:** newest first, `Prev` / `Next` buttons, and on a player's logs a `Show:` row to switch between Everything / Punishments / Commands plus their warning, kick, ban, command and revoked counts. Hover an entry for who, when and the full reason or command.
- `/slog <username>` jumps straight to a player's logs.
- The panel's buttons run `/slog @...` commands. Those are not written to the command log.

Logs are also plain text in `plugins/StaffMode/logs/` (`punishments.log`, `commands.log`). Commands like `/login` and `/register` are logged as `[hidden]` so passwords never reach the log (edit the list in `config.yml`).

Normal `/kick`, `/ban`, `/pardon` (typed by staff or in the console) are also picked up by the punishment log. Ban commands from *other* plugins only appear in the command log.

## Revoking from the panel

There is no revoke command: open `/slog`, find the entry and click `[Revoke]`.

- **Warnings** (`WARN`) can be revoked once. **Bans** (`BAN`) can be revoked while the player is still banned, and only their newest ban. Kicks can't be revoked.
- Clicking `[Revoke]` shows a Confirm / Cancel step (turn it off with `panel.revoke.confirm: false`). Revoking a ban also unbans the player.
- A revoked entry stays in the log struck through and marked "(revoked)", and a `REVOKE` entry records who revoked it. Revoked warnings no longer count in the player's Warnings total.
- Set `panel.revoke.owner-only: true` so only the owner can revoke, or `panel.revoke.enabled: false` to turn it off.

## Customising the panel

Everything under `panel:` in `config.yml` is optional: titles, border and title colours, entries per page, whether chat is cleared when the panel changes, the time format and the colour of every log type. A missing or misspelled value falls back to the default. If you update from an older version, delete `config.yml` once so the new options are generated, then restart.

## Permissions

- `staffmode.use` - use `/smode` and all staff commands (default: ops)
- `staffmode.seevanished` - can see vanished players (default: ops)

Aternos has a LuckPerms plugin if you'd rather give these to a group than op people.

## Installing

1. Build the jar (see below).
2. In Aternos, make sure your server software is Paper, Spigot or Purpur (plugins don't load on Vanilla/Forge/Fabric).
3. Upload `StaffMode-1.0.0.jar` to the server's `plugins` folder (Files tab), then start the server.
4. Edit `plugins/StaffMode/config.yml` if you want. Set `log-timezone` to your own (e.g. `Europe/London`) so log times match your clock.

## Building

**Option A - GitHub (no installs):** create a GitHub repo, upload this whole folder, open the *Actions* tab and run the **Build** workflow. Download the `StaffMode` artifact; the jar is inside.

**Option B - on your PC:** install JDK 17+ and Maven, then run `mvn package` in this folder. The jar is `target/StaffMode-1.0.0.jar`.

## Good to know

- Vanish-with-noclip works by putting you in spectator mode. When you un-vanish you're returned to your old game mode (and moved out of any blocks you're inside). In `config.yml`, `vanish.noclip: false` switches to invisibility + flying only, with no going through blocks.
- If the server stops while you're vanished, you're restored to your normal mode the next time you join.
- `/sban` and `/sunban` use the normal ban list, so they are permanent only.
