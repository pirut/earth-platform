Earth Platform build 88 improves Create and Create Aeronautics in the Earth world on NeoForge: schematics above Y 320, ship physics at Earth coordinates, and Create machines at any height. The Fabric build is unchanged.

Requires Minecraft 1.21.1 with NeoForge 21.1.256 or newer, or Fabric Loader 0.16.14 or newer with Fabric API. Optional mods may require newer loader versions.

### Fixes

- **Schematics:** With Sable installed, Create schematics pasted, previewed or printed with the Schematicannon above Y 320 (or below Y -64) kept losing chests' contents, signs, filters and belts, and rails could crash. They now work at any height in the Earth world.
- **Sable ships:** Moving parts mounted on Sable ships (bearings, control surfaces and other contraptions on a ship) were placed far from the ship in the physics scene at Earth's large coordinates. They now stay attached. This may fix planes and rockets that looped endlessly or ignored rudders far from spawn; if yours still do, please report it with the blueprint.
- **Create machines at any height:** Create's height checks now use the Earth world's full height in one place, so mechanical arms, rope pulleys, metal scaffolding, elevators and contraption assembly keep working at any height. Saws fell bamboo and other tall plants taller than 16 blocks, and chorus fruit fired from the potato cannon can now teleport targets anywhere in the Earth world's height.

### Saved worlds

- None of these changes alter saved worlds.
