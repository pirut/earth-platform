# Earth world comparison

The generation gate uses a fixed panel from a controlled world. The private upgrade gate inventories the entire stopped save, including unloaded dimensions and chunks. Both tools run offline on copies. They understand the shared 1.21.1 disk format used by NeoForge and Fabric.

Use Python 3.9 or later. Standard gzip, zlib and uncompressed region streams use the standard library. For saves configured with LZ4 compression install `lz4==4.4.5 xxhash==3.6.0`. To run the independent binary-fixture tests install `nbtlib==2.0.4` and run `python scripts/worldgate/test_worldgate.py -v`.

## Dump and diff

Capture a separate dimension directory at each barrier. Before dispatch, capture pregenerated cube files while work is still owed. After a matched simulation, save the carrier chunks and entities, stop, restart, save and stop again. Include the dimension's `region/` and `entities/` trees when present. Run each command with an unused output path. For example, from this directory:

```sh
f="$RUN_A/capture/web-mercator-v1"
p="$f/pre-dispatch"
python compare.py dump "$f/coordinates.json" "$p/cubes" "$p/dimension" "$p/heightmaps.jsonl" old-pre.sqlite before-dispatch
f="$REPLAY_A/capture/web-mercator-v1"
p="$f/post-restart"
python compare.py dump "$f/coordinates.json" "$p/cubes" "$p/dimension" "$p/heightmaps.jsonl" old-post.sqlite after-restart
python compare.py diff old-pre.sqlite candidate-pre.sqlite > pre-diff.jsonl
python compare.py diff old-post.sqlite candidate-post.sqlite > post-diff.jsonl
```

The JSON manifest contains a seed, pin and nonempty list of distinct `[cubeX,cubeY,cubeZ]` triples. Use the frozen baseline manifest for both sides. The heightmap sidecar has one JSON object per column, cube and type, with fields `cube`, `xyz`, `type` and integer `value`. Use `surface`, `sky` and the six vanilla heightmap type names. A manifest may explicitly enumerate populated types in `heightmaps`. Missing requested cubes, duplicate records, incomplete column coverage, unreadable regions or mismatched seed/pin/phase invalidate a comparison.

The offline runner publishes `capture-receipt.json` after the JVM completes and the cache passes its final hash check. It binds the expected relative file set and SHA-256 of every file under `capture/`, the invocation, the cache inventory and an independent run ID. A fresh restart names its source run. Keep SQLite outputs outside the sealed capture, alongside their `.receipt.json` files. Both capture copies and completed SQLite files are checked. A missing carrier region, interrupted copy, mismatched manifest, incomplete instrumentation or modified database invalidates certification.

For historical or incomplete snapshots, add `--diagnostic` to **both** commands. A diagnostic diff always exits 2 and reports `"gate":null`, even at zero differences. Only diagnostic dumps accept `--allow-missing-cubes` to locate deletions. Older SQLite formats must be rebuilt from the raw snapshots. A completion marker alone cannot upgrade a historical capture to a gate.

The SQLite dump keys each record by category, owning cube, absolute XYZ and slot. All 4096 block states have a registry name and property map. All 64 quart biome cells use their minimum block XYZ. Heightmap keys use the cube base Y. Block entities key by block position. Generated and live entity rows retain the entire passenger graph. Both pending-tick lanes keep list indices, ties and duplicates. Delays are relative to the matched capture clock. Native vanilla `i/t/p` and legacy `id/delay/priority` share one representation. Mirrored ordered lanes coalesce, complementary lanes combine and conflicting populated lanes fail. Carrier tick lists are separate categories. The tool preserves opaque extras and future top-level cube fields, including field types. The final JSON line contains the union-key counts, total differences and differences by category. For exact comparison, only a complete report with exit 0 and `"gate":"pass"` certifies equality. An incomplete report cannot certify a gate.

### Normalization contract

* Compare decompressed NBT, independent of compression, region sector placement and Anvil timestamps.
* Sort compound keys and state property names. Decode section palette indices to their named values. Key the block-entity collection by its unique absolute position.
* For the two boolean flags, an omitted tag has Earth's false default. An absent tick list has zero entries.
* Compare typed NBT recursively. The tag representation is `[typeId, payload]`, a list payload is `[elementTypeId, elements]`, and floating-point payloads use big-endian bit strings. Keep list order, entity UUIDs, references, inventory components and passengers. Use reproducibly seeded entity IDs for generation. An unexplained UUID difference fails the gate.
* In entity and passenger NBT, Minecraft 1.21.1 serializes AttributeMap entries and each AttributeInstance's permanent modifiers from maps keyed by ID. Compare those two collections by ID, reject duplicate keys, and retain every typed attribute value. The reference drowned saved the same three attribute IDs in different orders across JVMs. Other lists retain their order.
* The private inventory preserves raw NBT type IDs, keys, palette layout, UUIDs, all lists and unknown fields. File SHA-256 also covers compression and container layout.

* Compare all saved carrier region and entity chunk keys and typed fields, in and outside the panel. Column metadata uses cube `[chunkX,0,chunkZ]` and XYZ `[16*chunkX,0,16*chunkZ]`. Ticks and live entities keep their own absolute XYZ. Preserve unknown tick fields, attachments, structures, InhabitedTime and in-panel LastUpdate.
* For a region chunk whose X/Z column occurs nowhere in the coordinate manifest, normalize **only** the value of a TAG_Long LastUpdate. Its presence and type still compare. The Fabric Highlands live pair recorded 18 such background clocks at different ticks. The same exception applied to the background columns in the Fabric BTE audit. The revised replay detected in-panel clock differences and retains them as failures.

## Exact equality and D5 parity

Use the default exact gate for stock Highlands, Mercator, BTE, constructor-seeded Mythic Upgrades, the stock Fabric coast panel, and other profiles demonstrated deterministic in independent repeats. Always compare each loader with its own reference. Manifests include generation order. The default checks engine head, JVM, probe sources and staged bytecode when present, external input hashes, launcher and server settings, generation pack and jar hashes, generator settings, registries, constructor receipts, cache identity and replay mode on every profile. For a migration with different engine revisions use `--engine-heads OLD_SHA NEW_SHA` to declare the two expected revisions. Independent old repeats always require the same engine.

For the unseeded Regions Unexplored/Galosphere profile, supply a third independently generated, certified **old-engine** dump for the same barrier. The old reference, its repeat and the candidate must have matching ordered manifests and placed structure bounds. When remapping fresh UUIDs, supply each generation’s own certified pre-dispatch dump.

```sh
python compare.py diff old.sqlite candidate.sqlite --parity-old-repeat independent-old.sqlite \
  --generated-ids-from old-pre.sqlite candidate-pre.sqlite --repeat-pre independent-old-pre.sqlite
```

Every report includes the full key union. Parity additionally reports counts of chests, owed ticks by lane, entities including passengers, and natural modded ores in each placed cube box, with a digest of the ordered ore positions and states. Every ore position, biome cell, structure witness, key and voxel outside the attributed features must agree. Each permissible difference includes its XYZ, old repeat value and source. The candidate may reproduce the exact pine/larch state substitution observed at that XYZ in the old repeat. At the same drowned entity slot it may vary the typed knockback spawn modifier or reinforcement base within the two observed values. Order-normalized attributes, passengers, all other fields and references still compare. New locations, values outside the evidence, or unexplained differences in the old pair fail. A third capture copied from either of the others fails independence. A parity pass may therefore have a positive `differences` count and must have zero `unexplained`.

## Private upgrade and restoration

JR supplies two **stopped, complete world copies** and the matching runtime for each. Keep them outside all repositories and CI. Use these slots under `~/.t3/status-reports/earth-on-chunks3/private-inputs/`:

| Slot | Contents |
| --- | --- |
| `played/world/` | A previously played Earth world with known edited XYZ, player inventory and travel history. Include an integrated player's `level.dat` and the complete dimension tree. |
| `modpack/world/` | A previously played Earth modpack world with modded machines/containers, their components and passengers where present, plus dedicated `playerdata/`, stats and advancements. |
| `played/runtime/`, `modpack/runtime/` | Matching old Earth and loader versions, mod jars, configs, datapacks, generator/dataset pins and offline cache. Record the historical build, loader and known check coordinates. Omit account credentials. |

Historical build-69, current-build, no-pin and deliberately populated legacy-tick controls supplement these worlds. Keep real player NBT, hashes and diffs private. Check the actually present Fabric persistent data and player tags on the old control. A missing historical coordinate needs a recorded absence.

With both the source server and integrated client stopped, set a private umask and work outside git:

```sh
umask 077
python inventory.py backup played/world backups/played played.sha256.json
python inventory.py restore backups/played control/played played.sha256.json
python inventory.py restore backups/played candidate/played played.sha256.json
python inventory.py inventory control/played control-before.jsonl
python inventory.py inventory candidate/played candidate-before.jsonl
cmp control-before.jsonl candidate-before.jsonl
```

Use existing parent directories and fresh destinations. Keep the hash manifest separately with the matching runtime. Place the verified backup on read-only offline storage. Restore verifies the source against the manifest, refuses to overwrite a destination, and rehashes the entire restored tree. A restore drill includes starting the restored copy with the old matching runtime and checking the recorded edits, inventories, machines and portal destinations. Repeat for the modpack copy.

The inventory includes every regular file by relative path, byte size and digest. Cube regions also emit the root metadata and every raw cube by decimal packed key. Vanilla region, entity and POI Anvil chunks emit complete typed NBT by dimension path and absolute chunk coordinate, including external chunk payloads. Player, level and saved data (including portal indices and forced heights) are decoded in full. JSON files include statistics and advancements. Preserve the completion record at EOF. A decode error or unsupported file layout must be investigated before accepting an inventory.

Inventory both branches before simulation, progress them by the same scripted travel, portal, death/respawn, machine ticks and unloads, and inventory again after each of two restarts. Compare the sorted inventory streams, including missing/extra files and cube keys. For a changed region compare its decoded chunks; inspect palettes and slots as well as matched-time gameplay effects. Preserve original hashes for untouched files. Require zero lost or substituted contents, missing registry warnings, unexplained UUID changes, extra/missing cubes, duplicate ticks or dropped tick entries. Validate known edited coordinates and newly generated neighbors in-game. Row 2 consumes the measured fault traces, rows 6–9 consume the frozen pre-dispatch and post-restart captures; the row 7 private gate additionally requires these two real saves.

For a disposable dedicated-server restore drill, set the checked build inputs from
`docs/BUILDING.md` and run the following from this directory with absolute paths:

```sh
python played.py neoforge "$OLD_EARTH_CHECKOUT" "$GRADLE_9_2_1" "$NEW_EVIDENCE_DIR"
```

Use `fabric` and Gradle 9.8.2 for the second loader, with a separate output
directory. The script requires populated Gradle dependency caches. It generates
an Earth-preset world using a Highlands pin, forces the negative column at Y
1600, and uses server commands to persist 11 diamonds with a custom component
in slot 4. It checks the entire stopped save, restores it into a new directory,
starts a fresh JVM, and reads the item back via the loopback server console.
A typed missing-mod container and a duplicate legacy fluid tick appear in the
independent binary controls.

To exercise legacy work in a played-save drill, pass
`--legacy-region /path/to/pre-dispatch/cubes/r.-1.-80.-1.nbt` from the captured
Highlands panel. After the server stops, the driver checks for both tick lanes
and adds this disjoint region before hashing and backing up the save.

With the corresponding CC: Tweaked jar from `corpus/played-mods.json` in a
separate directory, pass `--test-mod-dir /path/to/test-mods` to the played-save
drill. It checks the jar hash, installs it in both disposable server runs, and
verifies a disk drive containing a music disc with a custom component after
restart. Keep the downloaded jars in the evidence directory.

The modpack drill passed on both NeoForge and Fabric with CC: Tweaked 1.116.2.
A fresh server read the chest at (-8, 1600, -8) and the drive at (-7, 1600, -8).
Both original/restored inventories matched on each loader. The Fabric inventory
contained 1,869 records including its completion marker across 31 source files.

### Fresh generated UUIDs

Strict diffs retain all UUIDs. For independent generation fixtures that create
fresh random UUIDs, run `compare.py diff OLD NEW --generated-ids-from OLD_PRE
NEW_PRE --write-generated-id-map MAP.json` on the first pair, then use the same
two pre-dispatch sources for post-simulation and restart. Pair an identity only
when both generated entries occupy the same cube, XYZ, list index, recursive
passenger index and entity type. The tool rejects duplicate UUID definitions.
It applies the resulting one-to-one mapping to entity and passenger UUIDs and
known UUID references in those entities (Owner, LoveCause, AngryAt, Thrower,
HurtBy, Target, Leash.UUID, leash.UUID and Trusted arrays). Unknown tags and
external references retain strict typed comparison. A stale reference to a
renamed passenger fails even if the two raw reference tags were byte-identical.
The map and changed-identity count are review evidence. The private-save
inventory always retains original IDs, types and references.

If an unclassified NBT path in an entity, block entity, cube field or extras
contains a remapped generated UUID (four-int array or canonical string), the
diff reports the path and fails even if both raw values are identical. This
prevents a stale modded reference from passing after its target changed.
Validate the field's schema before adding it to the explicit reference paths.
