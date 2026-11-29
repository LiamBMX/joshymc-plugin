# End Gateway beams at spawn (issue #1614)

Decorative End Gateways at spawn keep their block and their black, animated starry texture,
but no longer shoot the purple beam into the sky. Survival and Lifesteal each run it from their
own `config.yml`.

## How the beam works

The beam isn't a particle, so no particle event can cancel it. The client draws it from the
gateway's block entity (vanilla `TheEndGatewayBlockEntity`) only while the gateway is:

1. **spawning**: `age < 200` ticks. A newly placed or pasted gateway has age 0, so it beams for
   10 seconds.
2. **cooling down**: `teleportCooldown > 0`. The server ticks every gateway's `age`. Each time
   `age` reaches a multiple of 2400 (every 2 minutes) it starts a 40-tick cooldown and sends a
   block event to nearby players. That's the periodic beam. An entity teleporting through the
   gateway starts the same cooldown.

`age` is saved with the chunk and sent to clients with the block entity.

## What JoshyMC does

`EndGatewayBeamManager` (`endgateway/`) keeps each affected gateway's `age` between 400 and the
next multiple of 2400 through the Paper API (`EndGateway.setAge`, then
`update(true, false)`: same block, no physics, neighbours untouched). The gateway is never
spawning, and the periodic cooldown never comes due. The block, its exit location, its texture,
beacon beams and other particles are untouched. No NMS, no packets.

- Gateways are found from chunk block-entity lists only (never block scans): at start/reload,
  when a chunk of an affected world loads, when a world loads, when one is placed, and every
  5 minutes over loaded chunks of affected worlds (catches WorldEdit/`/setblock` gateways in
  chunks that stay loaded).
- One task every 30 seconds checks only the tracked gateways and writes only the ones whose age
  needs it (about once every 2 minutes per gateway).
- Nothing is stored. The fixed age is saved with the chunk, so restarts and joining players
  need nothing extra.

The rules are the Bukkit-free `EndGatewayBeamRules`.

## Configuration

```yaml
end-gateway-beams:
  enabled: true
  suppress-in-spawn: true        # suppress in the worlds under spawn-worlds
  affect-natural-gateways: false # true = also every End-dimension world
  spawn-worlds:
    - spawn
```

End-dimension worlds hold the natural gateways. They are only affected with
`affect-natural-gateways: true`, even when listed in `spawn-worlds`. Changes apply with
`/joshymc reload` or a restart. If spawn is in another world, add that world's name to
`spawn-worlds`. The whole world is treated as spawn.

## Limitations

- **Teleporting through a gateway still beams** for 2 seconds. That cooldown is part of the
  teleport itself. Stopping it would mean cancelling the teleport or filtering packets, and
  JoshyMC has no packet library. Decorative gateways players can't walk into never do this.
- A gateway created by WorldEdit or `/setblock` in a chunk that's already loaded may show its
  10-second spawning beam once before the next 5-minute pass catches it. Placed gateways,
  newly loaded chunks and restarts are handled immediately.
- Turning the feature off doesn't restore old ages. Gateways simply resume their vanilla
  2-minute cycle.

## Verifying

1. Place an End Gateway in the `spawn` world (`/setblock ~ ~ ~ end_gateway`), then reload or
   rejoin, or place it in a chunk that loads later. It shows the starry texture and no beam.
2. Stand near a spawn gateway for over 2 minutes. No beam appears. Before this change, one
   appeared every 2 minutes.
3. `/data get block <x> <y> <z> Age` shows a value between 400 and the next multiple of 2400.
4. A gateway in `world` (not a spawn world) or a natural End gateway keeps beaming every
   2 minutes.
5. `./gradlew -I scripts/end-gateway-beam-check.init.gradle.kts endGatewayBeamCheck` runs the
   rule checks.
