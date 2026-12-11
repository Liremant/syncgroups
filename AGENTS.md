# AGENTS.md — Sync Groups (Fabric client mod, Minecraft 26.3)

## Project overview

Client-only Fabric mod that lets a player group several multiplayer servers
into a "sync group" so per-server client-mod data (waypoints, maps, chunk/LOD
caches) is shared across the group as if it were one server (full spec: the
"Sync Groups" ТЗ, Sept 2026).

- Package root: `com.craftsync.syncgroups`.
- `core/` — pure-Java disk logic (no MC classes): `SyncEngine` (pull/push/
  backup/recovery), `GroupsStore` + `Group` (groups.json), `ServerKey`,
  `SessionManager`, `IntegrityChecker`, `StorageCloseWaiter`, `DirOps`.
- `integration/` — supported-mod table (`ModSpecs` defaults, `ModSyncSpec.Root`
  dir/prefix modes) and the user-editable `PathsConfig` (paths.json).
- `ui/` — screens (create/manage group, server picker, Mod Menu settings) on the
  26.3 `extractRenderState` pipeline.
- `mixin/` — `ConnectScreenMixin` (pre-connect pull), `JoinMultiplayerScreenMixin`
  (button), `ServerEntryTagMixin` (group tag on server entries).
- Optional Mod Menu integration: `integration/ModMenuIntegration` + a `modmenu`
  entrypoint. Mod Menu is `compileOnly` + `suggests` — never make it a hard
  dependency, the mod must run without it.
- Resources: `fabric.mod.json`, `syncgroups.mixins.json`, `assets/syncgroups/lang/`.
- On-disk data (game dir): `config/syncgroups/groups.json` (metadata, hex colors),
  `config/syncgroups/<gid>/<modid>/<rootSyncName>/` (shared data), `_backups/`,
  `_dissolved/`, `paths.json` (path overrides + settings), `diagnostics.log`.
  **The folder lives under `config/`**, not the game dir root; `SyncGroupsMod`
  migrates a legacy `syncgroups/` folder on startup.
- `copy` prepares per-address working copies and publishes them on exit. `symlink`
  links directory roots into the group. Prefix roots use address-independent
  snapshots and translate the suffixes back to the current address on pull.
- `redirect` makes the first `Group.servers` member the storage identity for the
  whole group. Optional mixins in `mixin/storage/` change only the storage lookup.
  `RedirectSupport` enables the hooks for the exact verified jar versions.
  `.redirect.json` records the identity imported into each mod's canonical files.
  Leaving redirect mode (or changing the first member) publishes those files back
  to the group before a new working copy is pulled. ImGRUI's Alt Sync inspired
  the independently implemented hooks.
- Save the requested mode in `paths.json`. Pin the effective mode for the client run
  and reconcile on startup before mods can open multiplayer storage. The engine
  serializes joins, pushes, conversion and group mutations under `fsLock`.
- Back up differing local data before replacement. Stage copies and links before
  moving the previous data aside. `DirOps.overlaps` detects filesystem identity
  and overlapping trees, and `deleteTree` never follows a symlink.
- `.links.json` records links before creation. Reconcile by verified target,
  including obsolete paths and disabled mods, before removing a group. Older
  alias-to-local links can be identified while the alias metadata is available.
- Only copied roots get dirty markers, after a world has opened. Recover markers
  before replacing working data and keep markers for disabled or absent mods.
- `Group.names` and `rawAddresses` store the displayed name and spelling per key.
  Preserve the canonical member's name when a player joins an alias. The
  `aliases` map adds join addresses, and each value must be in `servers`.
- `Group.mods` is a per-group allowlist. In groups.json format 2, missing/null
  means all supported mods and an empty list means none. A legacy empty list
  loads as the default. The group list has one row per group; Edit reuses the
  creation server picker. Server, mod, name and color changes are drafted until
  Save. The edit leaves at least one member, keeps retained members in order, and
  reconciles departing links before saving. New data is prepared on a later join.

## Repo rules

- Single local branch, no remote configured. Do not add remotes, push, or
  create tags without an explicit user request.
- Version lives in `gradle.properties` (`mod_version`); bump it when behavior
  changes in a user-visible way.
- The spec (ТЗ) is the source of truth for behavior; deviations discovered by
  research (e.g. Distant Horizons keyed by server name, not address) are
  recorded below and in code comments — update both together.

## Workflow rules

- **Maintain git history.** Commit after every meaningful unit of work (feature,
  fix, refactor, research-driven change). Do not leave the tree dirty at the end
  of a session. Commit messages: short imperative English, e.g. `core: add
  storage close waiter`. Never amend or rewrite pushed history.
- Do not commit `build/`, `.gradle/`, `.tools/` (see .gitignore).
- **No GitHub release without explicit user approval.** Pushing commits and
  tags is fine; `gh release create/edit` (and any jar upload to a release)
  waits for the user to say so for that specific version. Bumping
  `mod_version` locally is fine — publishing is not.
- Multiple agent sessions may work in this repo concurrently. Before editing a
  file, Read it fresh; if it already contains adaptations you did not write,
  keep them and build on top instead of overwriting.

## Build & toolchain

- Minecraft **26.3**, Fabric Loader **0.20.1**, Fabric API **0.165.0+26.3**,
  Loom **1.17-SNAPSHOT**, Java **25** (system default is 21 — always set
  `JAVA_HOME=/usr/lib/jvm/java-25-temurin` for gradle).
- Build/compile: `JAVA_HOME=/usr/lib/jvm/java-25-temurin ./gradlew build`
- Gradle wrapper is 9.5.1 (system gradle 9.4 is too old for Loom 1.17 — do not
  use bare `gradle`).
- Loom stays on **1.17-SNAPSHOT** even for 26.3: Loom 1.19.x requires Gradle
  >= 9.8 and the wrapper here is 9.5.1. Loom 1.17.21 builds 26.3 fine.
- **26.3 API moves found so far**: `Util.getPlatform().openPath(Path)` is gone;
  opening a folder is `com.mojang.blaze3d.Blaze3D.openPath(Path)`. Everything
  else the mod touches (`Screen.extractRenderState`, `GuiGraphicsExtractor`,
  `MouseButtonEvent`, `ServerSelectionList$OnlineServerEntry.extractContent`,
  `ConnectScreen.startConnecting`) kept its 26.2 shape. Verify again on the next
  MC bump — mixin targets are strings, a green compile proves nothing.

## Mapping conventions (critical)

- **There is no Yarn for 26.x.** Code uses Mojang official names directly.
  Loom runs in non-remapping mode: no `mappings` dependency, no mixin refmaps.
- Mixin configs: `compatibilityLevel: JAVA_25`, `overwrites.requireAnnotations`.
- **The 26.3 GUI stack is rewritten**: there is no `GuiGraphics`. Screens
  override `extractRenderState(GuiGraphicsExtractor, mouseX, mouseY, partialTick)`;
  selection-list entries implement
  `extractContent(GuiGraphicsExtractor, mouseX, mouseY, hovered, partialTick)`
  and get geometry via `getContentX()/getContentY()/getContentWidth()`.
  Text drawing: `gui.text(...)`, `gui.centeredText(...)`; screens get the menu
  background via `extractBackground(...)`.
- Saved servers render through `ServerSelectionList$OnlineServerEntry`
  (`NetworkServerEntry` is LAN-only in 26.x). `ServerData` fields: `ip`, `name`.
- **Do not @Shadow members inherited from a superclass** (e.g. `Screen
  .addRenderableWidget` when targeting a Screen subclass): descriptor matching
  is exact, and shadow resolution of inherited *methods* fails at runtime under
  Knot even when the descriptor matches. Instead, make the mixin class extend
  the declaring superclass (e.g. `abstract class XMixin extends Screen`) and
  call the method normally. Inherited shadows of *fields* and members declared
  directly in the target class are fine.
- **Before using any MC API, verify it against the real mapped jar**:
  `~/.gradle/caches/fabric-loom/26.3/minecraft-merged.jar` via `javap`.
  Compile success proves nothing for mixin targets (string-based).

## Domain facts (verified Sept 2026 against mod sources/bytecode)

- Supported-mod paths live in `ModSpecs` defaults and are user-overridable in
  `config/syncgroups/paths.json` inside the game dir (written on first
  run). Do not hardcode paths elsewhere.
- Xaero (≥ Minimap 25.3 / World Map 1.39): `xaero/minimap`,
  `xaero/world-map`, key `Multiplayer_<host-without-port>`. Legacy roots
  `XaeroWaypoints/`/`XaeroWorldMap/` are pre-2025 only.
  **Dir mode syncs the CONTENT of the per-server container** (`config.txt`,
  `dim%0/`, `null/`, `DIM1/`...), never the container itself — nesting one
  server's container inside another's produces a node the mod ignores.
  Verified in production (artifact cleaned into `xaero/.syncgroups-artifact-backup-*`).
- Litematica: per-server data = `config/litematica/litematica_<address>*.json`
  (prefix mode) + `config/litematica/area_selections_per_world/<address>/`.
- Bobby: `.bobby/<ip with ':'→'_'>/` — Anvil region files, NOT SQLite. Closes
  synchronously on world leave; no public event → probe-lock fallback.
- Distant Horizons 3.4.1 uses an escaped server-list name by default
  (`NAME_ONLY`). The redirect hook uses the same canonical folder as disk
  import/export. Server-provided storage keys and save-structure overrides can
  take precedence over the client-side folder naming.
- Voxy 0.2.21-beta reads `ServerData.ip` inside `VoxyClientInstance.getBasePath`.
  Its inner world/dimension folder and RocksDB file set stay under the selected
  address container. Sync never merges the files of two RocksDB databases.
- The storage closure probe is best-effort. A lock held by the same process's
  native library can be invisible to Java, and file quiescence only observes
  paths, size and modification times.
- The primary join hook is `ConnectScreen.connect`, after Minecraft tears down
  the previous world and before it opens the new connection. Fabric play INIT
  falls back to the listener's `ServerData`. JOIN starts dirty tracking and never
  changes the storage already open. The disconnect hook runs at return from
  `Minecraft.disconnect(Screen, boolean, boolean)` so Litematica's world-unload
  save still sees the old redirect. A failed attempt is cleared once the client
  leaves the connecting screen without opening a world.
- Periodic and disconnect pushes run on one background worker. The next join
  waits for the previous push so recovery and pulls cannot race it. The shutdown
  hook waits up to 5 seconds for pending pushes.

## Diagnostics (remote debugging)

- Request `config/syncgroups/diagnostics.log`. It records group matching,
  effective mode, storage identity, file operations, backups and recovery.
  It rotates at 4 MB. A diagnostics write failure cannot block syncing.
- `paths.json` carries a `configVersion`; bump `PathsConfig.CONFIG_VERSION`
  when built-in defaults change (the old file is preserved as
  `paths.v<its version>.bak`, or `paths.v1.bak` for a file that predates the
  key). A bump only reaches specs the file does not have yet and ids listed in
  `PREVIOUSLY_ROOTLESS` — a spec already present keeps its paths, because
  overwriting a hand-edited path or a cleared root is worse than a stale
  default. Add an id there when a mod that shipped rootless gains roots.
