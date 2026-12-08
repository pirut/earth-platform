# Java API for other mods

Earth Platform has one small, stable Java API for mods that want to put things at real places:
`io.earthplatform.api.EarthPlaces`. It uses the same projection as `/earth where` and the
[`earthplatform:reached_place`](DATAPACKS.md) criterion. Datapacks need none of this: use the criterion.

A world is scaled to be true to size at the latitude it started at, so the same landmark is at different blocks in
a world that started in Yosemite and one that started on the equator. Store places in degrees and ask `EarthPlaces`
for the blocks in each world.

| Method | What it returns |
| --- | --- |
| `isEarth(Level)` | Whether the level is an Earth world. |
| `toBlock(Level, latitude, longitude)` | `double[]{x, z}` for a place in degrees, or `null` when the level is not an Earth world or the place is off the map (the map stops near ±85° latitude). Floor the values for a block position. |
| `toLatLon(Level, x, z)` | `double[]{latitude, longitude}` for a block position, or `null`. |
| `seaLevel(Level)` | The block height of sea level (62). A block of height is a real metre, so elevation is `y - seaLevel`. |
| `metresPerBlock(Level, x, z)` | Real metres one block spans east-west at that spot (`/earth where` calls it the stretch), or 0 off the Earth. |

Every method is cheap, works on the server and the client, and answers "not an Earth world" for the Nether, the End
and any other level. The class only gains methods; existing ones keep their meaning.

## Using it

Earth Platform is not on a Maven repository, so either compile against its jar as `compileOnly` and only call the
API when it is loaded:

```java
if (ModList.get().isLoaded("earthplatform")) {
    double[] xz = EarthPlaces.toBlock(level, 48.8584, 2.2945);
    if (xz != null) { /* the Eiffel Tower is at block x = floor(xz[0]), z = floor(xz[1]) in this world */ }
}
```

or look the methods up by reflection, so your mod builds without the jar and runs without Earth Platform:

```java
MethodHandle toBlock = MethodHandles.publicLookup().findStatic(Class.forName("io.earthplatform.api.EarthPlaces"),
        "toBlock", MethodType.methodType(double[].class, Level.class, double.class, double.class));
```

Ground height is not part of the API: terrain arrives from downloaded tiles, so it is known only once the area is
loaded. Read it from the level (`getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z)`) after the ground at
that spot is loaded. Blocks placed there are saved with the world like a player's.
