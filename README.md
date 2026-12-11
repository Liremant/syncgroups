# Sync Groups

![icon](.github/assets/icon.png)

A client-side Fabric mod for Minecraft 26.3. It lets you put several servers
into a group so that per-server client data — minimap waypoints, world-map
regions, Bobby's chunk cache, Distant Horizons LODs — is shared between them
as if they were one server.

Nothing is uploaded. Everything happens between folders on your own disk.

## Requirements

- Minecraft 26.3
- Fabric Loader 0.20.1 or newer
- Fabric API
- Java 25
- Mod Menu is optional; without it the settings screen is simply not reachable
  from the mod list (the files below still work).

## Install

Drop the jar into `.minecraft/mods`. That's it — the mod creates its own
folder on first launch and does nothing until you make a group.

## Making a group

1. Multiplayer → **Sync Groups** (bottom-left corner of the server list).
2. Pick at least two saved servers and press **Next**.
3. Choose a tag (16 characters max) and a color.

In Copies and Symlinks, the first server in the group with existing data for a
mod seeds its shared folder. Differing local data goes to the group's `_backups/`
when the shared data replaces it. Each server can belong to one group.

The main list shows one row per group. Open **Edit** to change its servers,
name, color, or mods. The server picker starts with the current members checked,
including members no longer in the multiplayer list. Servers in other groups
are unavailable. Saved membership keeps the group's identity and data, and
new members and mods start syncing on the next join. You can keep one server;
**Dissolve group** separately archives the group after confirmation.

In **Edit → Mods**, check installed mods to add them to the existing group,
clear every checkbox to turn sync off, or use **Use all supported mods** to
restore the default. Confirm in the mod picker, then **Save** in the group
editor. **Cancel** in the editor discards all draft changes. Mods that are not
installed keep their saved selections. In `groups.json` format 2, a missing
`mods` field means all supported mods and `"mods": []` means none. Older empty
lists load as all supported mods.

Pack makers can add aliases inside a group in `config/syncgroups/groups.json`.
An alias also works from Direct Connection, without an entry in the server list.

```json
{
  "id": "survival",
  "tag": "Survival",
  "servers": ["play.example.net", "backup.example.net:25566"],
  "aliases": {"alt.example.org:25565": "play.example.net"},
  "names": {"play.example.net": "Main", "backup.example.net:25566": "Backup"}
}
```

Each alias value must match a key in `servers`. Include the port if players
enter it. `alt.example.org:25565` and `alt.example.org` are separate keys. The
`names` map supplies saved server names for Distant Horizons. Keep legacy alias
entries and their remembered names through the first launch after upgrading.
Sync Groups uses them to identify and detach old links to local mod folders.

## Sync modes

`syncMode` in `config/syncgroups/paths.json` is one of `copy`, `symlink` and `redirect`.

**Copies** (default) prepares a local working copy for each joined address,
including aliases. Changes publish to the group after leaving and periodically
while playing. Litematica profiles are copied with the joined address in their
filenames.

**Symlinks** points each joined address's directory-shaped storage at the group
folder using relative links. Litematica's per-server JSON files still use
copies. If Windows cannot create directory links, Sync Groups starts in Copies
for that run. Developer Mode or administrator rights enable link creation.

**Address redirection** gives supported mods the first server's storage identity
while Minecraft connects to the address you entered. In the example above,
`play.example.net` supplies the address and `Main` supplies the Distant Horizons
name for every member and alias. Litematica looks up both its JSON files and its
area selections under that identity. If the group already has a shared snapshot,
Sync Groups imports it into the first server's storage on the first redirected
join. Future redirected joins work directly with those files. Unsupported mod
versions keep their own storage in this mode.

Mode changes take effect after restarting Minecraft. Switching back from
redirection publishes the first server's data to the group snapshot. Sync Groups
keeps backups of differing local data it replaces, and materializes managed
links when their mode, mod selection or group membership changes.

## Supported mods

| Mod | Per-server storage | Address redirection on Minecraft 26.3 |
| --- | --- | --- |
| Xaero's Minimap | `xaero/minimap/Multiplayer_<host>/` | 26.6.2 |
| Xaero's World Map | `xaero/world-map/Multiplayer_<host>/` | 1.47.2 |
| Litematica | `config/litematica/litematica_<address>*.json`, `config/litematica/area_selections_per_world/<address>/` | 0.29.1 with MaLiLib 0.30.2 |
| Bobby | `.bobby/<address with ':' as '_'>/` | 5.2.16+mc26.3 |
| Distant Horizons | `Distant_Horizons_server_data/<escaped server-list name>/` | 3.4.1, client-side storage |
| Voxy | `.voxy/saves/<address with ':' as '_'>/` | 0.2.21-beta |

Distant Horizons uses the first server's saved name for redirection. Its own
server-provided storage keys and save-path overrides can take precedence. The
default disk path matches `NAME_ONLY`. Xaero's address-based storage must be
enabled for its address hooks to apply.

Voxy nests a hash of the world seed and dimension *inside* its per-server
folder. That inner layer is never derived by the mod: it is whatever Voxy wrote
— shared for real in symlink mode, replaced by the last push in copy mode. Its
`storage/` is a RocksDB file set, which cannot be merged, so **copy mode is
last-write-wins for Voxy** — use symlink mode if you want the LOD data
genuinely shared.

Every path above can be overridden in `paths.json` (see below) if a mod update
moves something.

`paths.json` carries a `configVersion`, and a bump makes the mod rewrite the
file: the old one is moved to `paths.v<the old file's version>.bak` (a file that
predates the key counts as v1) and written back with every setting and path you
had, so hand edits survive. What a bump adds is the built-in defaults for mods
that are new in that version, or that used to ship without roots (Voxy). A spec
already in your file keeps its paths, and a `roots` you cleared is a real opt-out
and stays cleared.

## Where the files are

```
config/syncgroups/
  groups.json          groups, colors, server names
  paths.json           paths and settings
  diagnostics.log      what the mod did, in order
  <group>/<mod>/<root>/  the shared data
  <group>/_backups/    local data displaced by a pull or conversion
  _dissolved/          groups you deleted
```

Note the `config/` prefix. A folder in the game directory root from an older
build is moved here automatically on first launch.

## Settings

Mod Menu → Sync Groups, or edit `paths.json` by hand:

| Key | Default | Meaning |
| --- | --- | --- |
| `syncMode` | `copy` | `copy`, `symlink` or `redirect` |
| `periodicPushMinutes` | `5` | How often the local folder is pushed while playing |
| `storageCloseTimeoutSeconds` | `30` | How long to wait for a mod to close its files on leave; a push can spend it twice, once waiting for quiet and once for closure |
| `pushQuiescenceMs` | `1500` | How long files must stop changing before a push counts as safe |
| `showGroupTags` | `true` | Draw the group tag next to a server in the list |
| `showMenuButton` | `true` | Show the Sync Groups button on the multiplayer screen |
| `hideServerAddresses` | `false` | Mask server addresses in the mod's screens (privacy on stream/screenshots) |

The three timing values exist because Xaero, Bobby, Distant Horizons and Voxy
have no "I closed my storage" event we can use. The mod watches the files
instead. On a slow disk, or with very large world-map data, raising them is the
fix for pushes that get skipped.

## Troubleshooting

`config/syncgroups/diagnostics.log` records which address joined, which group
matched and where each mod's files were read or written. Attach it when
reporting a sync problem.

## Building

```
JAVA_HOME=/usr/lib/jvm/java-25-temurin ./gradlew build
```

The build runs the disk regression checks and writes the JAR to `build/libs/`.
The code uses Mojang’s official names and Loom runs without remapping.

## Credits

- **ImGRUI** for inspiring the address-redirection mode with [Alt Sync](https://github.com/ImGRUI/alt-sync).

## License

GNU General Public License, version 3 or later. See [LICENSE](LICENSE).

In practice: you may use, modify and redistribute this mod, but a distributed
modified version must stay under the same license and ship its source. You
cannot take this code into a closed-source mod.
