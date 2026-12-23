# Spec: villager performance for Liskov Extras

Status: proposed, nothing built yet. Written 2026-12-23 against `main` (916ac28, 0.4.5) and Minecraft 26.3.

## Goal

Thousands of villagers in trading halls, with a playable server and client. Trades, restocking, zombies, iron farms and
breeders keep working. TNT, carpet and rail dupers are not touched.

- **Part A, server:** villagers that cannot leave their cell stop running their AI.
- **Part B, client:** villagers are drawn and ticked more cheaply.
- Each part works without the other. Players without the mod can still join the server.
- Every feature has its own switch, works without a restart, and is **off by default**.

## For the agent who builds this

This file is meant to be enough on its own. Also read `docs/ARCHITECTURE.md`.

**Where.** Module `liskov-extras`, new package `dev.liskov.extras.villagers`, branch `feat/villager-performance`.
On the user's PC the worktree is `F:\workflow\_wt\liskov-villagers`.

**Rules from the user**
- One commit per change, pushed to this branch. Never push to `main`; open no pull request unless asked.
- Never close Minecraft and install no jars.
- Run every test. Run independent checks side by side, and long ones in the background.
- Say plainly what was tested, what failed and what was not checked.

**Build and test.** JDK 25 is needed.

```
build.bat :liskov-extras:test      one module, about 1.5 minutes the first time
build.bat                          all tests and the jars
```

`build.bat` also sets the short temp path without which Gradle fails with "Unable to establish loopback connection".
Baseline: `:liskov-extras:test` passes on 2026-12-23.

**Order of work.** One step at a time, stopping after each to report its measurements.

| Step | Content |
|---|---|
| 1 | Settings, commands, status, and A1 (sleeping) |
| 2 | B1 (merged clothing) and the client window |
| 3 | A2 to A4 and B2, B3: only those a new profile shows are worth it |
| 4 | B4 (instancing) |

**Existing code to follow**

| Need | Example |
|---|---|
| Subcommand under `/liskov` | `LiskovNetMod.registerSubcommand(...)` in `LiskovExtrasMod` |
| Operator check | `sourceIsOp` in `frames/ItemFrameCommands.java` |
| Server settings file | `printer/core/PrinterConfig.java`, stored in `<world>/liskov/` |
| Client settings and window | `printer/ui/PrinterUiConfigStore.java`, `LiskovPrinterPanel.java` |
| Toolbar and command palette entries | `LiskovExtrasClientMod` |
| Mixins | `liskov_extras.mixins.json`, `LiskovExtrasMixinPlugin` |

**Mixins may fail silently here.** The mixin file has `"required": false` and `"defaultRequire": 0`. Put the new mixins in
their own file, `liskov_extras.villagers.mixins.json`, still not required, so that a clash cannot stop the game. Each
feature must then prove that its hooks were applied, and report `unavailable` with the reason if they were not.

## Switches

**Server**, stored in `<world>/liskov/villagers.json`:

```json
{
  "enabled": false,
  "sleeping": false,
  "sleepingFarmers": true,
  "failedSearches": false,
  "sharedScans": false,
  "pushing": false,
  "keepBedOwnersAwake": true,
  "keepFoodCarriersAwake": true,
  "maxCellBlocks": 2,
  "exemptAreas": []
}
```

`enabled` is the master switch: a feature runs only when both it and the master are on.
`sleepingFarmers` only matters while `sleeping` is on. Turning it off wakes all farmers and leaves the others asleep.

| Command (operators only) | Effect |
|---|---|
| `/liskov villagers on` or `off` | Master switch |
| `/liskov villagers <feature> on` or `off` | One feature |
| `/liskov villagers farmers on` or `off` | Whether farmers may sleep |
| `/liskov villagers keep-awake beds` or `food`, then `on` or `off` | The two protections for farms and breeders |
| `/liskov villagers exempt add <name> <pos1> <pos2>` | Villagers in this area never sleep |
| `/liskov villagers exempt remove <name>` or `list` | Manage areas; each stores its dimension |
| `/liskov villagers status` | Switches, unavailable features, villagers asleep and awake, wake-ups per minute by cause |
| `/liskov villagers why` | For the villager you look at: asleep or awake, and why |

**Client:** a "Villager performance" window with a master switch, one switch per feature and its current state, for example
"off: shader active". Settings are stored like the printer's client settings.

Turning a feature off must restore vanilla behaviour at once. Turning off sleeping wakes every villager in the same tick.

## Part A: server

### A1. Sleeping

**Hook.** `Villager.customServerAiStep` calls `Brain.tick`. Skip only that call for a sleeping villager. The rest of the
method, and everything outside it, keeps running: the level-up timer after a trade, raid effects, gravity, drowning,
damage, growing up and gossip decay.

**A villager may sleep only if all of this holds:**
- It is an adult with a profession and a claimed workstation, and stands within 1.73 blocks of it. Vanilla uses the same
  distance for work, so it can restock where it stands.
- It cannot leave its cell (see below), and is on the ground, dry, not burning, and not in a vehicle or on a lead.
- It is not trading, hurt recently, panicking or in a raid.
- It has no claimed bed, unless `keepBedOwnersAwake` is off.
- It carries no food, crops or seeds, unless `keepFoodCarriersAwake` is off. Such a villager may be about to breed, share
  food, farm or use a composter.
- It is not in an exempt area and has no custom "no AI" flag. If it is a farmer, `sleepingFarmers` is on.
- All of this has been true for 5 seconds.

**Cell check.** Starting at its feet, collect the blocks it could step to, using real collision shapes. Allow stepping up
one block and dropping down. Treat every door and fence gate as open, because villagers use doors and players open gates.
If more than `maxCellBlocks` positions are reachable, or anything is unclear or unloaded, it stays awake.
Never use "no path found" as the test: a path can also fail because the target is too far away.

**Waking.** Keep sleepers in an index by 16-block section. A sleeping villager checks nothing itself.

| Cause | Detection |
|---|---|
| Block change within 2 blocks | `LevelChunk.setBlockState`, looked up in the index |
| Its workstation or bed claim changes, or a workstation or bed appears within 48 blocks | `PoiManager.add`, `remove`, `release` |
| Water, damage, fire, vehicle, lead, teleport, or moved to another block | The villager's own tick; these are cheap comparisons |
| Player interaction | `Villager.mobInteract`, before vanilla handles it; awake until trading ends |
| Hostile mob | Once a second per occupied section, not per villager |
| Bell or raid | When it starts |
| Item it wants to pick up | When the item enters its cell |
| Chunk unload, mod off, server stop | Wake and drop it from the index |

Use vanilla's distances for hostile mobs, from `VillagerHostilesSensor`: 8 blocks for zombie, husk, drowned, zombie
villager and vex; 10 for vindicator and zoglin; 12 for evoker, illusioner and ravager; 15 for pillager. Read them from
the game if possible instead of copying them.

As a safety net, wake each sleeper every 10 seconds for one full check, spread evenly over the ticks. A villager stays
awake for at least 5 seconds after any other wake-up.

**Restocking while asleep.** Vanilla's `WorkAtPoi` does the following, and the sleeper must do the same on a timer:
- Only while its schedule says `WORK`. Ask the brain (`updateActivityFromSchedule`); never hard-code the hours.
- Every 300 ticks with a 50 % chance, and only within 1.73 blocks of its workstation.
- Set the `LAST_WORKED_AT_POI` memory, play the work sound, then call `shouldRestock` and `restock`.

Farmers restock the same way. Their composter work needs crops in the inventory, so by default a farmer that has any is
awake for it.

Never copy the restock rules themselves (twice a day, 2,400 ticks apart, demand prices). Call vanilla's methods.

**Breeders.** They should work unchanged, because their villagers stay awake for at least one reason: babies never sleep,
the adults can walk, own a bed or carry food. The risky design is a farmer locked in a small cell that throws food to the
others. It is awake while it carries food, and wakes when food lands in its cell. For such breeders the README should
still recommend an exempt area.

**Growing up and swimming.** Growing does not use the brain, and babies never sleep. Swimming does use it, so a villager
touching water is always awake, for as long as it is in the water. A grown villager carried away by a water stream can
sleep only once it is dry, has claimed a workstation and has met all other rules for 5 seconds.

**Saving.** Being asleep is never saved. A villager loads awake, so removing the mod leaves no trace in the world.

**Accepted differences.** Sleepers do not look around, do not gossip with each other, and use fewer random numbers.
Reputation therefore does not spread between them. State this in the README.

### A2. Failed searches

After a failed search for a bed or workstation, an awake villager repeats it only when a matching one within 48 blocks
is added or released, when it has moved 8 blocks, or after 60 seconds.

### A3. Shared scans

Villagers in the same 16-block section share one list of nearby entities per tick. Each still applies its own distance
and line-of-sight rules. The result must equal the vanilla result; compare the two in a debug mode.

### A4. Pushing

Skip `pushEntities` for a sleeper that is alone in its cell. Check that from the index, and never skip it with a second
entity in the cell: crowding damage and minecarts depend on it. Other entities may still push the villager.

## Part B: client

The user already runs Sodium, EntityCulling, ImmediatelyFast, MoreCulling and an entity distance mod. Do not rebuild what
those do, and test with them installed.

### B1. Merged clothing

A villager is drawn as the base model plus up to three layers from `VillagerProfessionLayer`: biome, profession and
level. Build one combined texture per combination, and draw the model once.

- Create combinations when first needed, keep them in a cache with a limit, and rebuild after a resource pack reload.
- Copy the layer's rules: the hat setting that hides parts of the layer below, no level badge for unemployed and nitwit,
  and babies, which have their own model.
- Fall back to vanilla for one villager if anything is unusual: invisible, glowing, textures of different sizes, animated
  textures, or an unknown profession from another mod.
- The result must look the same as vanilla. Compare screenshots of every biome, profession and level.
- Also works while a shader is active, unless the tests show a difference. In that case it switches off as in B4.

### B2. Lighter ticking

For villagers that have not moved or changed for 2 seconds, skip client-side work with no visible effect. Profile first
to find that work. Position updates, hurt effects, sounds, particles and head turning must arrive as before.

### B3. Slower distant animation

Beyond 32 blocks (adjustable), update a villager's pose only every second to fourth frame. Position stays smooth. This is
slightly visible, and the window must say so.

### B4. GPU instancing

Draw all ordinary villagers with one model and a few draw calls. For each villager, send only position, rotation, head
angles, light and texture number.

- **Off while a shader pack is active.** Ask Iris: `net.irisshaders.iris.api.v0.IrisApi.getInstance().isShaderPackInUse()`.
  Iris is optional, so call it only if it is installed. Check every frame: turning a shader on or off in game must switch
  the drawing method at once, without a restart or a flicker. The user's own setting stays on.
- If Iris is installed but the check fails, treat it as "shader active".
- Minecraft 26.3 has its drawing classes in `com.mojang.renderpearl.api`. `RenderPass.drawIndexed` takes the instance count
  through that interface. Use it, not direct OpenGL calls, so that every graphics backend works.
- Needs B1's combined textures, placed in one texture array.
- Villagers with a name tag, held item, head item, glow, hurt flash or invisibility use the normal path.
- On any error, log it once, switch instancing off for this session and show it in the window. Never crash the game.

## Tests

**Automatic**
- Settings: defaults, saving, a broken file, master and feature switches.
- Cell check: closed cell, open side, door, gate, trapdoor, carpet, slab, step up, drop, unloaded neighbour.
- Sleep rules and every wake-up cause, as plain logic without a running game where possible.
- Texture cache: key, limit, rebuild after reload.
- Instancing choice: no Iris, shader off, shader on, check fails.

**In game, with the server part on and off, on a copy of a world**

| Case | Expected |
|---|---|
| Buy out a trade in a sleeping hall | Restocks at most twice a day; prices as in vanilla |
| Level up a sleeping villager | New trades appear |
| Remove a wall block or open a gate | Wakes and walks out |
| Break the workstation, place another | Loses and takes a job as in vanilla |
| Zombie, water, lava, crowding | Same damage, panic and conversion as in vanilla |
| Iron farm and breeder | Same output over 3 game days, both in an exempt area and with beds only |
| Breeder with a farmer locked in a small cell | Same number of babies over 3 game days, without an exempt area |
| Baby grows up in a breeder, swims out and is carried by water to a new cell | Same time and route as in vanilla; sleeps only after it takes a job there |
| Farmer in a trading hall | Sleeps and restocks; `farmers off` wakes only farmers |
| TNT, carpet and rail dupers | Same output |
| Turn sleeping off, restart, remove the mod | Everything behaves like vanilla |

**Speed**
- Server: 500, 2,000 and 5,000 villagers in closed cells, and 500 walking freely. Report mean tick, 95th percentile and
  spark's villager share, with each switch on and off. Target: a sleeper costs a tenth of an awake villager or less.
- Client: 500 and 2,000 visible villagers from a fixed camera. Report average FPS and 1 % lows per switch, with and
  without a shader. Use the same world, settings and warm-up.

These targets are estimates. No villager profile has been recorded yet, so record the "before" numbers first.

## Done, for each step

- Automatic tests pass, and the in-game cases of that step are checked or listed as not checked.
- With all switches off, behaviour and speed are the same as without the change.
- A before and after table is in the report, and `README.md` describes the switches and the accepted differences.
