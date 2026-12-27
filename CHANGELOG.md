## 1.31.0 — 2026-12-27

- New languages: Dutch, Polish, Indonesian, Japanese, Korean, Turkish, Vietnamese and Greek. All texts are translated, 16 languages in total. Players get the language of their Minecraft client automatically or pick one with `/language`. Vystorm Core 0.92.0 has the same languages for its own menus and the language selection.

## 1.30.0 — 2026-12-26

- Needs Vystorm Core 0.91.0 or newer.
- YAML error handling now comes from Vystorm Core: a config.yml with a typo is still left as it is and reported with line and column, the same as before.

## 1.29.1 — 2026-12-26

- Paid world entry: a teleport the plugin refuses (portal fee not confirmed yet, or the price changed while the destination was prepared) is now refused before other Vystorm plugins act on it. Before, other plugins saw it as allowed and it was cancelled only at the very end.
- Switching between worlds with separate inventories no longer makes the server wait for the disk. The inventory file of the group you leave and its backup copies are written in the background, one after the other. Going straight back still gives you the newest inventory. If the disk fails, the inventory is kept in memory and later switches are refused until it is saved again, so nothing is lost. All pending files are written when the server stops.

## 1.29.0 — 2026-12-20

- Simpler world menus. `/worlds`: the line under the title is gone, "Spawn here" (the spawn of the world you are in) and the visit button come first, the page arrows only show when there is more than one page, and "World management" is now a short "Manage" button. The world details use short names ("Group", "Chunks") so nothing is cut, and the player count is left out where the capacity bar already shows it.
- World management (`/worlds` as admin): the buttons are sorted by use: Create, Import, Groups, Visit worlds, Plugin settings, World selector, then "List in chat" and "Reload" as quieter buttons at the end.
- World page (`/worlds edit WORLD`): the display name under the title only shows when it differs from the world name, the "Nobody is in this world" line is gone (the player count already says it), the overview uses short names (Height, Group, Chunks) and the generator button is just "Generator". The last tab is now "Danger" instead of "Danger zone", the exact fee field is "Exact fee", and several shorter tab names in French, Italian and Portuguese fit the screen. The Access and Border tabs no longer repeat the tab name as a heading above their settings.
- Translation fixes: "Generator" in French, Italian and Russian, the inventory group in French, and "World management" in French, Portuguese and Russian.

## 1.28.0 — 2026-12-18

- **Taller vanilla mountains: `/worlds height WORLD extend-up 512 terrain tall`.** Off unless you ask for it. With a raised top, vanilla terrain normally still ends near y 256, so the new room stays empty. With `terrain tall`, in new chunks the part of normal and Large Biomes land above y 128 grows up to about 2.5 times as tall (with a top of 512, the highest vanilla peaks reach about y 430; a lower top gets less), and amplified land loses its old ceiling. Land below y 128 is generated exactly as before. Existing chunks never change. Where new mountains meet land that already exists, they start at the height that land had and rise to their full height over 128 blocks, so there are no cliff walls at the border; a background job finishes that band right after the restart, like the other joins. You can add it in the same command as `extend-up` (one restart) or later on its own (`/worlds height WORLD terrain tall`, the top must be 384 or more). It cannot be switched off again, because new land would then end in walls next to the taller land. Worlds whose land comes only from a generator plugin are not changed by it.
- `terrain tall` in a world with generator zones (for example normal Large Biomes land with a Vystorm Strata zone): the vanilla land of the world gets the same 128-block join next to the land that already exists. The land of a zone made by a generator plugin is left as that plugin makes it, and inside a zone edge only the vanilla share is joined. The joins between the zones work as before. Because a zone edge keeps each side at its own height, the taller vanilla land fades out within 128 blocks of the land of a generator plugin: at the edge it has exactly the height it would have had without `terrain tall`, so the rock walls there are no higher than before.
- Good to know: in a world with a new height (`terrain tall`, and also `extend-down` alone) vanilla draws ravines differently in new chunks, so a ravine can stop at the edge of the old land. With `extend-down` a few deep features (gravel, lava springs) also land in other places. That is how vanilla generation works with another height. The land itself matches: below y 128 it is the same as before.

## 1.27.0 — 2026-12-18

- **Taller overworld: `/worlds height WORLD extend-up NEW_TOP_Y`.** The counterpart of `extend-down`: it raises the top of the overworld (for example from 320 to 512; a multiple of 16, at most 2032) after a confirm step and a server restart. Existing chunks keep every block; above them is open sky up to the new top. The server would give that new sky the plains biome in old chunks (wrong sky and fog colour, music and weather when you build up there), so Vystorm Worlds copies the biome of each column's old top upward, in the same background job that fills the underground after `extend-down`. Vanilla land is generated as before; generators that use the world height (Vystorm Strata) can build higher in new chunks. Both directions work in one change: `/worlds height world extend-down -256 extend-up 512` (one restart). `/worlds height WORLD` shows the bottom and the top and offers both. A world can still only grow.
- After a height change the server writes "Ignoring heightmap data for chunk ..." four times for every old chunk the first time it loads (it rebuilds those height maps, which is correct). On a big world that were millions of lines; while the old chunks are finished Vystorm Worlds hides exactly that line and logs how many it hid at the end.
- `/worlds height WORLD cancel` before the restart now writes back the height the worlds have. Before, it removed the height files of the data pack, which would also have taken back an earlier, finished `extend-down`.

## 1.26.2 — 2026-12-17

- Everything is on by default again (with Vystorm Core 0.85.0 or newer): a new install starts with all features on, exactly as shipped, and there is no "click to set it up" line any more. Switch off what you do not want in `/vadmin features VystormWorlds` or in the setup wizard (`/vadmin setup VystormWorlds`), which is now optional. Noisy chat messages are off by default. A server that installed this plugin with Core 0.84.0 and never changed it gets its features switched on once when Core 0.85.0 starts; anything you chose yourself stays as it is.
- Generator zones with TerraformGenerator: the server crashed when TerraformGenerator's structures (ancient cities) were placed in chunks near a zone edge, because TerraformGenerator only works on the server's own region. Its populator now runs only in chunks that are wholly its own, and a populator of another plugin that fails near an edge can no longer stop the server.
- Generator switch and joining old land (`/worlds generator ... from`, zone changes in a world that was already played): the background job no longer asks the disk on the main thread whether a chunk exists. With a slow generator plugin the server stood still for 20 to 30 seconds after a restart.
- Zones in a world whose own generator makes no land (VoidGen and other void generators): `/worlds zones` refused only the zone generators, so the change was saved and the whole world stayed unloaded after the restart. The world's own generator is now tried too, and the change is refused at once with the reason.
- Inside: the code is split into smaller parts by feature, the way Vystorm Core is. Apart from the points above, commands, permissions, configs and saved data stay the same.
- Requires Vystorm Core 0.84.0 or newer.

## 1.26.1 — 2026-12-16

- Game mode profiles: when a player's game mode changed, the swap to the other profile came one tick later. Items the player got in that tick (a command or a plugin giving items right after `/gamemode survival`) were saved into the profile of the old mode and were missing from the new one. The swap now happens with the game mode change itself.

## 1.26.0 — 2026-12-15

- Idle unload leaves worlds alone that hold chunks loaded on purpose (`/forceload` or a plugin chunk ticket). Before, it unloaded the host worlds of Vystorm Virtual Worlds after 15 minutes, and farms there stopped learning.
- **Generator zones in a world that was already played join the old land.** When you add, change or remove zones of a world that has land, Vystorm Worlds writes down which chunks exist at the load that applies the change (the next restart, or "Load again"). New land next to them, whatever generator makes it (vanilla, Large Biomes, Vystorm Strata 1.8.3, another plugin), is joined to the old land over 64 blocks: heights run over smoothly, big differences get rock steps, seas meet at sea level. The band is made in the background right after the load; `/worlds zones WORLD` and the zones page of the menu show the progress. Land that exists never changes. Adding a further generator later works the same way. Edges between two zones stay as they were. Switches: `zones.join-old-land` (on) and `zones.join-band` (16 to 256).
- **Stable edges across Minecraft updates.** Vystorm Worlds remembers with which game version each world was loaded. At the first start on a new version it compares the new version's vanilla land with the old land along the border of everything that exists (from the terrain settings, no chunk is generated for it). Only where the land really changed, new land is joined to the old land like above; otherwise nothing happens. The console says in one line what it found. Switch `version-join.enabled` (on), `version-join.threshold` (middle difference in blocks, 3) and `version-join.band` (64).
- A world with generator zones can now switch its vanilla land between Large Biomes and normal (`/worlds generator WORLD switch large`): the land between the zones changes, the zones stay. Together with zones, an existing world becomes a mixed world (Large Biomes plus Strata and other generators) joined to the land it had.

## 1.25.0 — released with 1.26.0 (2026-12-15)

- **Folia: new worlds at the next restart.** `/worlds create NAME [TYPE] [generator:..]` (or "New world" in the menu) writes the world into the Vystorm Worlds data pack and answers that it becomes active after the next restart; the server then makes it (normal, flat, void, nether or end land, a plugin generator or a preset such as the cave world). After the restart it is a normal Vystorm Worlds world: in `/worlds list` and the menu, reachable with `/worlds tp` (a safe spot, teleported asynchronously), `/worlds setspawn`, generator zones and `/worlds pregen`. Worlds waiting for the restart are listed with "after the restart". A seed of its own, `structures:false` and `with-nether`/`with-end` are not possible there and say so. Worlds that start at once without a restart stay part of the paid Vystorm Virtual Worlds add-on.
- **Folia: remove a world at the next restart.** `/worlds delete NAME NAME` takes a world made this way out of the data pack, moves the players in it to the main spawn, and at the next start moves its folder to `plugins/VystormWorlds/backups/` (never deleted). `/worlds delete NAME cancel` undoes it until then. A world that was not made yet is removed at once.
- The create dialog opens again on Minecraft 26.3 servers, which refused two of its field names.
- **Folia: generator zones and the pre-generator.** On Folia, Vystorm Worlds makes the generator zones (joined edges, underground) of the worlds the server loads at start and runs `/worlds pregen` with its governor; chunks are loaded and edges repaired on their own region's thread. Everything that creates, loads or unloads worlds while the server runs (create, clone, import, instances, templates, idle unload, delete), inventory groups, world rules, teleports, portal links and menus stay off there, with one clear line per command.
- **Generator zones on the server's own worlds.** `/worlds zones world add ...` now works for the main world and for datapack dimensions too: Vystorm Worlds names itself as their generator in bukkit.yml (config/paper-global.yml on 26.4), and the zones apply from the next start. The plugin loads at STARTUP for this.
- Game mode profiles (`groups.game-mode-profiles`) are on for new servers; existing configs keep their value.
- `/worlds snapshots restore` works for offline players: the snapshot is applied at their next join, with a message. Multiverse game mode profiles are imported as group@mode; profiles of players the server does not know yet are kept and applied at their first join.
- `/worlds set WORLD end-exit` is refused on worlds that are no end world.
- For add-on authors: `VystormWorldsApi` can now take a subcommand under `/worlds` (`registerSubcommand`), decide the inventory group of a place (`registerGroupResolver`, `reconcileGroup`) and add a footer button to the world list (`registerMenuEntry`). Nothing changes for servers without such an add-on.
- **Players never land inside rock when their world is gone.** The plugin remembers the world of every player at each world change and quit; when that world was deleted, renamed or did not load, the player comes back at a safe spot of the main spawn with a short line instead of at the old coordinates in the main world. Players in a world that is unloaded or deleted now also go to a safe spot (spawn chunk loaded, no lava, void or suffocation) instead of the bare spawn point.
- A world whose folder is gone at start (moved, deleted, a drive not mounted) is no longer made again with new land under the old name: it stays in worlds.yml with a load error and a clear console line; `/worlds load WORLD` makes it new on purpose.
- **First visit of an empty world no longer fails with "No safe spot found".** The server unloaded the freshly loaded chunks of a world without players before the safe-spot search ran; they are now held with a short plugin ticket until the teleport is done.
- Safe-spot search goes straight down the target column when nothing is found near the target: a spawn set high in the air (as Multiverse stores it) or on a snow layer no longer ends in "No safe spot found".
- Permission `vystormworlds.groups.bypass` (not given to ops by default): the holder keeps one inventory in every inventory group, for builders and admins.
- **Maintenance lock per world.** New property `maintenance` (toggle on the Access tab, `/worlds set WORLD maintenance true`): only players with `vystormworlds.maintenance` (op) may enter or stay; everyone else is moved to the main spawn at once and told why. Saved only while on, so worlds.yml stays as it was.
- **`/worlds move FROM TO`** and "Move everyone" on the world page: everyone in one world goes to the spawn of another, each with a safe teleport and the entry rules of the target; one summary line says how many arrived.
- **Move from Multiverse in one step.** `/worlds import multiverse` lists what Multiverse-Core, Multiverse-NetherPortals, Multiverse-Inventories and PerWorldInventory left in the plugins folder and what would change; `/worlds import multiverse apply` (or the "From Multiverse" part of the import page) takes it over: worlds with seed, generator, alias, spawn, game mode, difficulty, PvP, animals and monsters, hunger, player limit, entry fee (money), respawn world, spawn chunks, autoload and hidden; nether and end links; inventory groups (a world that had no group keeps its own inventory in a group of its own); and the saved inventories of Multiverse-Inventories (inventory, armour, off-hand, ender chest, experience, health, hunger, effects). worlds.yml is copied first. Worlds that are here already keep their type, seed and generator; a player who already has an inventory in a group keeps it, so running it twice changes nothing. Worlds without a folder are skipped. Everything that does not carry over (item fees, portal scale, world blacklists ...) is listed.
- **Inventory groups keep the max-health too.** New part `max-health` in `groups.separate` (on for new installs): the base value of the max-health attribute travels with the group; bonuses of other plugins are left alone. Existing servers keep their list and can add it.
- A group swap holds a lock on the player: a second swap that another plugin starts in the middle (from an inventory-close or game-mode event) waits and is made a moment later, instead of reading a half-changed player.
- `/worlds groups selftest` checks on your server, with its disk and its item format, that a swap keeps everything: items read back, atomic write, A to B and back, a failed save keeps the player unchanged, the lock. It works with a made-up player in its own folder and never touches real player files.
- **Own pregenerator, no Chunky needed.** `/worlds pregen WORLD [RADIUS] [center X Z|spawn] [square|circle]` (and pause, continue, cancel, status), or the "Pregenerate" button on the world page. Nearest chunks first, in the background on Paper and within a few milliseconds per tick on Spigot, slower while the server is busy, saved and resumed after a restart. Chunks at zone edges are made only once their land is ready, so they always get their joined edge.
- Pregenerator: **pauses by itself** when the server is busy (`pregen.governor.pause-mspt`, goes on only when clearly back), when free memory runs low, outside the hours in `pregen.governor.hours` ("22-6"), and optionally while players are online (`max-players`, `only-when-empty`); joins and quits are checked at once. A **memory brake** makes fewer chunks at once while the heap or the number of loaded chunks runs high.
- Pregenerator: **speed cap** in chunks per second (`pregen.max-chunks-per-second` or `/worlds pregen speed N`), shown in the menu and the status.
- Pregenerator: **several jobs** per world and across worlds run one after another and are all saved; `/worlds pregen all [RADIUS]` lines up every loaded world (nether and end too). Worlds can be named by key, e.g. `minecraft:the_nether`.
- Pregenerator: **more shapes**: `rect X1 Z1 X2 Z2`, `polygon X Z X Z X Z ...` and `zones BAND` (only the land along generator zone edges).
- Pregenerator: **progress** as a boss bar for the starter and admins who turn it on (`/worlds pregen bar on`), an ETA that does not jump with one slow minute, and placeholders `pregen_state`, `pregen_world`, `pregen_percent`, `pregen_done`, `pregen_total`, `pregen_rate`, `pregen_eta`, `pregen_jobs`. New chunks are counted when the server really made them (Spigot counted half-made neighbours as old before).
- Pregenerator: **run log** `pregen/history.log` and `/worlds pregen history`; **console commands** when a job is done (`pregen.on-done.commands`, no web hooks); `--yes` instead of `confirm` from the console; optional `pregen.settle-seconds`.
- Pregenerator: on Spigot a chunk that took longer than the per-tick budget is paid back with quiet ticks, so the server stays near its target.
- **Trim**: `/worlds pregen trim WORLD RADIUS|rect ..|polygon .. [inhabited SECONDS]` counts which chunks outside the area (or with little time spent in them) would go. Nothing is deleted until `confirm`, and even then only at the next server start, before the world loads, after a backup copy of every region, entities and poi file it changes. Never automatic.
- **Zone edges are finished even when the server itself had to wait.** A chunk at an edge that a forceload or another plugin's teleport loaded before its land was ready used to stay without its joined edge for good. It now gets the edge by itself as soon as the land is ready (listed in `plugins/VystormWorlds/zones/`, even across restarts).
- The edges near the spawn are prepared more densely, so "100 %" really covers the edges within `zones.prepare-distance` (1500 blocks). The menu, the log and the README now name that distance next to "wait for 100 % before a pre-generator".
- Zone edges come out the same in every run with the same seed: rough heights of land that was still being worked out are no longer kept.
- The generator name `vystormworlds:caves` works like `preset:vystormworlds:caves`.
- Paper 1.20.6: `/worlds create` no longer builds 121 vanilla chunks around the spawn at once, so zones added right after creating a world are zone land there too.
- Two switches for a deeper overworld: `deep-height.drain-lava` (new vanilla chunks get open deep caves, on by default) and `deep-height.own-underground-new` (new chunks of plugin generators such as the cave preset get Worlds' own underground below the old bottom, on by default).
- **Change the generator of an existing world.** New land can become vanilla Large Biomes (recommended) or normal vanilla, a plugin generator can be added, and a plugin generator can be removed so that new land is vanilla again. Land that already exists never changes.
- The change can start at the edge of the land that exists, or from a distance: `from 3000` first generates the land up to 3000 blocks from the spawn as it is now, and new land beyond that gets the new setting.
- New land next to the old land is joined to it over 64 blocks (`band` sets 16 to 256): heights run over from the old land with broad rock steps where they differ a lot, seas meet at sea level, and steep joins show rock instead of grass. The band is generated in the background right after the restart, so the join is finished soon.
- After that the world needs nothing of Vystorm Worlds: the vanilla setting is stored in the world itself and a removed generator plugin can be uninstalled.
- Works for the server's main world and for worlds made with `/worlds create`. Command: `/worlds generator WORLD` (status), `... switch large|normal [from BLOCKS]`, `... remove [large|normal]`, `... add GENERATOR`, `... cancel`. Menu: world page, button "Generator of new land". Every change is confirmed once and needs a server restart; the old settings are kept as backups.
- Adding Vystorm Strata hands the world to `/strata adopt`, which joins Strata's land to the old land itself.
- **Make the overworld deeper.** `/worlds height WORLD extend-down -256` lowers the bottom of the overworld (the top stays). After one confirm and a restart, new chunks reach down to the new bottom, and the chunks that already existed are filled below their old bottom in the background: vanilla worlds with the underground of their own generator (deepslate, ores, caves, aquifers, cave biomes), worlds with a plugin generator with a vanilla-like underground made by Worlds. The old bedrock floor goes; nothing above it changes. Deep caves are not flooded with lava: lava stays in the lowest rows, as at vanilla's bottom. The height is one setting of the whole server, so all normal worlds get deeper together; the command lists them first. Raising the bottom or lowering the top is refused.
- The background jobs of a generator change no longer write their progress file on the main thread; on a slow disk that stopped the server for up to 15 seconds. They also load chunks the way Spigot supports.

## 1.24.0 — released with 1.26.0 (2026-12-15)

- **Generator zones: several world generators in one world.** For example normal Minecraft land around the spawn, Vystorm Strata far in the north and another generator plugin far in the south. The edges are joined with slopes, terraces, cliffs and ways across, or with a sea channel.
- Everything is in the menu: `/worlds edit WORLD`, button "Zones". "Directions" sets a generator and a start distance for north, east, south and west; areas with limits and a zone "all around" are possible too. Zones can be changed, switched off, reordered and deleted. The command is `/worlds zones WORLD`.
- **Mix:** generators can also share the whole world in large regions, like very large biomes. Set the width of a region and the share of each generator; what is left stays the world's own land, for example vanilla large biomes. Menu: "+ Mix", command: `/worlds zones WORLD add mix 3k GENERATOR`.
- Fixed for Minecraft 26.4: a world with its own build height and a generator plugin got normal Minecraft land, because Paper 26.4 no longer reads `bukkit.yml`. The generator is now written to `world-generators` in `config/paper-global.yml` there. If such a world runs without its generator, the log says so.
- Very high edges and edges below lakes and rivers stand in rock steps with buttresses; water runs over them as a cascade. Canyons and deep hollows that reach an edge run out as a slope of rubble.
- With Vystorm Strata 1.8.3 the zones of one world can use different Strata landscapes, for example alps next to canyon.
- **New generator "Cave world"** (`preset:vystormworlds:caves`), built in: one huge cavern under a roof of rock that reaches almost to the build limit, with hills, lakes, mountains and stone pillars inside, huge masses of rock hanging from the roof so that you see rock overhead from almost anywhere, glowing vines and dripstone under them, a few sky holes, and forest on top of the roof. Use it for a whole world or as a zone, for example `/worlds zones WORLD add east 2000 preset:vystormworlds:caves`. Next to other land its edge is a high mountain flank with gates into the cavern and a long way up to the forest on the roof. Normal worlds only, no own build height.
- Only new chunks are affected. Existing chunks are never changed, also when a zone is changed or deleted. Worlds without zones generate exactly the same land as before.
- A generator is tried before it is accepted. One that fails, makes floating islands or builds too high is refused with the reason, and a world whose generator plugin is missing stays unloaded instead of growing wrong land.
- Generators that need a long time (Vystorm Strata 1.8.3 or newer) work out the land at the edges in the background, with the progress in the menu. The rest of the server keeps running.
- Needs Paper 1.20.6 or newer and a world made with `/worlds create`. On Minecraft 26.4 it also needs Vystorm Core 0.85.4 or newer, because the current Paper builds there ignore world generators of plugins and Core corrects that. It does not work in the server's main world and not on Spigot. There the zones are off and everything else works.
- A player who comes back at a place that has become an unfinished zone edge is put on the surface at the spawn until it is ready.
- New setting `zones.prepare-distance` in config.yml: how far from the spawn edges are worked out ahead.

## 1.23.1 — 2026-12-12

- French, Italian, Brazilian Portuguese and Russian: the help, usage and confirm lines now name the real commands. Before, they showed made-up command words (for example `/worlds supprimer` to confirm a delete in the console), so following them did nothing.
- The same four languages now call the spawn "spawn" (or "point d'apparition") in the selector, the world settings and the arrival messages instead of wrong machine words such as "fish spawning". Tab completion in French and Russian now offers a typable word for `nether` and `same`.

## 1.23.0 — 2026-12-09

- New installs start with all gameplay features off. They switch on when you run the setup wizard: Vystorm Core shows admins a "Click to set it up" line when they join, or type `/vadmin setup VystormWorlds` (from the console `/vadmin setup VystormWorlds all`). Existing servers keep their current settings. The setup offers four groups: respawn and travel, separate inventories per world group, world and entry rules, and world borders with border events. World management, the selector, linked portals, scheduled resets and the menus stay on.
- Requires Vystorm Core 0.84.0 or newer.

## 1.22.2 — 2026-12-07

- Requires Vystorm Core again (the no-Core Lite mode was removed).
- Border event warnings and the world reset countdown no longer write chat lines. A bell (warnings and countdown) or a beacon sound (border back to normal) plays and the text shows in the action bar. Set `border-events.chat: true` or `reset.chat-warnings: true` to get the old chat lines back.

## 1.22.1 — 2026-12-06

- Invalid registry edits now leave the current worlds active. Partial inventory-group saves preserve gear from temporarily disabled categories.
- World copies start with automatic resets disabled. Scheduled resets rotate their own backups, archive legacy dimension terrain and roll back interrupted moves.
- Deletion backups include settings and family links. Admins can restore ordinary worlds by backup stamp and preview deletion-backup cleanup.
- Return travel respects the border and forgets positions from earlier generations. Linked portals report unavailable destinations and automatic dimension links work on the return trip.
- Players can turn off arrival titles, retain their Favorites filter and see warnings during timed visits and border events.
- Setup explains backup coverage and offers separate inventories for each new world family. Reload retries repaired visit and exploration files.

## 1.22.0 (2026-12-03)

- The selector checks current access before travel and asks once per payable price. Favorites follow the server switch, and both selector views have a shortcut to the main menu.
- Occupied worlds require confirmation before unloading. Sending another player now reports the teleport outcome. Visit and template commands suggest valid arguments.
- The chest menus page through every import folder and inventory group. Admins can choose a folder's type and inventory group before import and enter a biome provider when creating a world in either menu.

Worlds now starts even when Vystorm Core is missing or too old. In Lite mode, admins can create a normal world with `/worldslite create farm`, visit its spawn with `/worldslite tp farm`, and reopen it after a restart with `/worldslite load farm`. The console and joining operators receive a notice when Lite mode is active. Install Core 0.66.0 or newer for menus, automatic loading, separate inventories and the full set of world settings.

## 1.21.0 — 2026-11-27

Everything an admin or player does with Vystorm Worlds now works from the menu; every `/worlds` command stays and works as before (console, scripts, the same messages). This version also contains the unreleased 1.20.0 step (the last two points).

- World management (`/worlds admin`, `/vmenu` → Admin): the list shows each world's state (loaded, not loaded, load error), the players inside and the settings Worlds manages for it (for example "Noon, Clear, Border 2000, Creative, PvP off"). New buttons: New world, Import folder, Visit worlds (templates), World groups and Reload.
- New world page (click a world) with the tabs Overview, Rules, Travel, Access, Border, Spawn, Copies and Danger zone. Overview shows type, seed, generator, build height, group, chunks, entities and who is inside, with Go there, Send player, Load, Info in chat and the settings dialog.
- Settings are no longer saved one by one on Vystorm Screens: changes are collected (marked "pending") and saved together with "Apply", which first lists every change. "Discard" drops them, "Copy command" writes the exact `/worlds set ...` commands into the chat with a copy button. The same checks as `/worlds set` apply, so the menu never accepts a value the command would refuse.
- Spawn: "Set here" (as `/worlds setspawn`) or "Pick spot": point at the spot in that world (Vystorm Core 0.71.0 or newer). Border centre: "Centre here" or "Pick centre". Linked nether, end and respawn world are chosen from the list of worlds.
- Send player: choose online players in Core's player picker and send them into the world, the same as `/worlds tp WORLD PLAYER` (on an older Core: type the name).
- Danger zone: Unload asks first and says how many players are inside; Regenerate (same seed, random seed or your own) and Delete need the world name typed into the form, as the commands ask today; players inside are moved to the main world first. Copy world asks again when players are inside. Server worlds offer none of these.
- New world: a form with name, type, generator, seed, structures, linked nether and end, group and custom build height. It shows the exact `/worlds create` command, names a problem (name taken, bad option) before anything happens, creates after one confirm and then opens the new world's page. Without Vystorm Screens the create dialog opens as before.
- Import folder: the folders `/worlds import` finds, each with an Import button (type as detected or chosen, group), asking first. Visit worlds: every template with Open/Close and a form for a new one (`/worlds template ...`). World groups: which worlds share inventories.
- Game rules: with Vystorm Control installed, the world page has a "Game rules" button that opens Control's game rules for that world. Vystorm Worlds has no game rule editor of its own.
- Every page also works as a chest (Spigot, Paper 1.20.6 without the client mod, screens off), with the same tabs; a pick started from the chest comes back to the same tab. Each chest item names the command it runs. A chest click changes one setting at once, as before.
- New audit log, switch `audit.enabled` (on): one line per admin action from the menu or from `/worlds` (create, import, load, unload, delete, regenerate, copy, settings, spawn, sending players, templates, reload) in `plugins/VystormWorlds/log/<year-month>.log` with time, who, world and the exact command. The world page shows the newest line. Old log files are never removed by the plugin.
- Who sees what: each menu button needs the permission of its command (`vystormworlds.use` or `vystormworlds.admin`) and its feature switch; buttons a player may not use are not shown, settings are shown locked. Nothing changes for permissions: without a node set, operators may do everything and players what they could before; a node that is set decides, also for an operator.
- Texts in all seven languages.
- Still requires Vystorm Core 0.66.0 or newer. The pickers (player picker, "Pick spot", "Pick centre") and chests that keep their tab after a pick need Core 0.71.0; on an older Core those buttons are left out or ask for a typed name.
- New in the world selector (`/worlds`, `/vmenu` → World): an "Arrive at" choice between "World spawn" and "My last spot". It is the same personal setting as `/worlds arrival spawn|last` and runs the same code: it decides where a left-click in the selector and `/worlds tp WORLD` take the player. In the chest selector it is a button in the bottom row that switches between the two. It is left out while `teleport.return-to-last-position` is off, as the command is.
- New Visit button in the selector when visit-world templates are open (`templates.enabled`): it opens a short list of the open templates with their terrain, time and inventory rule and a Visit button each, the same as `/worlds visit NAME`. While a player is on a visit, the selector shows a Leave button instead, the same as `/worlds leave`. Both are also in the chest selector and the chest list.

## 1.19.0 — 2026-11-22

- Ranking for boards: with Vystorm Core 0.67.0 or newer and Vystorm Boards 1.21.0 or newer, a board can show the players who have explored the most worlds (`worlds:explored`), for example `{type: top, source: "worlds:explored", rows: 10}` with a `text` element above it as the heading. It counts the different worlds of `worlds.yml` a player has entered; hidden worlds and Core's visit worlds do not count.
- Counting starts with this update, so the ranking begins empty and fills as players move between worlds. The counts are kept in the new file `explored.yml` (player, last known name and world names, no positions), which lists offline players too and is written at most once a minute and when the server stops. Going back to 1.18.1 is fine: older versions ignore the file.
- The same ranking works as placeholders in every text that shows Vystorm placeholders: `%vystorm_worlds_top_explored_1_name%`, `%vystorm_worlds_top_explored_1_value%`, `%vystorm_worlds_rank_explored%` and more, listed in the README. `/vadmin placeholders rankings worlds` shows it with its name in seven languages.
- New switch `rankings.enabled`, on by default and listed in `/vadmin features` in seven languages. Off, the ranking is removed at the next `/worlds reload` and nothing is counted; the counts already kept stay.
- The plugin still runs with Vystorm Core 0.66.0 or newer. On a Core older than 0.67.0 it offers no ranking and everything else works as before.

## 1.18.1 — 2026-11-20

- `/worlds info WORLD` now ends with a line about the world's backups in `plugins/VystormWorlds/backups`: how many come from regenerating, how many from deleting, and how much disk space they take together, in all seven languages. The line appears only when the world has backups.
- The line also says how many backups scheduled resets keep (`reset.keep-backups`), because only scheduled resets remove old ones. Copies left by `/worlds regen` and `/worlds delete` stay until you remove them yourself.
- The size is counted in the background, so a large backup does not hold up the server.

## 1.18.0 — 2026-11-20

- A `config.yml` with a YAML syntax error is never changed: the console names the line and column of the error on start and on `/worlds reload`, the reload answers with the same position and keeps the last working settings instead of falling back to the defaults (`worlds.yml` is still reloaded).
- `/vadmin features` shows every switch of the plugin with a readable name in the admin's language, for example "Return to the last position" instead of "Teleport › Return to last position".
- "Start border event now" in the world menu with `border.enabled` off now answers "This needs “World border” (border.enabled), which is switched off on this server." instead of "This feature is switched off on this server.", because the border events switch itself is on.
- The world menu shows a world's settings as lists on Vystorm Screens: the tabs "World rules", "Travel and appearance" and "Borders and resets" have one row per setting with its name on the left, the current value on the right and a one-line description below, in all seven languages. Before, they were small tiles with cut names. The same descriptions now appear in the world's page of `/vsettings`. Players without screens see the menus as before.
- The plugin now registers Vystorm Core's update check for its SpigotMC page, like the other Vystorm plugins, so admins hear about a newer version. The README names the platforms it was tested on (Paper and Purpur 26.2, Paper 1.20.6, Spigot 26.2).
- Requires Vystorm Core 0.66.0 or newer. Update Core before you update this plugin.

## 1.17.0 — 2026-11-18

- Requires Vystorm Core 0.65.0. Update Core before you update this plugin.
- Every feature can now be switched on and off. All switches are listed in `/vadmin features` with a one-line description in all seven languages, and a change applies at once (only `tutorial.enabled` needs a restart). Core adds the new switches to your existing `config.yml` with their comments; a missing switch counts as on, so nothing changes until you switch something off.
- New switches for worlds: `management.enabled` (create, import, load, unload, clone, regen and delete), `border.enabled` (border size and centre; border events need it too).
- New switches for players: `selector.enabled` (world selector, Core main menu entry, `/worlds tp WORLD`, `/worlds WORLD`, `/worlds spawn`), `favorites.enabled`, `teleport.safe-spot.enabled`, `portals.enabled` (linked nether and end; off means vanilla portals).
- New switches for rules: `world-rules.enabled` (game mode, difficulty, PvP, mobs, hunger, flying, time and weather lock, spawn chunks), `entry-rules.enabled` (entry permission, price and player limit).
- New switches for administration: `admin-menu.enabled` (admin menu, world menu and settings dialog; every action stays available as a command), `tutorial.enabled`.
- Older keys keep their names and now also show in `/vadmin features`: `groups.notify`, `teleport.return-to-last-position`, `portals.sync-vystorm-portals`, `respawn.same-world`, `delete.backup`, `selector.show-locked`.
- A command of a switched-off feature answers "This feature is switched off on this server." It is also gone from tab completion and help while the switch is off. The menu entries disappear while their switch is off. Saved worlds, favorites, links and per-world values stay.
- Placeholders: the plugin registers the namespace `worlds` with 10 values (the player's world, its group, kind, players, limit and next reset, the number of worlds, template visits). Examples: `%vystorm_worlds_world%` and `%vystorm_worlds_world_players_lobby%`. They work in Vystorm texts and, through PlaceholderAPI, in other plugins. A value of a switched-off feature is empty.
- Tab completion and help follow a switch at once, without registering the command again.
- README: the licence line now says GPL-3.0, the Spigot resource is named, and the compatibility line says what the build checks.

## 1.16.0 — 2026-11-17

- Requires Vystorm Core 0.64.0 or newer. Update Core before you update this plugin.
- The order in which Vystorm plugins react to the same event is now set in one place, Vystorm Core (`event-order` in Core's `config.yml`). The world entry rules (who may teleport into a world) now deny before other plugins act.
- License: GPL-3.0 from this version. Earlier versions stay under the MIT License.

## 1.15.0 — 2026-11-16

- Four more features can be switched off on their own in `config.yml` (and in Core's feature switches): scheduled world resets (`reset.enabled`), shrinking border events (`border-events.enabled`), visit-world templates (`templates.enabled`) and custom build heights for new worlds (`build-height.enabled`). All are on by default, so nothing changes until you turn one off.
- A switched-off feature answers "This feature is turned off on this server." and does nothing. Saved schedules, templates, backups and worlds are kept; players already on a visit can still leave, and existing worlds with a custom height keep loading.

## 1.14.0 — 2026-11-15

- Rebuild the world selector, admin overview and world settings as Core Panels, with search, favorites, paging and editable settings.
- Keep all three chest menus as fallbacks for unavailable panels. No item-storage menus are present; creation and typed-name confirmation dialogs remain available.

## 1.13.1 — 2026-11-14

- Fixed: `/worlds template` with no templates now says so and shows how to create one, instead of printing nothing.

## 1.13.0 — 2026-11-12

- World border editor: new world properties `border` (size in blocks, `off` = untouched), `border-center` (`spawn` or `X Z`) and `border-event` – in the world menu, the settings dialog and `/worlds set`. A shrinking border event (schedule like resets: `daily 20:00`, `weekly sat 18:00`, …) shrinks the border to a share of its size, holds it and lets it grow back; players in the world are warned 5 and 1 minutes before. Admins can also start an event from the world menu. Settings under `border-events`.

## 1.12.0 — 2026-11-11

- Scheduled world resets: `/worlds set WORLD reset "daily 04:00"` (also `weekly mon 04:00`, `every 3 days 04:00`, `off`) regenerates a farm world on schedule – with the same or a new random seed (`reset-seed same|random`). Players in the world are warned 10 minutes and 1 minute before; the old terrain goes to backups like `/worlds regen`, and only the newest `reset.keep-backups` (3) per world are kept. Server worlds are never reset.

## 1.11.0 — 2026-11-11

- Short tutorial in the main menu (/vmenu → Tutorials) in all seven languages.
- Unknown setting messages now point to Tab completion.

## 1.10.0 — 2026-11-10

- First-run setup: when the plugin is installed for the first time, admins answer a few questions or take the recommended settings, with a preview before anything is saved (needs Vystorm Core 0.54.0 or newer).
- All settings, including extra configuration files, appear in Core's new `/vadmin config` menu.

## 1.9.0 — 2026-11-07

- Add reusable flat/island visit-world recipes with temporary inventory rules, durable Core recovery and timed return retries.
- Include all seven bundled languages and targeted persistence, ownership and cancellation tests.
- Preserve Bukkit/Spigot fallback paths and existing Paper behavior.

## 1.8.0 (2026-11-07)

- Support custom-height datapack dimensions on CraftBukkit/Spigot 26.x using the server startup loader, canonical named folders and correctly bound plugin generators.
- Bukkit live clones flush saved chunks through the real server command; world rules run after respawn and portal routing uses Bukkit events.
- Use shared Core compatibility adapters for Bukkit/Spigot rich text, menus and the server operations used by this plugin.
- Requires Vystorm Core 0.51.0 for Core integration. Server acceptance is recorded separately; a successful build alone does not establish runtime compatibility.

## 1.7.0 (2026-11-06)

- Add complete French (`fr`), Brazilian Portuguese (`pt_br`), Italian (`it`) and Russian (`ru`) language bundles. Minecraft client locales and the Core language selector choose them automatically.
- Validate packaged language keys, placeholders, formatting and tutorial coverage in server-loader tests.

# Changelog

## 1.5.0 (2026-11-03)

### Changed
- Runs on Paper 1.20.6 – 26.x. Java 21 bytecode and minimum API 1.20.6; requires Vystorm Core 0.48.0 for portable dialogs, inventory views, item snapshots and attributes.
- Native dialogs on newer servers, chat prompts on older servers. Separate bundled adapter for newer world APIs, selected by method detection; portable world paths, biome keys and gamerule lookups.
- On 1.20.6, custom build heights are unavailable without the modern level-directory API. Live cloning is unavailable without flush-save support; offline worlds and managed worlds that can be unloaded remain clonable. Initial spawn search uses the server default without forced-spawn support. Unavailable world features are logged once.
- Old-layout imports correctly recognize Nether and End folders.
- Offline `compat1206` compilation and the full `test1206` suite are part of `check`, with tests for feature detection and fallback selection.
## 1.4.0 (2026-11-03)

### Added
- Personal world favorites in the selector: Shift-right-click to add/remove a bookmark, favorites sorted first, and a star button to show favorites only or all worlds. Bookmarks persist in player data across reconnects and restarts. Visibility, access checks, prices and arrival preferences still apply. English, German and Simplified Chinese feedback and menu hints; no new commands, permissions or configuration required.

### Changed
- Selector admin shortcut is now Shift-left-click; Shift-right-click manages favorites for admins too.

## 1.3.0 (2026-11-02)

### Added
- Personal arrival preference: `/worlds arrival spawn|last` chooses the destination for selector and command travel, persisted in player data. Last-position travel still respects server and world settings; saved positions are kept. Localized command, completion, help and feedback in English, German and Simplified Chinese.

## 1.2.0 (unreleased)

### Added
- Arrival title: players who come into another world see its display name as a title and its description as subtitle (both as set with `/worlds set WORLD display-name|description`, MiniMessage colours included). Config `arrival-title` (default `true`, in the config editor).

## 1.1.0 (unreleased)

Needs Vystorm Core 0.45.0.

### Added
- Simplified Chinese (zh_cn) translation.
- `/worlds` now runs through Vystorm Core's command system: subcommands, keywords, help, tab completion and error messages in the player's language (`/worlds liste`, `/worlds klonen WELT NEU bestätigen`, `/worlds 列表` work next to the English names for everyone), a clickable `/worlds help` (`hilfe`, `帮助`), a "did you mean" for typos and an entry in `/vhelp`. New localized root commands `/welten` (German) and `/世界` (Chinese) from the language files (`commands.worlds.*`); which languages are active is set server-wide in Core (`commands.localized-aliases`). `/worlds`, `/vw` and `/mvw`, every English subcommand, `/worlds WORLD` and the console forms stay as before; the old option tokens (`seed:`, `generator:`, `with-nether` ...) are completed at every position. Subcommands without arguments (`list`, `menu`, `reload` ...) now refuse extra words instead of ignoring them. The command is no longer declared in plugin.yml.

### Fixed
- A clone of a server world (for example the main world) or of a world loaded by another plugin was not loaded again after a restart (it took over their `autoload: false`, the latter also `hidden`). Such clones are now ordinary worlds that load on start and show in the selector. Clones made before this fix: `/worlds set NAME autoload true`.
- `/worlds clone WORLD NEW` with a name that is already taken said "A world called WORLD already exists" about the source world instead of the new name.

## 1.0.0 (2026-10-30)

- First release: create (normal, nether, end, flat, void, amplified, large biomes, seed, structures, linked nether and end), import, load, unload, clone, regenerate and delete worlds; deleting and regenerating need the typed world name and keep a backup. `worlds.yml` is the source of truth, worlds load automatically after all plugins are enabled.
- Third-party generators: any generator plugin (`Plugin[:id]`, Multiverse style) with biome providers, a generator picker in the create dialog, tab completion, bukkit.yml generators adopted on import, and a public API (`VystormWorldsApi.registerGenerator`) for named presets. A world whose generator is missing is never loaded as vanilla terrain.
- Custom build height per world (min-y and height, data pack dimension type derived from the server's own vanilla files; created on the next restart).
- Per-world rules: display name, icon, description, spawn, enforced game mode, difficulty, PvP, monsters, animals, hunger, flying, keep spawn loaded, time and weather lock, respawn world, entry permission, entry price (once or per visit, Vault through Vystorm Core), player limit, hidden.
- World groups with separate inventory, ender chest, XP, health, hunger and effects; crash-safe swap (atomic write before change, group stamp in the player file, broken files set aside).
- World selector (`/worlds`, `/vmenu`) with safe asynchronous teleports and return to the last position; linked nether and end portals with scaling; respawn in the world of death.
- Admin menu, world menu, Core settings dialog, clickable chat lists with TPS hint, `/vadmin` module, config editor; English and German texts.
- Soft integration with VystormPortals (world links for its previews).

### Fixed
- Creating (or regenerating) a void world froze the server: it searched the empty world for a spawn point chunk by chunk until the watchdog stopped it. Void worlds now have a fixed spawn on their platform.
- Group swap: if a saved group state could be read but not applied (for example items that no longer decode), the player could be left with half of the new group under the old group's stamp, and the next swap would then duplicate those items and overwrite the old group's file. All items are now decoded before anything changes, and a failed apply restores the old state and sends the player back.
- While `worlds.yml` cannot be read, inventories are no longer swapped (every world looked like the default group until the file was fixed).
- A broken inventory-group file that could not be moved aside (for example locked by a backup tool) let the player enter that group with an empty inventory, and the next swap saved the empty state over the old items. The swap is now refused and the player keeps the current inventory.
- Cloning a loaded world copied its files while the server was still writing them, so the copy could have torn chunks. A loaded world is now unloaded for the copy (everything saved, files closed) and loaded again afterwards; server worlds and worlds that cannot be reloaded are saved with a full flush and auto-save off before copying. With players in the source world the clone asks for `confirm`.
- Changes in an open world menu, selector or pay dialog after `/worlds reload` went to an old copy of the world and were silently lost. Every click now looks the world up again; a removed world shows "changed, open the menu again".
- Creating a normal world froze the server for a minute and more while the server searched a spawn point chunk by chunk on the main thread (Paper 26.x). The world now starts with a provisional spawn and a dry spawn is searched in the background with asynchronous chunk loading (ocean and river areas are skipped without generating them); the admin gets progress messages.
