package io.earthplatform.minecraft.cubic.net;

import io.earthplatform.minecraft.cubic.client.ClientCubeWorld;

/** Client-only bridge; only touched from client payload handlers. */
final class CubicClientReceiver {
    private CubicClientReceiver() {}
    static void cube(CubePayloads.CubeData payload) { ClientCubeWorld world = ClientCubeWorld.current(); if (world != null) world.receive(payload); }
    static void unload(CubePayloads.CubeUnload payload) { ClientCubeWorld world = ClientCubeWorld.current(); if (world != null) world.unload(payload.keys()); }
    static void changes(CubePayloads.BlockChanges payload) { ClientCubeWorld world = ClientCubeWorld.current(); if (world != null) world.apply(payload); }
    static void far(CubePayloads.FarColumnData payload) { ClientCubeWorld world = ClientCubeWorld.current(); if (world != null) world.far().receive(payload); }
    static void scale(CubePayloads.EarthScale payload) { ClientCubeWorld world = ClientCubeWorld.current(); if (world != null) world.far().scale(payload.metresPerBlock(), payload.previews(), payload.projectionId()); }
    static void farSights(CubePayloads.FarSights payload) { ClientCubeWorld world = ClientCubeWorld.current(); if (world != null) world.far().sights(payload.sights()); }
    static void farRefused(CubePayloads.FarRefused payload) { ClientCubeWorld world = ClientCubeWorld.current(); if (world != null) world.farRefused(payload); }
    static void farAsOf(CubePayloads.FarAsOf payload) { ClientCubeWorld world = ClientCubeWorld.current(); if (world != null) world.far().asOf(payload); }
    static void farSame(CubePayloads.FarSame payload) { ClientCubeWorld world = ClientCubeWorld.current(); if (world != null) world.far().same(payload); }
    static void tops(CubePayloads.ColumnTops payload) { ClientCubeWorld world = ClientCubeWorld.current(); if (world != null) world.tops(payload); }
    static void zoomCaps(CubePayloads.ZoomCaps payload) { ClientCubeWorld world = ClientCubeWorld.current(); if (world != null) world.far().zoomCaps(payload); }
    static void zoomPlan(CubePayloads.ZoomPlan payload) { ClientCubeWorld world = ClientCubeWorld.current(); if (world != null) world.far().zoomPlan(payload); }
    static void zoomTile(CubePayloads.ZoomTile payload) { ClientCubeWorld world = ClientCubeWorld.current(); if (world != null) world.far().zoomTile(payload); }
}
