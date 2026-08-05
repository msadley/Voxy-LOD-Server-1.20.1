This project ("Voxy LOD Server", mod id `lodserver1201`) is a modified/ported version of
[VoxyServer](https://github.com/PooSmacker/VoxyServer) by PooSmacker, licensed under the
GNU General Public License v3.0 (see `LICENSE`).

Changes from the original: ported to run against the mazenzai 1.20.1 Fabric backport of
[Voxy](https://github.com/MCRcortex/voxy) (`voxy-0.2.13-alpha.jar`), including a rewritten
networking layer (old Fabric Networking API v1 instead of the modern `CustomPacketPayload`
API), adapted server/client source against that jar's pre-`commonImpl` API surface, and
various feature additions (config reload, debug levels, permission-gated commands, client
version compatibility checks, and more).

This distribution does not bundle Voxy itself; it depends on a separately-installed copy,
which remains under its own "All rights reserved" license.
