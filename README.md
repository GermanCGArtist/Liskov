# Liskov

Unified Minecraft Drives Filesystem, Hidden `.liskov-vcs/` Version Control, `liskov:sync` Server Sync & ACLs, 3D Schematic Previews, and Shared ModsUndBots ImGui UI Host.

## Modules & Releases

Liskov is built from a single multi-module Gradle repository that produces **two separate Fabric mod releases**:

1. **`liskov-<version>+mc26.4.1.jar`** (`id: liskov`) — Pure infrastructure & UI foundation (100% vanilla-mechanics safe for SMP servers), packaged via Fabric Jar-in-Jar from three modules:
   - **`:liskov-core`** (`dev.liskov.core`): Pure Java 25 + Gson library (zero Minecraft/ImGui dependencies). Implements the Drives filesystem (`LOCAL` + named server drives), non-destructive migration, folder catalogs, favorites/trash, reload watcher, pure-Java `.litematic` reader, `.liskov-vcs/` content-addressed version control, ACLs & locks, and sync protocol models.
   - **`:liskov-net`** (`dev.liskov.net`): Common Client+Server Fabric mod layer registering the `liskov:sync` channel, server-side store under `<serverWorldRoot>/liskov/`, reload bus, and `/liskov` commands (with a subcommand extension hook for add-ons).
   - **`:liskov-ui`** (`dev.liskov.ui`): Fabric Client Dear ImGui host (sharing a single ImGui context, ModsUndBots theme presets, widgets, Command Palette, Title/Pause Screen overview registry, 3D rotatable schematic preview, and multi-window Liskov Explorer), bundling `:liskov-core`, `:liskov-net`, and cross-platform ImGui natives.
2. **`liskov-extras-<version>+mc26.4.1.jar`** (`id: liskov_extras`, depends on `liskov`) — Optional gameplay-affecting & cross-mod extensions:
   - **`:liskov-extras`** (`dev.liskov.extras`): Server-Side Litematica Printer (`F9` toggle, exact `BlockState` placement, `/liskov printer` server/OP controls, `litematica_printer` bridge), transparent item frames (`/liskov frame`), and future non-vanilla gameplay integrations.

## Requirements & Installation

- **Minecraft:** `26.4.1`
- **Fabric Loader:** `>=0.20.1`
- **Fabric API:** Latest for `26.4.1`
- **Java:** `25+`

Drop `liskov-0.5.0+mc26.4.1.jar` into the `mods/` directory on your Fabric client and/or server. Optionally add `liskov-extras-0.5.0+mc26.4.1.jar` if you want non-vanilla gameplay features like the Server-Side Litematica Printer.

## Mod Suite

Liskov is the shared foundation (Drives filesystem, `.liskov-vcs/` version control, compressed/chunked `liskov:sync` networking, and single-context Dear ImGui host) for the Minecraft 26.4 mod suite:

| Mod | Role | Default Keybinds |
|---|---|---|
| **[Liskov](https://github.com/GermanCGArtist/Liskov)** | Shared ImGui UI host, Drives filesystem, File Explorer, Command Palette, VCS & server sync | `F8` Explorer · `Ctrl+P` Command Palette |
| **[Liskov Extras](https://github.com/GermanCGArtist/Liskov)** | Optional gameplay & cross-mod extensions (Server-Side Litematica Printer) | `F9` Server Printer |
| **[Manhattan](https://github.com/GermanCGArtist/Manhattan)** | Automation scripting, Midtown path engine, docked workspace & multi-bot fleet client | `J` Workspace · `K` Capture · `Ctrl+Shift+P` Script Palette |
| **[Manhattan Fleet Server](https://github.com/GermanCGArtist/manhattan-fleet-server)** | Server-side multi-bot fleet coordinator for Manhattan | `/fleet` server commands |
| **[Vitruvius](https://github.com/GermanCGArtist/Vitruvius)** | Blender-style 3D schematic scene editor, projects, assemblies, arrays & shape generator | `F6` 3D Editor |
| **[Neurath](https://github.com/GermanCGArtist/Neurath)** | Octilinear/geographic transit network planner, JourneyMap vector overlay & Spectate mode | `N` Transit Diagram · Spectate and Teleport (unbound, set under Controls) |

## Quick Start & Controls

- **`F8`**: Open / toggle the Liskov File Explorer (works from gameplay, Title/Pause screens, and mod UIs)
- **`/liskov frame invisible|visible`** *(requires `liskov-extras`)*: Make the item frame or glow item frame you are looking at transparent (only its item shows) or visible again. Any player who may build can use it, within their own reach. **`/liskov frame fix|unfix`** (OP only) locks the frame so it can't be broken and its item can't be rotated or taken. Both set only the vanilla `Invisible`/`Fixed` entity flags, so the frames keep their state after Liskov is removed, and players don't need the mod to see them.
- **`F9`** *(requires `liskov-extras`)*: Toggle Liskov Server-Side Litematica Printer per client (places exact `BlockState`s server-side at high speed without opening block inventories). It has its own copy of Litematica Printer's controls, so `litematica_printer` is optional:
  - **`V`** (hold): print while held. **`Caps Lock`**: toggle printing mode. Rebind under Options > Controls > Liskov Extras.
  - Range, Print In Air, Replace Fluid Source Blocks, Strip Logs and Interact Blocks live in the printer panel.
  - The schematic comes from Litematica (respecting its render layers) or from Vitruvius' placements, so Litematica is optional too when Vitruvius is installed. Other mods can feed it through the `liskov_printer_schematic` entrypoint (a `Function<BlockPos, BlockState>`).
  - If `litematica_printer` is installed, its hotkeys also start printing, and the panel can follow its settings.
- **`Ctrl+P`**: Open the unified Liskov Command Palette (`Up`/`Down` to navigate, `Enter` to run, `Esc` to close)
- **Unified Shortcuts UI & Mod Menu**: Rebind Liskov and installed Liskov-ecosystem mod shortcuts/keybinds from the `SHORTCUTS` window (via Command Palette, Overview Card, Explorer toolbar, or Mod Menu's config button)
- **Explorer Shortcuts**: `Ctrl+F` search · `Ctrl+N` new window · `Ctrl+Shift+N` new folder · `Ctrl+W` close window · `Ctrl+A`/`C`/`X`/`V` select/copy/cut/paste · `F2` rename · `F5`/`Ctrl+R` reload · `Ctrl+1/2/3` Columns/List/Grid · `Delete` trash · `Esc` close
- **File Picker**: `Up`/`Down` navigate · `Enter` or double-click to select · `Esc` cancel
- **Pass-through**: `F11` (fullscreen), `F1` (HUD), `F3` (debug), and vanilla screens (`ChatScreen`, `PauseScreen`, inventories) always interoperate cleanly, and closing overlays automatically re-grabs the mouse when returning to gameplay
- **`/liskov`** (server / OP commands): `status`, `server name`, `acl`, `lock`, `unlock`, `history`, `revert` (plus `printer` and `frame` subcommands when `liskov-extras` is installed)

## Building from Source

- **Windows:** `build.bat test build publishToMavenLocal` (automatically locates JDK 25 and sets a short `jdk.net.unixdomain.tmpdir`)
- **Linux / macOS (JDK 25):** `./gradlew test build publishToMavenLocal`

Output release mod JARs:
- `liskov-ui/build/libs/liskov-<version>+mc26.4.1.jar`
- `liskov-extras/build/libs/liskov-extras-<version>+mc26.4.1.jar`

## Documentation

- [Third-Party Notices](THIRD_PARTY_NOTICES.md) — Licenses for bundled Tabler Icons (MIT), fonts (OFL), and dependencies
- [Documentation Hub](docs/README.md) — Reading order and overview for mod authors and contributors
- [System Architecture](docs/ARCHITECTURE.md) — 3-module split, Jar-in-Jar packaging, Drives filesystem, `.liskov-vcs/`, `liskov:sync`, ACLs, and `LiskovUiHost`
- [API Reference](docs/API_REFERENCE.md) — Verified class-by-class reference for `:liskov-core`, `:liskov-net`, and `:liskov-ui`
- [Migrating Vitruvius](docs/MIGRATING_VITRUVIUS.md) — File-by-file transition guide for Vitruvius (`cg-uihost`, project/schematic I/O, sync, registries)
- [Migrating Manhattan](docs/MIGRATING_MANHATTAN.md) — File-by-file transition guide for Manhattan (ImGui host, `MubTheme`/`MubWidgets`, storage migration, fleet/sync)
- [Gaps & Follow-ups](docs/GAPS_AND_FOLLOWUPS.md) — Prioritized (`P0`/`P1`/`P2`) audit of missing hooks and follow-up items
