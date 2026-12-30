package com.replaymod;

import net.minecraft.client.player.LocalPlayer;

/** Never constructed: a player by whose class name a replay is told. */
public final class FixtureCamera extends LocalPlayer {
    private FixtureCamera() { super(null, null, null, null, null, false, false); }
}
