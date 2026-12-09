# KarlikDuels 2.0.0

Plugin for Paper 1.21.11. Build with `gradle clean build` (Java 21+). Output: `build/libs/KarlikDuels-2.0.0.jar`.

## Commands
- `/lobby <player>` — invite a player (15 seconds).
- `/lobby accept` / `/lobby deny` — accept or decline.
- `/lobby leave` — close the lobby for both players and return them to the configured exit point.
- `/lobby new` — organizer starts another round with the same kit and arena.
- Right-click the diamond sword in the `DUELS` world to select kit, map and a free arena.
- `/arena wand`, `/arena set <name>`, `/arena setspawn1 <name>`, `/arena setspawn2 <name>`, `/arena setmap <arena> <map>`, `/arena list`, `/arena info <name>`, `/arena delete <name>`.
- `/duel reload` — reload configuration files.

## Configuration
- `config.yml`: `settings.duel-world`, invitation and match time, exit coordinates, `kits` and `maps`.
- Kit keys under `kits:` must exactly match kit names in EssentialsX `kits.yml`.
- Add a kit entry under `kits:` to make it appear in the selection menu. Its key is passed to the EssentialsX `/kit` command.
- `arenas.yml` stores arena bounds and map assignment; `spawns.yml` stores each arena's two spawn points.
- `stats.yml` stores KarlikDuels-only wins/kills and losses/deaths.

## TAB placeholders
With PlaceholderAPI installed:
- `%karlikduels_kills%`
- `%karlikduels_deaths%`

The plugin does not replace TAB's scoreboard. Configure a separate TAB scoreboard with `display-condition: "%world%=DUELS"` and use the placeholders above.
