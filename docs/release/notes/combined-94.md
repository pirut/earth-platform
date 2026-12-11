Earth Platform build 94 recovers and accelerates multi-core terrain streaming, fixes distant LOD and shader-pack consistency issues, introduces seamless full-screen progressive zoom with no visible circle, and resolves G1GC memory-pressure stalls, Windows file-lock hazards, and OpenGL driver overhead.

Requires Minecraft 1.21.1 with NeoForge 21.1.256 or newer, or Fabric Loader 0.16.14 or newer with Fabric API. Optional mods may require newer loader versions.

### Multi-core streaming, memory, and stability

- **Unlocked multi-core terrain and geography throughput:** Removed the client-mesher `giveWay` halving regression on `FarServer`, raised far workers to up to 20 active / 56 I/O-overlapping threads, kept Earth I/O overlap running while near cubes take CPU priority, scaled near-cube workers (up to 16), read threads (4), pending queue (768), and sends/tick (384 / 512 singleplayer), raised Earth preview/climate/water/canopy transfer limits and heap-scaled geography LRUs, and raised client decode/upload/mesher budgets.
- **Fixed singleplayer `LocalPipe` duplicate floods and respawn/dimension-entry cube stranding:** Deduplicated pending `farReal` keys in `LocalPipe` and checked them in `FarRenderer` before re-requesting; added monotonic `cubeEpoch` synchronization between `LocalPipe` and `ServerCubeWorld` so cubes sent during dimension-entry shader compilation before `ClientCubeWorld.reset()` are immediately re-streamed instead of stranding the player with `"Loading terrain at Y ..."`.
- **Fixed Java 21 G1GC false memory-pressure triggers and virtual-thread self-stalls:** Ignored non-evacuating concurrent marking events (`G1 Concurrent GC`), tracked long-lived pools for `tight()` so routine Eden growth no longer sheds caches to 25%, and propagated parent `MemoryPressure` heavy slots to child virtual threads to prevent 5-second self-stalls.
- **Windows AV lock protection and bounded disk queues:** Added retry + `REPLACE_EXISTING` / copy fallback moves for mutable saves (`CubeStorage`, `FarStore`, `FarBuilds`, `CubicSettings`) and resilient temp cleanup in `DiskCache`; bounded and coalesced `FarStore`'s write queue and epoch map; reused a single `EarthStatus` probe `HttpClient`, closed geography `HttpClient`s on shutdown with idle core-thread timeout, fixed `ZoomServer` and `FarServer` session concurrency, and made `PhotonCompat` CRLF-safe.

### Distant LOD consistency and NVIDIA OpenGL 4.6 / Photon FPS

- **Consistent forests, stand-ins, water, and shading across LODs:** Restored real trees at Level 2 (`v=4`) with fast tree checks, matched Earth stand-in colors to real columns, synced `FarTextureArray` readiness before depth pre-pass compilation, restored textured far water under shader packs (`level <= 2`), limited per-corner `upAo` to `level <= 2` (eliminating the L4/L5 jump and improving greedy quad merging on L3–L8 hills), and guarded `FarLooks` against 14-bit look ID overflow.
- **Faster Photon and NVIDIA OpenGL 4.6 rendering:** Fixed the `earth_faceShare()` slope-depth seam and aligned `FarLodShaders.SMOOTH`, kept `EARTH_CROWNS`, `earth_macroDetail`, and `earth_cliffStrata` plain-mode only, halved `SUN` shadow buffer bandwidth (`GL_RGBA8`), capped texture-array anisotropy at 8x, cached all uniform/SSBO handles at link time in `FarLod` and `FarHiddenCull`, added persistent dedicated FBOs in `FarLod`, and ported cached native draw-buffer replay (`FarGpu.Kept.replay()`).

### Seamless full-viewport progressive zoom

- **Zero visible zoom circle:** Widened progressive far zoom (`FarZoom` focus/sharpness), defaulted Iris/Photon shader-pack zoom to full-frustum Level-0 Voxy terrain (opt-in `ZoomPatch` via `-Dearthplatform.zoom.cubes.shaders=true`), and raised plain-mode `ZoomPatch` radius to 96 with a full-viewport coverage gate so real blocks only engage once they fill the entire zoomed screen edge-to-edge.

### Saved worlds

- None of these changes alter saved worlds.
