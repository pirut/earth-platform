Earth Platform build 93 adds true-block zoom on distant terrain, upgrades distant visuals and water to match near blocks, and accelerates geography loading, meshing, and streaming across NeoForge and Fabric.

Requires Minecraft 1.21.1 with NeoForge 21.1.256 or newer, or Fabric Loader 0.16.14 or newer with Fabric API. Optional mods may require newer loader versions.

### True-block zoom

- **Zooming in shows real Minecraft blocks:** Looking through a spyglass or a zoom mod now streams and renders real cubic-chunk blocks directly on distant ridges, cliffs, forests, rivers, and villages (up to 400 km reach with binary ridge refinement), seamlessly masked into the far terrain with matching curvature, Rayleigh/Mie atmospheric haze, Fresnel water, and full Iris/Photon shader-pack support.
- **Fast zoom streaming:** Singleplayer uses a zero-copy `ZoomLocalPipe`, single-flight halo/column deduplication, 4096-entry cache, and up to 8 background workers so zoomed blocks resolve cleanly without hitching.

### Distant terrain visuals, water, and shaders

- **1-block textures, rock strata, and macro detail:** Distant terrain now renders through a 16x anisotropic, sRGB-mipmapped `GL_TEXTURE_2D_ARRAY` (`FarTextureArray`) with 1-block UV tiling on by default, two-pass grass sides, geological strata on steep cliffs, and 2-octave macro variation.
- **Zero-VRAM ambient occlusion and skylight:** 4-corner baked ambient occlusion, neighbor-exposed cliff skylight, and emissives are packed into the existing 16-byte quad format with zero extra VRAM.
- **Physically-based sky, sunset, and night lighting:** Unified Rayleigh/Mie aerial perspective, warm alpenglow sunsets, and dark starlit nights without artificial night fog glow.
- **32-bit depth ocean and river water:** Merged distant water renders with Beer-Lambert depth absorption, 2-octave scrolling waves, Schlick Fresnel sky reflections, GGX sun glint, and zero horizon cracks.
- **Smoother Iris and Photon integration:** Distance-based near-to-far transition with `GL_RGBA16F` depth-disocclusion shadows and `EARTH_CROWNS` foliage detail.

### Speed and memory

- **Faster geography and terrain synthesis:** Deduplicated DEM/WorldCover/Climate caches save ~256 MiB and avoid redundant decoding; CRC32 processed-tile caching, coarse relief `TileRepair`, `WorldCoverSource.scanBox` tree early-out, and zero-readback cloud rendering cut frame spikes and load latency.
- **Zero-alloc far meshing and streaming:** Primitive pooling in `FarFaceMerger`, `FarColumnMesh`, and `FarMesher` cuts meshing time 2.2x–3.3x and allocations 9x–36x; zero-copy singleplayer `LocalPipe`, async `FarDecodeQueue`, lock-free `FarStore`, and Apple Silicon P-core worker scheduling speed up horizon fill.

### Saved worlds

- None of these changes alter saved worlds.
