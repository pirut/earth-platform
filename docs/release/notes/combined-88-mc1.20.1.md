Earth Platform build 88 for Minecraft 1.20.1 improves Create in the Earth world on Forge and NeoForge: schematics above Y 15, and Create machines at any height. The Create fixes are Forge and NeoForge only; Fabric gets the shared mixin cleanup for non-Earth dimensions below, with no gameplay changes.

Requires Minecraft 1.20.1 and Java 17, with Forge 47.1.47 or newer, NeoForge 47.1.106, or Fabric Loader 0.16.14 or newer with Fabric API 0.92.0+. One Forge jar runs on both Forge and NeoForge. Optional mods may require newer loader versions.

### Fixes

- **Crash outside the Earth's columns:** On Forge and NeoForge, reading biomes, light or the time of day outside the Earth's cubic columns (the Nether, the End, vanilla worlds or Create schematics) could crash with an `IncompatibleClassChangeError`, because Mixin 0.8.5 rewrote the mod's `Interface.super` calls. Those mixins now run the defaults' own code. Fabric shares the same rewrite.
- **Schematics:** Create schematics pasted, previewed or printed with the Schematicannon above Y 15 (or below Y 0) kept losing chests' contents, signs, filters and belts, and rails could crash. They now work at any height in the Earth world.
- **Create machines at any height:** Create's height checks now use the Earth world's full height in one place, so mechanical arms, rope pulleys, metal scaffolding, elevators and contraption assembly keep working at any height. Saws fell bamboo and other tall plants taller than 16 blocks, and chorus fruit fired from the potato cannon can now teleport targets anywhere in the Earth world's height.

### Saved worlds

- None of these changes alter saved worlds.
