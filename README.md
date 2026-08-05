# Voxy LOD Server

A companion mod for 1.20.1 Fabric that streams level of detail data from the server to players running Voxy, so they get long range terrain without the server having to trust the client to generate it alone. It's a port of PooSmacker's VoxyServer, adapted to run against [mazenzai's backport of Voxy](https://github.com/mazenzai/voxy) since that's the only build of Voxy that works on 1.20.1. You need this mod installed on both the server and every client for it to do anything. This isn't affiliated with the original Voxy or VoxyServer authors.

Every command has its own permission node, so you can hand out access to specific commands through LuckPerms or anything else that implements fabric-permissions-api. If no permission mod is installed, it just falls back to requiring vanilla operator level 4.

- lodserver.help - help
- lodserver.config - config
- lodserver.debug - debug
- lodserver.reloadconfig - reloadconfig
- lodserver.status - status
- lodserver.import - import (and its all, current, dimension, status, cancel subcommands)

## Building

Clone the repo, drop [voxy-0.2.13-alpha.jar](https://github.com/mazenzai/voxy/releases/download/Voxy/voxy-0.2.13-alpha.jar) into `libs/` since it can't be bundled here due to its license, then run the Gradle wrapper. You'll need JDK 21 or newer.

```
./gradlew build
```

The built jar shows up in `build/libs/`.

This backport was built with the help of AI (Claude Code).
