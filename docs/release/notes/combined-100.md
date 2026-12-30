Earth Platform build 100 makes new places load again.

Requires Minecraft 1.21.1 on NeoForge 21.1.256 or newer, or Fabric Loader 0.16.14 or newer with Fabric API 0.116 or newer and **Forge Config API Port 21.1.6 or newer**. The Fabric pack selects Loader 0.19.5 and includes both required dependencies. Optional mods may require newer loader versions.

### New places load again

The server that held the climate data closed. Without that data the game could not make ground anywhere you had not been before, so new worlds and new places did not load. The same data is on a new server, and this build reads it from there.

### Your worlds stay as they are

Worlds, saved places and downloaded data do not change. The files on the new server are the same, so new land fits the land you already have.

### If you use a firewall

If your firewall only allows certain addresses, allow `zhc-c.s3.cloud.switch.ch`. The [FAQ](https://github.com/pirut/earth-platform/blob/combined-100/docs/FAQ.md) lists all of them.

### If you play on a server

A server only lets in players with the same build, so update the server and its players together.
