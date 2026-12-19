# Physics Bruhh

A NeoForge mod for Minecraft 26.3 (NeoForge 26.3.0.7-beta and later). Honey and slime blocks stop
being rigid cubes:

- **Honey** melts a few seconds after it is placed, tips over and spreads into a thick puddle.
- **Slime** stays a wobbly jelly cube that sags, bounces back and sticks to what it touches.
- **Pistons** shove both around. A sticky piston grabs the goo; two sticky pistons pulling apart
  stretch it between their heads: slime as an elastic band, honey as strands that thin out and snap.
- **You and the mobs** push the goo aside when walking through it, and it still does what the
  blocks did: honey slows you down and halves your jump, slime throws you back up when you fall
  into it and takes the fall damage away.
- **Dispensers and hands** pour and throw it: a honey bottle becomes a stream of honey, a slime
  ball a flying lump of slime, and both can be taken up again.
- **Every block can be made thicker or thinner** before it is placed: sneak and turn the mouse
  wheel with the block in hand.

Everything is on by default for the vanilla `honey_block` and `slime_block`.

**Water** pours over ledges, splashes into pools and foams on the crests of waves. You can also
place a continuous jet in midair and set its launch velocity. See [Water](#water).

**Lava** that finds room to flow lets go of its block and oozes out as one thick, glowing body
that pours, creeps, crusts over and cools; lava that stands is one smooth surface that heaves and
bubbles. See [Lava](#lava).

And **fire and smoke are gas**: flames and smoke are simulated as moving air around you instead of
being drawn as flat pictures and puffs. See [Smoke and fire](#smoke-and-fire).

## Using it

- Place a honey or slime block, or let a piston push or pull one: it turns into goo.
- Punch the goo anywhere to get the block back as an item (with the block's own breaking sound
  and particles). Less than a block of slime comes back as slime balls; less than a block of honey
  is lost, honey needs a bottle.
- Right click the goo, anywhere on it:

  | In hand | On honey | On slime |
  | --- | --- | --- |
  | empty bottle | fills it (a quarter of a block) | — |
  | honey bottle | pours it in | — |
  | slime ball | — | presses it on (a ninth of a block) |
  | nothing | a taste: a little food | tears a slime ball off |

- Sneak and use a honey bottle to pour it out where you look (the bottle stays); use a slime
  ball to throw it as a lump of slime. Goo that lands on goo of its kind joins it, up to a block's
  worth per piece: four bottles of honey or nine slime balls punched afterwards give the block.
- Goo is thick where it clings to something: a block, a piston, or more goo that does. What comes
  off falls freely: a drop of honey no longer sinks through the air on a rope of honey, and a
  thread drawn out to a single line of particles snaps.
- Goo sticks to you only while you are slow (wading, sneaking): then you draw strings. Walk, run,
  jump or fall and it stays where it is instead of riding along on you. What does stick comes off
  in water or rain, or when you shake yourself: the key for it is R, under Gameplay in the
  controls ("Shake goo off yourself").
- A solid block placed where goo lies squeezes the goo out of itself, sideways and upwards, over a
  fraction of a second. (A honey or slime block placed there turns into goo itself.)
- A stream of honey is not a smooth rod: it starts as a thread, swells, wavers from side to side,
  comes in thicker and thinner gulps and thins out to a thread again before it breaks off. No two
  streams are alike.
- Thickness. Hold a honey or slime block, sneak and turn the mouse wheel (the hotbar stays where
  it is meanwhile): up is thicker, down is thinner, four notches either way, from a quarter to
  four times the usual. The setting belongs to that stack of items (it is shown in the tooltip
  and above the hotbar, stacks of different thickness do not merge) and goes with the block:
  placed by hand or by a dispenser it becomes goo of that thickness, and punched as a whole it
  comes back as a block that still has it.

  | | Thinner | Thicker |
  | --- | --- | --- |
  | Honey | melts sooner, runs out fast into a wide, flat puddle, tears into strands easily | keeps its shape for a long time, creeps slowly, stays a heap, pulls longer strands |
  | Slime | soft and floppy: sags, wobbles long, stretches far | stiff and springy: barely sags, snaps back at once |
  | You in it | honey slows you less; slime throws you back up less | honey slows you more and lets you jump less; slime bounces fully |

  Bottles and slime balls carry no thickness; what they add takes on the thickness of the piece
  it lands on.
- Dispensers: a honey bottle is poured out as a stream and the empty bottle stays inside; a slime
  ball is shot out as a lump; a honey or slime block comes out as a whole block of goo; an empty
  bottle is filled from honey lying in front of the dispenser. With the rule off, or when none of
  that is possible, dispensers do what they always did.
- `/goo clear` removes all goo in the world, `/goo clear <radius>` only what lies within that many
  blocks of you. Nothing is dropped. Needs the same permission as `/gamerule`.
- `/gamerule physicsbruhh:physical_goo false` switches the mod off (blocks behave as in vanilla
  again; goo that already exists stays until it is punched or cleared).
- `/gamerule physicsbruhh:clear_goo true` changes the look: instead of the blocks' pixel textures,
  honey and slime are drawn the way the real things look. Honey is a clear liquid: you see the
  world through it, bent by its surface and coloured by how much of it the light crossed (a film
  is pale gold, a puddle amber, a block's depth deep orange), with a dark outline, a small sharp
  glint of the sun and the sky mirrored in it at a glancing angle. Slime is a cloudy, glossy
  jelly that only lets light through where it is thin. Both throw a shade of their own colour on
  the ground. Off by default; applies to all goo at once.
- `/goolook` (this client only, remembered) picks how that is drawn: `liquid` (the default) as
  described; `shader` as a glossy tinted surface, which is cheaper and is also what the game falls
  back to by itself if the liquid look does not work on a machine; `plain` without any shader of
  the mod's own.
- `/goolook info` says what the simulation is doing on this client: Rust or Java core, how many
  threads, how many pieces of goo and how many of them are moving, how long an update takes, and
  whether it keeps up with real time; where a step of the Rust core goes (its own timers, part by
  part); and, for goo drawn as a surface, how many of its quads are in view and how long handing
  them to the game takes each frame.
- `/goolook threads <n>` (or `auto`) makes the Rust core work on that many threads until the game
  is closed: it changes how long a step takes and nothing else, and is there to find out what a
  machine does best with (`PHYSICSBRUHH_THREADS` in the environment sets it for good).

### Shader packs and Sodium

Sodium needs nothing: with it the mod looks and works as without it.

With Iris and a shader pack switched on, the pack draws the whole world its own way, and a shader
that a mod brings along for things in the world does not fit into that. So while a pack is on:

- Goo with the blocks' textures is handed to the game as ordinary translucent geometry (position,
  colour, light, normal, texture), and the pack lights it like everything else.
- Clear goo (`clear_goo`) stays a liquid. The liquid look is drawn after the world, over the
  picture the pack has finished, so it does not depend on the pack. It is lit by the mod's own
  idea of sun and sky, not by the pack's: the pack's shadows do not fall on it and its effects
  (bloom, fog, depth of field) do not include it.
- `/goolook shader` or `/goolook plain` hands the clear goo to the pack as well, as plainly
  tinted translucent geometry: less of a liquid, but all of it lit by the pack.

Switch the pack off and everything is as before; nothing needs setting, and `/goolook info` says
what is happening. Two switches for the game's start: `-Dphysicsbruhh.packs.liquid=false` always
hands everything over, `-Dphysicsbruhh.packs=true` makes the mod behave as if a pack were on.

Which versions go together is not up to this mod. The jar runs on NeoForge 26.3.0.7-beta and
later. When this was written, the released Iris (1.11.7) asked for Sodium 0.9.2, and those two
only start on an early NeoForge 26.3 (they were tried on 26.3.0.7-beta); on NeoForge 26.3.0.101
Sodium 0.9.2 crashes at start by itself, Iris 1.11.7 does start there with Sodium 0.9.3-beta.3,
and the newest Sodium (0.9.3-beta.4) asks for an Iris that is not out yet. The "Shader packs"
workflow (see Building) finds out afresh what starts with what.

Slime and honey contraptions (flying machines, block conveyors) do not work while
`physical_goo` is on, because the blocks they rely on are no longer blocks.

### What is kept of the original blocks

| | Honey | Slime |
| --- | --- | --- |
| Walking through | 40 % speed, in proportion to how deep you stand in it | slowed on the ground, as on the block |
| Jumping | half height | — |
| Falling into it | a fifth of the fall damage | no fall damage, and you bounce (not while sneaking) |
| Sounds | the block's own: step, slide, break; sliding when a piston moves it | the block's own: step, fall, break; a squelch when a piston hits it |
| Mobs and items | slowed | bounced and slowed |

What cannot be kept: goo is not solid, so nothing can stand on top of it, and pistons do not
drag neighbouring blocks along with it.

## Water

Place a bucket of water above a ledge. Nearby outlets feed a stream of particles which accelerate
under gravity, exchange momentum, hit the terrain and spread across shelves. The mod rebuilds a
smooth surface from their density. When the stream hits a pool, it sends waves and foam out
from the point of impact. By default, ordinary water blocks control swimming, buckets and world
updates. Enable the [drain rule](#draining-a-lake-or-ocean-into-a-cave) for finite water
in the receiving basin.

The four water demos were recorded in Minecraft at 960 × 540 and 60 fps without audio.
Each game tick contributes three rendered frames. Follow the MP4 links below the
previews to watch each scene at its original speed.

### Water sandbox

Open `/waterlook lab` while looking across a pool or the sea. The panel leaves the game running.
Distance is measured horizontally in the direction you face. Position yourself above open water
and leave room between the experiment and the edge of the simulation.

| Tool | What to try |
| --- | --- |
| Jet | Choose speed, height, heading and pitch. Add several crossing streams. |
| Collision | Fire two opposing jets four blocks apart. Increase speed to throw spray from the collision. |
| Whirlpool | Choose radius, speed and rotation. The radial pressure gradient balances the swirling current. |
| Tsunami | Choose the initial amplitude and width. A heading of zero sends the front toward you. Repeat to combine waves. |

Use **Add** to place each experiment. **Close** leaves the sources running. **Undo** removes the
last addition and **Clear** stops all sandbox emitters. Existing drops finish falling. Removing
a wave or whirlpool resets the surface field. Preview experiments are local to the client and
are cleared on leaving the world. The separate persistent source below also affects gameplay.

| Colliding streams | Whirlpool | Wave front |
| --- | --- | --- |
| ![Opposing nozzles](docs/water/collision.png) | ![Vortex in a pool](docs/water/vortex.png) | ![A travelling wave](docs/water/surge.png) |

### 3D FLIP

Open **FLIP** in `/waterlook lab` and stand in front of an empty basin. The default **Pour**
releases a 2 × 2 × 2 block volume six blocks ahead and one block above your feet. Adjust the
dimensions, elevation, speed, heading and spin before pouring. Try a second pour upstream of
the first one. **Undo** removes the last batch of markers. **Clear** empties the local particle
pool. An active nozzle will immediately start filling it again.

| FLIP editor | First contact | Water spreading around a wall |
| --- | --- | --- |
| ![FLIP controls](docs/water/flip-lab.png) | ![Initial impact](docs/water/flip-pour.png) | ![Flow around a corner](docs/water/flip-spread.png) |

Free streams and finite pours share one native pressure solve. Rust deposits particle velocities
on the faces of a staggered 3D grid with three cells per block along each axis and eight initial
markers per cell. It applies gravity, closes solid faces and solves for pressure in the wet cells.
The updated particle velocity combines 96% FLIP and 4% PIC. Midpoint integration and swept
block contacts run in two to four substeps per game tick. Water can travel both above and below
a shelf at the same horizontal position.

- `/waterlook flip` keeps runoff from continuous sources in the local simulation beyond its
  normal 2.7-second lifetime. Finite pours persist in all native modes. The limit is 12,288
  markers, about 57 blocks of seeded liquid. An oversized batch is rejected as a whole.
- Markers entering pools transfer a disturbance to the surface simulation. Markers in solid
  blocks or outside the local box (23 blocks on each side of the camera) leave the solver.
  This client sandbox does not save volumes, create source blocks or change swimming rules.
- `/waterlook info` shows the wet cell count and the RMS divergence error before and after the
  pressure solve, including the small volume correction. Fast mode reduces pressure iterations
  and surface sampling. A separate mesh budget lowers sampling for dispersed sheets.

### World effects

**Use a disposable world or a backup. A tsunami can permanently break blocks.** The editor opens
in **Preview**. To affect the world, choose **Tsunami** or **Whirlpool**, switch to **World (OP)**
and press **Launch in world**. Stand facing an exposed water source 2–11 blocks ahead. Distance
is horizontal. The server requires game master permissions and the bundled Rust library. The
server and clients should use the same mod build.

| Command | Result |
| --- | --- |
| `/waterforce surge 8 11 7.5 180` | Starts a 7.5-block crest eight blocks ahead, with a half-width of eleven. It travels away from you toward the far shore. Set the angle to 0 for a wave heading back toward you. |
| `/waterforce vortex 8 8 3.8 1` | Starts an eight-block whirlpool with a peak tangential speed of 3.8 blocks/s. Use −1 as the last argument to reverse spin. Both directions pull inward and down. |
| `/waterforce stop` | Ends the active event in this dimension and removes its temporary flowing layers from loaded chunks. Broken blocks, drops and entity positions stay changed. |

A dimension can run one wave for 125 ticks or one whirlpool for twelve seconds. The server
samples connected water and terrain in loaded chunks. The surge uses a 49 × 49 finite-volume
shallow-water grid with wetting and drying, bed steps, friction and four substeps per game tick.
A single direct buffer crosses JNI. The model tracks one surface per column, up to six blocks
of initial water depth and nine blocks of rise. A wave can overtop low ground, run inland and
move players, mobs, boats and loose items. Depth and momentum determine the impulse. Pressure
can remove one exposed block per column, up to eight per tick and 64 per event, with a hardness limit of 2.
Unbreakable blocks and block entities are excluded from direct erosion. Minecraft neighbour
updates and ordinary fluid behaviour can cause further changes. The server models surface runoff.
Nearby clients reconstruct the crest from water levels. Foam pockets move across the face
of the wave in world space. The overturning lip releases a short 3D FLIP sheet. After five
particle steps its markers render as individual droplets, still moving and colliding in FLIP.
Only the server determines damage.

Strong wave and jet impacts also drive a client ragdoll on living models with a body part.
The torso, head and four limbs follow constrained endpoints with damping and block contact.
Humanoids and quadrupeds use their own limb names. Living mobs recover over 42 ticks.
Death can trigger the same pose until the entity disappears. Custom skeletons can have
limited or no articulation. Normal movement and combat retain their Minecraft hitboxes.

| Breaking crest | Mobs swept by the wave |
| --- | --- |
| ![Surge with spray](docs/water/breaker.png) | ![Impact on the test shore](docs/water/impact.png) |

The server places flowing water in air and drains it as the crest passes. It leaves source
blocks alone. The whirlpool uses a driven rotating flow over connected wet columns. Its
downdraft is strongest in the core. Nearby clients add foam, refraction and surface motion
with the GPU if available. Server forces work without a graphics device.

| Flooding the bank | Whirlpool after the wave |
| --- | --- |
| ![The crest carries a pig over the shore](docs/water/inundation.png) | ![The water recedes and the chest and bedrock remain](docs/water/downdraft.png) |

### Fluid editor

Install [LDLib2 26.3.2.51](https://modrinth.com/mod/ldlib/version/y4LzmjM5) on the client for
the modular editor. This version requires NeoForge 26.3.0.16-beta or later. A client without
the library uses standard Minecraft controls. Developers can use
`./gradlew runClient -PwithLDLib=true` to test the LDLib2 interface.

- `/waterlook lab` opens the water tools. The world commands above also work from chat.
- `/gaslook lab` places up to eight local flame emitters. Set height relative to your feet,
  horizontal distance, radius, fuel, smoke, heat and discharge speed. Switch between ordinary
  and soul fire or aim two nozzles at one another. Adding a source requests the volumetric
  Compute solver. Use `/gaslook info` to check the actual backend and `/gaslook high` for a finer
  grid. The server's physical gas rule still applies. These emitters do not ignite blocks.
- `/lavalook lab` adjusts heat, cooling, viscosity and bubble rate on the client. Aim at an
  open lava lake. Heating from below drives motion automatically. **Stir lava** adds an
  optional impulse. Heat diffuses through a 256 × 256 surface grid. Crust grows faster at banks, damps waves, and breaks
  under strain. The controls affect lake rendering and surface motion. They leave the server's
  block conversion and damage rules unchanged.

| Water | Fire | Lava |
| --- | --- | --- |
| ![World mode in LDLib2](docs/water/world-panel.png) | ![Compute fire emitter](docs/water/fire-panel.png) | ![Cooling lava](docs/water/lava-panel.png) |

### Make a continuous jet

With commands enabled, stand on dry ground facing east and run the following command. Leave
about seven blocks clear in front of you.

```mcfunction
/summon physicsbruhh:water_source ~1 ~1 ~ {Vx:5.5f,Vy:2f,Vz:0f}
```

The invisible source is saved with the world and keeps emitting without a water block. Set
`Vx`, `Vy` and `Vz` in blocks per second along east, up and south. Negative values reverse the
direction. Speed is capped at 12 blocks per second. Omitting the three values gives a vertical
fountain. To remove the nearest source within 16 blocks, run

```mcfunction
/kill @e[type=physicsbruhh:water_source,distance=..16,sort=nearest,limit=1]
```

The server traces the main jet until it hits a solid surface or a source fluid. It pushes loose
items and creatures and puts out burning entities along that path. The client handles the finer
detail, including splash droplets and runoff after impact. Water from these emitters never places
blocks or permanently fills a dry room.

For player contact the client samples the animated head, torso, arms and legs, including
the local avatar in first person. Rust tests FLIP particles against the six rotated cuboids.
An arm sweeping across a particle pushes it out to a free face. The viscous solver uses
short moving boxes along each limb. The server estimates the six cuboids from the player's
pose and facing to decide jet impulses. It cannot see custom client animations or armour.

| Water from a wall under pressure | Fountain on a dry floor |
| --- | --- |
| ![Jet leaving a stone opening and hitting the pool](docs/water/jet.png) | ![A fountain arching over dry stone](docs/water/fountain.png) |

### Pools, rivers and oceans

Water absorbs light with depth. Warm seas have clear turquoise shallows and sun patterns on
the bottom, cold oceans have a deeper blue and swamps have suspended silt and much less swell.
The properties blend at biome boundaries. Four long waves and three shorter crossing waves
combine with local disturbances from rain, moving boats, swimmers and falling objects. The
surface normal follows the same wave phases as the geometry. Small ripples fade at a distance
to limit shimmer. Sunlight forms a path of glints on rough water (GGX with Smith masking)
and shines through steep crests. Reflections soften with distance. On the full setting,
depth intersections with the bank collect broken lines of foam.

| Warm ocean | Low sun over the same beach |
| --- | --- |
| ![Clear water with sunlight on the sand](docs/water/warm-ocean.png) | ![Sunlight reflected in wind-driven ripples](docs/water/low-sun.png) |

### Waves and boats

Try `/weather rain`, `/weather thunder` and `/weather clear` on an open sea. Three longer
wave components grow and decay with rain and thunder. Water in swamps stays calmer.
Rust samples the same wave phases under the bow, stern and both sides of each exposed boat.
The height and slope affect buoyancy and drift alongside the current and paddle input. The
renderer adds pitch and roll. The controlling client drives a ridden boat and the server
drives an empty one. Vanilla still controls submersion. The weather model does not read
back the local GPU wave grid.

[![A boat riding the swell during thunder](docs/water/storm.webp)](docs/water/storm.mp4?raw=true)

[Boat in a thunderstorm · MP4 · 60 fps · 13.5 s](docs/water/storm.mp4?raw=true)

### Draining a lake or ocean into a cave

**This changes the saved world. Use a backup or a test world.** The rule is off by
default and requires the native library on the server. Use the same mod build on both
ends. Keep water rendering enabled to see the falling stream.

1. Run `/gamerule physicsbruhh:drain_water true`. While enabled, neighbouring sources
   cannot replace missing water, including in infinite-water farms. Try a single
   bucket on a dry, level floor. Its contents spread into a shallow layer.
2. Open a hole in the bottom or side over a lower, open cavity. A one-block sill works
   if there is a drop immediately outside. A deeper opening produces a faster jet.
3. Plug the hole to stop the discharge. Water already in flight still lands.
   `/gamerule physicsbruhh:drain_water false` restores normal renewal for ordinary
   sources. Finite water already in the basin continues to settle. Keep the mod
   installed in worlds containing these blocks.

[![A side opening at three different water levels](docs/water/pressure.webp)](docs/water/pressure.mp4?raw=true)

[Side outlet at three depths · MP4 · 60 fps · 18 s](docs/water/pressure.mp4?raw=true)

The clip shows three separate runs in the same tank. Each lasts six seconds.
The starting water depth above the sill is 5 m, then 1 m, then 25 cm.

For a one-block square side opening, Rust integrates the outflow speed over the
submerged part of the opening. The pressure head comes from the water immediately
inside the wall. Once the surface falls below the top of the opening, the lower
part still flows while air occupies the rest. At 25 cm the opening passes one
eighth as much water per second as at 1 m. The flow can run along a one-block
sill before it falls.

An enclosed, fully loaded tank with up to 256 source blocks and a side opening
at floor level uses the finite-volume solver on both sides. The water above
the inlet falls and neighbouring cells refill it. This conversion persists in
the saved world. Larger reservoirs and open shorelines use the sparse solver
below, with whole-block changes in upstream level.

Rust follows shared wet faces between columns across chunk boundaries. It caches
heights in sparse tiles and walks the frontier in batches. The server checks saved
chunk status before requesting a cold chunk. Up to 12 temporary tickets per dimension
let a drain continue past view distance without requesting new terrain at the coast.
There is no fixed reservoir radius or receiving cell count. Time and memory grow with
the explored area. Up to four outlets can run per dimension. New transfers pause
during a world wave or whirlpool.

To empty an ocean, open the inlet at the bottom and provide enough space below it.
The drain can reach the connected water in generated terrain. Water below the inlet,
behind an exposed ridge or in waterlogged blocks stays in place. If the cave fills,
open another outlet lower down. Large oceans take time even at high pressure.

[![Bottom outlet closing and reopening above the receiving pool](docs/water/drain.webp)](docs/water/drain.mp4?raw=true)

[Closing and reopening the bottom outlet · MP4 · 60 fps · 40 s](docs/water/drain.mp4?raw=true)

For a one-block bottom opening the server uses `0.62 × sqrt(2gh)` m³/s at the
centre of the opening. The sparse solver debits whole sources. The local tank
solver debits fractions of a source. Each parcel travels to the impact column
and retains its remaining volume and arrival time across saves. A falling jet
occupies no vanilla flowing-water cells, so it cannot be climbed or collected
in midair.

Rust updates the receiving water at 20 Hz. Gravity fills empty space below a cell.
Water crosses shared faces according to the pressure gradient, horizontal momentum
and the incoming jet's downward impulse. Each transfer subtracts the same amount
it adds on the other side. The world stores the result in `physicsbruhh:basin_water`
in units of 1/128 m³. Only a full cell can fill a bucket. The game approximates
swimming depth with its ordinary fluid levels. The renderer and FLIP collisions use
the finer depth. Small amounts can remain as a film on the floor.

The server processes up to 512 awake cells and their immediate neighbours per
dimension per tick. Settled cells wake when their surroundings change. Unloaded
faces stay closed until the adjacent chunk loads. Water amounts persist in chunk
data. Local velocities restart from rest after unloading.

Near the player, Rust emits FLIP particles across the wet part of the aperture.
The solver fills missing velocities on open faces before solving pressure,
then extends both velocity fields into the narrow band sampled by the particles.
The renderer reconstructs the stream from particle density and uses surface
velocity to advect ripples and estimate where a refracted ray leaves the jet. Detached markers become spray.
Repeated impacts entrain air independently of the wave impulse. Both the CPU and
compute solvers carry foam across wet faces, spread it and let it decay. Waves,
spray and foam have a finite rendering range independent of the server drain.

For comparison, the generated shader in Epic's `Grid3D_FLIP_Emitter` has
velocity extrapolation stages on either side of the pressure solve. Epic lists
the emitter and the Pool and Hose systems in its [UE 5.9 dependency manifest](https://github.com/UnrealEngine/UnrealEngine/blob/57158df66100894d30bfab1ef1050c8ca62b4707/Engine/Build/Commit.gitdeps.xml#L91324).
Physics Bruhh uses its own [Rust staggered grid](native/src/water/flip.rs),
[particle solver](native/src/water/jets.rs) and [discharge model](native/src/water/drain.rs).

![Aeration and spray at the impact point](docs/water/whitewater.png)

To reproduce the side-outlet test, build an enclosed tank with an internal volume of
6 × 7 × 5 blocks and an empty 13 × 7 basin with its floor five blocks lower. Open
one block in the centre of the shared wall at the tank floor. The maximum mean
depth after transfer is 210 / 91 ≈ 2.31 blocks. Subtract any water left in the
tank or still in flight before comparing measured volumes. Watch for
the thin wetting front crossing the floor, then the pool rising across its full width.

To check the receiver and reservoir independently of rendering, run
`cargo test --release --locked --lib water::basin` and
`cargo test --release --locked --lib water::drain` in `native/`. The large-basin
case removes all 3,151,875 units of a 1,025 × 1,025 × 3 reservoir. It advances
the volume counter directly to test connectivity. It does not measure Minecraft
chunk loading or real-time discharge.

### Floating plants

Swamps and mangrove swamps have duckweed rafts, flowering lily pads and shoreline reeds.
Duckweed drifts freely. A lily stem bends in a weak current and tears under sustained drag.
Reeds resist more force and lie flat when uprooted. Rafts slide along banks, and a whirlpool
spins them inward and pulls them below the surface. Boats, swimmers and jets push plants aside.

To try this, face a patch of duckweed, open the water sandbox and place a whirlpool in the
patch. Reverse its rotation to see the leaves turn the other way. A wave in Preview can also
tear stems. In World mode, the surge can flood land and destroy blocks. Use a test world for
that mode. `/waterlook info` reports cumulative uprootings and submersions for the current
client simulation.

| Quiet swamp | Whirlpool in the same pool |
| --- | --- |
| ![Duckweed, flowering lily pads and shoreline reeds](docs/water/swamp.png) | [![Rafts and torn stems spiralling into the vortex](docs/water/plant-vortex.webp)](docs/water/plant-vortex.mp4?raw=true) |

[Whirlpool pulling plants underwater · MP4 · 60 fps · 7.5 s](docs/water/plant-vortex.mp4?raw=true)

Rust tracks the mod's plants in a moving **64 × 64 block** patch. A 32 × 32 centre uses
the detailed wave grid. The outer ring reads water levels and currents from cached
section meshes and draws a single quad per layer. Each clump has a position,
velocity, rotation and root strength. Its original block identifies it across chunk mesh
rebuilds. The solver samples the local current and jet impacts. It estimates wave transport
from the launch depth in Preview and from inundation height and direction in World mode.
The vortex uses the compute shader's radial profile. These estimates avoid GPU readback.
Outside the patch or without Rust, plants use their seeded positions. Plant movement is local
to the client and resets when the area leaves the cache. It does not move vanilla lily pad
blocks or create drops.

### Performance and limits

The default physics engine is Rust. It receives a batch of nearby collision shapes through JNI
and returns a surface mesh and impact events. With no native library the Java fallback
supports basic jets and waves. The FLIP editor and server world experiments require Rust.
The shader option keeps free streams on the CPU.

- `/waterlook compute` uses OpenGL or Vulkan compute shaders for a 256 × 256 surface grid
  with eight substeps per game tick. Whirlpools and wave fronts automatically request this mode.
  If compute is unavailable, the CPU handles ordinary waves and the panel reports the limitation.
- The GPU solver uses the linearised shallow-water equations with staggered velocities, depth
  sampled down to 6.375 blocks, reflecting shorelines and damped outer edges. A tsunami starts
  as a travelling elevation pulse with a trough. Its speed depends on depth. The separate [server solver](#world-effects) handles
  inland flooding and block erosion in World mode.
- `/waterlook on` enables the full effect by default. Refraction and reflections use the current
  frame, with a sky fallback when a reflection leaves the picture.
- `/waterlook fast` skips the background and depth copies, reduces mesh resolution and emits
  fewer particles. `/waterlook info` reports active sources, particles, faces and CPU time per tick.
- `/waterlook off` restores the game's water. This setting is local and remembered. An active
  shader pack also takes over water rendering. Custom jets are then invisible and their server
  effects continue until their sources are removed.
- The client simulates the nearest water surface at each position in a moving 32 × 32 block
  area. The CPU grid has 128 × 128 cells at 40 Hz. The wave solver sleeps when undisturbed. Distant water uses a simpler mesh.
- Up to eight nearby natural outlets and eight placed or sandbox sources share a pool of
  markers and 768 spray drops. Up to 1,024 airborne FLIP markers can render separately. Stand within 16 blocks of a placed source to see its jet.
  The Java fallback supports 1,800 markers. Natural outlet speed depends on the water height above the opening. This is a
  local approximation of head pressure, with no simulation of enclosed pipe networks.

The numerical GPU smoke test runs with `python tools/rig/water.py` from the repository root.
It needs NumPy, ModernGL and an EGL compute context. It checks wave speed at two depths,
shoreline isolation, foam buildup and decay, vortex drawdown and the texture sent to the renderer.
With the same dependencies, `python tools/rig/lava.py` checks that an unstirred lake moves,
higher viscosity damps the motion and the banks form crust faster than the interior.

## Smoke and fire

With the game rule `physicsbruhh:physical_gas` on (the default) the air in a box around you is
simulated: how it moves, how hot it is, how much smoke and unburnt fuel it carries.

- **What feeds it**: blocks of fire and lit campfires (soul fire burns blue), torches (a thread of
  smoke), the air over lava, lit furnaces (smoke as from a chimney), burning creatures and a
  burning player, explosions (a fireball that swells, pushes the air away and leaves a cloud).
- **What it does**: fuel comes up in a few wandering jets and burns into tongues of flame; hot gas
  rises and cools, smoke is carried along, curls, thins out; blocks are walls: smoke gathers
  under a roof and comes out round its edges.
- **What it looks like**: flames glow in the colour of their temperature (yellow-white where
  hottest, orange, dark red at the tips), brighter the hotter, in tongues and gaps finer than the
  grid (a pattern carried up with the hot gas), with edges that waver and a glow that spills over
  what is around them; smoke is dark and thick, lit by the sun and the sky,
  shaded by the smoke between it and the sun, and lit from below by the flames under it. At night
  the fire is what lights its smoke. What is seen through a flame and the hot air over it wavers.
- **The game's own fire** is left out where the gas is drawn: the flat flames of fire blocks and
  campfires (the logs stay), the puffs of smoke over them, the puff of an explosion, the flames
  across the screen when you burn. Outside the box, and with the rule off, all of that is as ever.

`/gamerule physicsbruhh:physical_gas false` switches it off for everyone. On each client:

| Command | |
| --- | --- |
| `/gaslook low` | a box of 24 x 16 x 24 blocks, 4 cells to the block |
| `/gaslook medium` | 24 x 20 x 24 blocks, 6 cells to the block (the default) |
| `/gaslook high` | 32 x 24 x 32 blocks, 8 cells to the block (12.6 million cells) |
| `/gaslook ultra` | 40 x 28 x 40 blocks, 8 cells to the block (22.9 million cells) |
| `/gaslook off` | fire and smoke as the game draws them, on this client only |
| `/gaslook solver auto\|gpu\|compute\|cpu` | where it is computed (see below) |
| `/gaslook range 24`, `32`, `48`, `64`, `96` | how wide the box is, in blocks, whatever the setting above says (it is about two thirds as high). The grid is as fine as that setting asks for if that fits into about a gigabyte of the graphics card's memory, otherwise as fine as does; the answer says what it came to and how much memory it takes |
| `/gaslook info` | which solver, how many cells, how long a step and the drawing take, how much of the box is being computed |

**Where it is computed.** On the graphics card: every step of the solver is a pass over a texture
(`shaders/core/gas_*.fsh`), and so is the drawing. Where those passes do not work, the Rust core
computes a coarser box (24 x 16 x 24 blocks, 2 cells to the block) on a thread of its own and the
graphics card only draws it. If that does not work either, fire and smoke stay as the game draws
them, and the log says why.

`/gaslook solver compute` runs the same steps as compute shaders instead of drawing them: the
game's graphics layer has no such thing, so they are run by what is under it (Vulkan, or an
OpenGL that has the calls of 4.5, whatever version it says it is). The programs are the passes'
own shaders, called for every cell instead of for every pixel, so the numbers are the same; what
is saved is setting up and clearing a render target for every pass. It is asked for and not
chosen because it has run on one real graphics card only (see Limits): if it fails to start, the
passes are drawn as before and the chat says why; `/gaslook solver gpu` goes back.

**What is not computed.** Gas is seldom everywhere in the box: a campfire and its smoke fill a few
dozen blocks of thousands. The solver on the graphics card works only on a smaller box round what
there is (the gas last seen and three blocks more, the blocks that feed it and the room over
them, burning creatures, for three seconds the place of an explosion); `/gaslook info` says how
much of the whole that is. `-Dphysicsbruhh.gas.whole=true` computes everything always.

That part grows at once and shrinks only now and then, because a texture that held something
outside the part it is written over has to be cleared first; as long as the part stays or grows,
nothing is cleared, and a step costs what the part costs and not what the box would. (Clearing
every texture before every pass used to be most of the cost of a wide box with one fire in it.)
The fine grid's textures are left uncleared only while the part is less than a quarter of the box:
they are then written over with nothing where no block is awake, which is cheaper than clearing a
large texture and dearer than clearing a small one.

**The map of the world in the box** (what is solid, what burns, how light it is) moves with the
box: what stays in the box keeps what is known of it, and only the blocks that have come into it
are looked up in the world. The rest is gone over again a few thousand blocks a tick; in a wide
box that takes seconds, so the columns near the player are gone over more often, and those around
an explosion a moment after it.
Inside that box, smoke, heat and fuel (the fine grid, where most of the work is) are worked on
only in blocks that are awake: where something feeds the gas, or where gas was seen in the block
or in one of the six next to it after the last step. Over one fire in a box of five thousand
blocks that is four hundred. The Rust core does the same.

**The pressure.** What keeps gas from piling up is found in steps down and up four grids, each
twice as coarse as the one before, instead of by many rounds on one: measured against the exact
answer in the Rust core (`examples/gas_pressure.rs`), sixteen rounds left what is taken off the
velocity 11 % off over a campfire and 53 % off in an explosion; two rounds before and two after on
every grid leave it 4 % and 8 % off for less than half the work.

**How fast.** `/gaslook info` shows the time a step takes by the graphics card's own clock (and the
time the drawing takes), so it can be compared with other solvers on the same machine at the same
number of cells. It has only ever been run on software rendering here (see Limits), so there is no
measured number for a real graphics card in this file.

## Lava

Two things happen to lava.

**Lava that stands or is already flowing** is drawn by the mod instead of by the game: every block
of it, wherever it is. Those blocks are left exactly as they are; only what is seen is the mod's
(the rest of this section up to "Lava that lets go").

**Lava that starts to flow** does not do what the game has it do. See
[Lava that lets go of its block](#lava-that-lets-go-of-its-block).

**One surface.** Instead of a tilted square per block the top is one smooth sheet through the
levels of the blocks; where lava ends in the open it ends in a rounded front that comes down to
the floor, not in a wall; against glass and other things that are not full blocks it stands flush.
When a level changes the surface travels to its new height, and lava that is new to a block comes
in from the side it runs from.

**A heavy liquid.** In a square of 64 by 64 blocks around the player (four cells to the block) the
graphics card keeps how far the surface stands above or below where it rests and how fast it is
rising, and steps that every frame. Whatever pushes the surface starts a wave: the wave spreads,
is thrown back by the banks and dies away quickly, as it does in something that thick. A creature
or a thing that falls in makes a hollow with a rim, and throws up drops if it falls hard; wading
through lava ploughs it. Where the lava was stirred its crust is torn for a while.

**Bubbles.** Where lava lies in a pool (a block of it with lava all around; the deeper and wider,
the more and the larger) gas comes up through it now and then: the surface swells into a dome, the
dome bursts with a pop, its skin flies off as drops that fall back, and a ring runs out from where
it was. The drops are bodies thrown under gravity, each at a speed of its own.

**How it looks** is taken from photographs of lava. What is worked out for every pixel is how hot
the surface is there; colour and brightness follow from the heat the way they do for anything
that glows by being hot. Lava on the run is a bright sheet drawn out into bands and strokes along
the way it runs, with torn rafts of crust that travel with it, more of them towards its edges and
where it is thin. Lava that stands still has set into plates with glowing cracks between them,
with patches where hot lava wells up and the plates have gone under. Falling lava is a bright
stream with hardly any crust. The crust is dark rock, lit by the sky like rock.

| Command | What it does |
|---|---|
| `/lavalook on` | the mod draws the lava (the default) |
| `/lavalook off` | lava as the game draws it, on this client only |
| `/lavalook info` | how much lava the mod is drawing, and what it costs |

With a shader pack on, the pack draws the lava its own way and the mod's lava waits until the
pack is off. If the mod's shaders do not work on a machine, that is said once in the log and the
game's own lava is back.

### Lava that lets go of its block

In the game a block of lava that finds room next to it stays where it is and fills the blocks
around it with thinner and thinner copies of itself, for ever. With the game rule
`physicsbruhh:physical_lava` on (the default), within 48 blocks of a player, it does what a block
of something thick and liquid would do: **the block itself lets go**, and what was in it flows
out as one body.

![Lava from a bucket spreading and lighting the wall](docs/water/lava-pour.png)

- Pour a bucket in the open. At the end of the placement tick, an exposed source with room
  to flow becomes a viscous body of 1,728 particles. Water reactions take priority. There is
  no need to open the editor. Enclosed lakes keep their blocks and simulate surface convection.
- Opening a hole in the side of an existing pool releases lava when it next tries to spread.
  Lava bulges over the edge, flows down the wall and creeps over the floor. A block can take
  ten to twenty seconds to leave a hole and half a minute to come to rest.
- **It is as much lava as the block held.** One block gives one block's worth; it does not go on
  coming. A layer of it stays behind wherever it has been (in the hole too).
- **A lake drains block by block.** When a block has let go, the blocks of lava next to the gap
  it left have room in their turn and follow, a second and a half apart: first the one behind the
  hole, then its neighbours. At most six pieces are let go around one place within twenty
  seconds, and sixteen may lie there at all (each is seventeen hundred particles to simulate);
  further blocks hold until there is room again.
- **It cools, and stiffens as it does.** Fresh lava has no strength of its own and runs for as
  long as it is thick enough to push itself along; from twelve seconds on the cold gets into it,
  and half a minute later it holds its shape. For a few seconds it is all yellow. Then a crust of dark rock takes it over in
  patches: on top before the flanks, later where it is still on the move, last along its edges and
  wherever one looks along its skin. The patches belong to the lava: they travel with it and are
  drawn out and torn where it stretches. After a minute and a half it is a dull crust with a few
  glowing seams, and after two minutes it crumbles away where it lies.
- **It lights what is around it.** The game's light knows nothing of lava that is not a block (and
  the block that gave light is gone), so the glow on the walls and the floor is drawn by the mod.
- **It burns.** A creature, a player or a dropped thing the lava touches is set alight and hurt
  as in a block of lava; things that burn near it catch fire the way they do near lava.
- **It can be a block again.** Lava that has run into a hollow and filled a block of it to the
  brim (something under it and on all four sides) becomes a block of lava there.
- **In water it is put out**: a hiss, and cobblestone if it was most of a block.
- Lava shut in on all sides is left alone, and so is lava that is already flowing (a lava-fall in
  a cave goes on falling the game's way) and all lava further than 48 blocks from every player:
  the world is generated the way it always was.
- A piece of lava is not something to hit or to scoop up.

`/gamerule physicsbruhh:physical_lava false` gives lava back to the game: it flows block by block
again (pieces that are already out stay until they have cooled). `/goo clear` removes them.
`/lavalook info` says how many pieces this client is simulating and how they are drawn.

It is drawn from the particles of the simulation, after the world, like clear goo: every particle
a disc, the discs merged into one surface on the screen, then what the surface carries, then the
lava itself and its glow on the world. With `/goolook plain`, with a shader pack that is handed
everything, or on a machine where those passes do not work, it is drawn as a plain glowing
surface instead.

## How it works

| Part | Where | What it does |
| --- | --- | --- |
| Water | `native/src/water/` and `shaders/core/water.comp` | 3D FLIP, terrain collisions, surface nets, server inundation and a moving wave grid. The optional compute path shares the gas solver’s graphics backends. |
| Simulation core | `native/` (Rust) | Position-based fluid with a spring network on top: springs that creep and tear make honey, permanent springs make slime. Collides with block boxes, moving piston parts and creatures, sticks to surfaces, builds the surface mesh. Runs on several threads; the result does not depend on how many. |
| Java twin | `src/main/java/physicsbruhh/sim/JavaSim.java` | The same algorithm in plain Java, single-threaded. Used when the native library cannot be loaded. CI checks that the two agree on the scenarios in `src/simcheck`. |
| Server side | `GooEvents`, `GooEntity`, `GooCommands` | Decides when a block becomes goo (placement, piston about to move it), keeps a small marker entity so it is saved and synced, applies the blocks' effects to mobs and falls, runs `/goo clear`. |
| Server side, hands and dispensers | `GooEntity`, `GooEvents`, `GooDispense` | A marker also knows how much goo its piece holds. Pouring, throwing and scooping change that amount and say where and with what velocity; clients let the same happen to their simulated goo (a stream or a lump out of a spout, particles taken away near a point). |
| Client side | `client/` | Runs the simulation on its own thread at 60 Hz, feeds it the blocks, pistons and creatures around the goo, draws it, applies the blocks' effects to the player. |
| Lava that lets go | `LavaFlow`, `mixin/LavaFluidMixin`, `client/LavaGoo`, `shaders/core/lava_splat`, `lava_skin`, `lava_goo` | The one place where the game asks whether lava may spread into the next block is hooked (the only thing in this mod that reaches into the game's own code; if the hook cannot be put in, lava flows as it always did). A whole block of lava that asks becomes a marker entity instead, like honey, and the clients simulate it as a third material of the same core: liquid from the start, no strength of its own, does not cling. The clients tell the server what only they know: which creatures stand in it, where each piece has got to, where it has filled a hollow. |
| Drawing | `client/GooRenderer`, `client/GooFluid`, `assets/.../shaders` | Textured goo is a surface mesh with the mod's shader (gloss, sky reflection, colour by depth; works with and without "improved transparency"). Clear goo is drawn from the particles themselves, after the world: discs into a nearest-surface texture and an amount texture, an edge-keeping blur that turns the heap of discs into one surface, then one pass that bends the picture behind it, lets the goo absorb light by its thickness, and adds the mirrored sky and the sun's glint; a pass from straight above gives the shade on the ground. The colours and the way light behaves were set against photographs of honey, poured caramel, toy slime and jelly. |

The mod jar carries the native library for Windows x64, Linux x64 and macOS (Intel and Apple
silicon). On anything else, or if loading fails, it falls back to the Java simulation and says so in
the log.

The core uses two thirds of the machine's processors, twelve at most (half of them on a machine
with four or fewer); they only work while goo is moving. `PHYSICSBRUHH_THREADS=<n>` in the
environment overrides that.

What keeps the core quick when there is a lot of goo:

- Where the processor has them (AVX2: about every desktop processor since 2015), the loops over a
  particle's neighbours work on eight neighbours at a time instead of one. The numbers are the same
  to the last bit either way, and a test holds the two against each other; `PHYSICSBRUHH_PLAIN=1`
  in the environment switches the wide way off. On Apple silicon the core works one at a time.
- The neighbour lists are walked in the order they lie in memory.
- With the wide registers nothing is carried from the density to the correction: the correction
  works the kernel towards every neighbour out again. Carrying it meant sixteen bytes for every
  neighbour of every particle, written and read three times a step: half a gigabyte a step for
  eighty thousand particles, which at sixty steps a second is more than a desktop's memory moves.
  (On two cores this is no quicker; it is meant for many threads, where it has not been measured.)
- Springs are relaxed on all threads: every piece its own, side by side, then the springs between
  two pieces, pair by pair, in rounds in which no piece is in two pairs. A lake of honey, where
  every piece is joined to its neighbours, used to do all of this on one thread.
- Nothing is sized by how much goo there could be: room for pieces is made as they come, the table
  particles are looked up in is as large as the number of particles that are moving, and the blocks
  around the goo are kept in a table that does not care how far apart they are.

On the machine this was measured on (two cores of a 2.1 GHz server processor), a step with 24
pieces moving (41 thousand particles) took 92 ms on one thread before and takes 70 ms now, and
51 ms against 42 ms on two; a lake of 24 pieces takes 76 ms on one thread and 45 ms on two. See
`cargo run --release --example bench -- 24 3 [lake]` in `native/`.

On a real desktop it has been reported once (16 threads, before the last two points above and
before the last loops over all particles were taken off the single thread): 50 pieces of honey,
49 of them moving, on 10 threads ran at 37 % of real time, about 40 ms a step. That is three
times what the same step should take if ten threads were worth eight cores, and why is not known
yet; `/goolook info` and `/goolook threads` are there to find out.

An error inside the mod's client code does not take the game down: the goo is dropped, the reason
is written to the log, and after three errors in one world the mod stays quiet until the world is
left.

## Building

CI (`.github/workflows/build.yml`) does everything on every push and uploads the finished jar as
the `physicsbruhh-jar` artifact:

1. builds and tests the Rust core on all four platforms (on Linux also with a fixed number of
   threads, and a benchmark that must give bit-identical results for 1, 2 and 4 threads),
2. checks that the Java and Rust simulations agree,
3. builds the mod against NeoForge,
4. boots a dedicated server and runs real piston contraptions, placement, falls, dispensers,
   right clicks and `/goo clear` against the hooks, and lava: a block set down in the open has to
   let go, one that is shut in must not, three in a trench have to follow one another, and what a
   client reports (a creature in the lava, a piece that has crept on, a hollow that is full) has
   to be acted on,
5. opens the world in a real client (software rendering) six times: the default graphics backend,
   "improved transparency" on, the OpenGL backend, clear goo as a surface instead of a liquid, the
   shader-less fallback, and the hand-over to shader packs. Each run drives pistons against honey
   and slime in both looks, checks
   that the slime ends up stretched between the retracted sticky pistons, removes one piece while
   others move, stands a pig in the slime, walks the player into honey and drops them onto slime,
   lets dispensers pour honey bottles and shoot slime balls, fills a bottle from the puddle, pours
   it out again and throws a slime ball, sneaks and turns the wheel on a block of honey, places
   it and compares it with thin and usual honey and with thin and thick slime, puts slime and
   honey blocks down by hand the way a player builds (in the open, at the feet, against a wall,
   in a pit, next to and on top of other goo) and checks that each stays in one piece, also when
   the block is made to linger in the client's world after its goo has arrived, opens a wall in
   front of lava in two places and checks that the lava lets go, is drawn, burns the pig it comes
   down on and becomes a block again in the pit it runs into. It also checks a splash in a pool
   across a section boundary and a continuous water source, then saves screenshots (artifact `clienttest`; a commit message containing `[shots]` also prints them
   into the log as text).

A second workflow, "Shader packs" (`.github/workflows/shaderpacks.yml`), is run by hand from the
Actions page or by pushing to a branch whose name starts with `iris`. It downloads Sodium, Iris
and shader packs from Modrinth and runs the same client test with them on OpenGL: Sodium alone,
Iris with the pack off, each pack, and one pack with everything handed over. For Iris it tries the
Sodium versions Iris may accept, first on the NeoForge the mod is built for and then on the older
one named in the workflow, where it also runs the server test and checks that the mod compiles to
the very same class files. It reports and never fails: whether those mods exist for the game
version, and start, is not in this repository's hands. (In a development environment the game
checks every draw strictly; Iris with a pack on does not pass that check and runs its own
development game with it switched off, so the runs with a pack switch it off too.)

Locally: JDK 25 and a Rust toolchain, then `./gradlew build`. The jar lands in `build/libs/`.
Without Rust the build still works; that jar only has the Java simulation.

Looking at the simulation without the game:

```
cd native
cargo test --release
cargo run --release --example bench                            # step time, where it goes, threads
cargo run --release --example viz -- game_pull_slime out.ppm   # honey, slime, slime_push, honey_push, pull, pull_slime, game_pull, game_pull_slime
cargo run --release --example dump -- particles.bin            # a scene with a band, a puddle, a stream and lumps, as particles
cargo run --release --example gas_preview -- close 4 fire      # pictures of the gas solver without the game: close, closecamp, fires, room, blast, runner; add "night"
cargo run --release --example gas_pressure -- camp 4           # how far off the pressure solve is, for ways of solving it and guesses to start from: camp, fire, room, blast
```

## Limits

- Lava that has let go of its block is simulated separately on every client, like goo: two
  players see slightly different tongues of the same lava, and the server only knows what the
  clients tell it. A creature is burnt when some client near it sees it standing in the lava; with
  no player near, nothing is simulated and nothing burns. The server takes a client's word for
  this (within limits: the creature has to be near that player and near a piece of lava).
  A piece is a block's worth of lava and never more, it is gone two minutes after it came out
  (it does not turn to stone), and it only becomes a block again where it fills a whole block of
  a hollow, so most of a lake that is drained this way is lost. A lake is not drained evenly: the
  blocks next to the hole go first and leave a pit with walls of lava. Lava that was already
  flowing when a player came near stays the game's block-by-block lava, so both kinds can be seen
  side by side, and it does not react to the other kind. The glow on the surroundings is drawn,
  not real light: it shows on the screen, it does not keep monsters from spawning, and it passes
  through walls thinner than its reach (three and a half blocks). The lava's own material numbers
  were set by eye against one video of the look that was asked for, not measured against real
  lava. What is built on lava flowing for ever out of one block stops working near players: a
  cobblestone generator, a lava-fall made with a bucket, lava poured as a moat (the rule
  `physicsbruhh:physical_lava` switches it all back). A bucket cannot take a piece of lava up
  again. Its shaders have been run on the software renderers of the build machines and in a
  browser's WebGL only.
- Lava that stands is still the game's lava: what the mod adds is how its surface is drawn and how that
  surface moves. The waves and the bubbles are worked out on each client and are only something to
  look at: they do not push, burn or carry anything, and two players see different bubbles in the
  same lake. The waves exist in a square of 64 blocks around the player; lava further away is drawn
  at rest. Where several storeys of lava lie above one another inside that square, only the one
  nearest the player's height has waves. A lava-fall is still a column a block wide. Lava that
  disappears from a block is gone at once, not drawn sinking away. The lava has been run on the
  software renderers of the build machines (Vulkan and OpenGL) and, its shaders alone, in a
  browser's WebGL; on a real graphics card nobody has run it yet, so there is no number here for
  what it costs there.
- Smoke and fire exist in a box around each player and nowhere else: a fire further away than
  that is drawn the vanilla way, and a column of smoke ends at the top of the box. The box is 24
  blocks wide unless `/gaslook range` says otherwise, 96 at most (an explosion is then gas up to
  48 blocks away; the server tells clients of explosions within 96). What stops it going further
  is the graphics card's memory: 96 blocks wide at 4 cells to the block is 38 million cells, about
  0.9 GB. The game's tests run a box 48 blocks wide on a software renderer (one fire in it: a
  tenth to a fifth of the box is computed); nothing wider than 24 blocks has been run on a real
  graphics card, and 64 and 96 not at all. Up to 32 burning creatures and explosions feed the gas
  at once. The gas is
  computed separately on every client and is only something to look at: it does not burn, choke
  or push anything, and two players see different curls of the same smoke.
- The gas solver's passes have been run on the software renderers of the build machines (Vulkan
  and OpenGL) and in a browser's WebGL, where they give the same numbers as the Rust solver to
  four digits. On a real graphics card they have been run by one player, on one NVIDIA card: at
  `medium` a step took 0.6 to 1.1 ms and the drawing 2 to 4 ms. The compute shaders
  (`/gaslook solver compute`) started on that card with Vulkan; how fast they are there has not
  been reported. With OpenGL they did not start there, because the driver calls itself 3.3 and
  the mod asked for 4.5; it now asks for the calls instead of the version, which no real card has
  confirmed yet. More is at stake with them than with the passes:
  they go round the game's graphics layer, and a mistake there that a software renderer forgives
  can take the game down on a real driver instead of being caught. That is why they are not the
  default. The model itself is the common one for real-time smoke (velocity and pressure on a coarse
  grid, smoke carried on a finer one): it is not a model of chemistry, of soot or of radiation.
- Torches get a thread of smoke but no flame of gas (a torch's flame is smaller than a cell), and
  the flat flames on a burning creature are still the game's.
- The gas is drawn after everything else in the world, at half the screen's size: behind stained
  glass or water it is drawn over them, and a thin post in front of a fire has a soft edge.

- Honey or slime that is still an ordinary block (placed by a command, or while the rule was off)
  only turns into goo when a piston can actually move it; if vanilla says the piston is blocked,
  nothing happens.
- The shape of the goo is simulated separately on every client, so two players see slightly
  different puddles. The server only knows roughly where each piece is (a marker that follows
  pistons), which is what mobs, items and fall damage go by.
- There is no fixed number of pieces of goo any more: room is made as they arrive. What stops it
  is memory, about half a megabyte a piece, so there is a ceiling of 1024 pieces
  (`-Dphysicsbruhh.goo.most=<n>` moves it, up to 8192); past it the oldest piece that lies still
  makes room for a new one. Blocks around the goo: 65 thousand boxes at most; pistons parts and
  creatures in it: 512. The Java simulation (used only where the Rust core cannot be loaded) holds
  64 pieces and only knows the blocks within 96 blocks of each other.
- Poured and thrown goo joins a piece of its kind lying within a block and a half of where it
  comes down; further away it starts a piece of its own.
- Goo drawn as a surface (the block textures, or `/goolook shader`) is handed to the game anew
  every frame and sorted by it, so a frame costs more the more goo is in view, whether it moves or
  lies still. Puddles out of view are left out, but a great deal of goo in front of the camera
  still costs frames. Clear goo drawn as a liquid does not have this cost: its particles go to the
  graphics card once, when they change.
- The server does not simulate goo, so where a stream or a thrown lump ends up is its estimate
  (a throw followed until it meets a block). Mobs and falls go by that estimate; what you see and
  wade through is the real thing on your client.
- Under a shader pack, goo that is handed to the pack is plain translucent geometry: no bending
  of what lies behind it, no amber deepening per pixel; how it is lit is the pack's doing. Clear
  goo drawn as a liquid over the pack's picture is the other way round: it looks as it does
  without a pack, and the pack's light, shadows and effects pass it by.
- The liquid look draws the goo after everything else in the world. Behind clear glass that is
  right: the frame and the streaks of the pane stay in front of the goo. Goo behind stained glass
  or water is drawn over them or hidden by them, depending on the graphics settings. It costs a
  few full-screen passes; `/goolook shader` is the cheaper way.
- Vanilla pistons move a block in a tenth of a second. Slime holds on and stays stretched between
  two sticky pistons as a band. Honey cannot follow that fast: it tears into strands, and what is
  left sags into a strand or a puddle between the pistons.
- A piece of goo is 1728 particles, and only pieces that are moving cost anything: slime comes to
  rest about three seconds after it was last disturbed, honey about seven. A moving piece takes
  roughly 3 ms of one core per step (measured on a slow server core, see above), 60 steps a
  second, so a big puddle that is still spreading needs several cores. A machine that cannot keep up shows the goo in slow motion
  rather than skipping steps (`/goolook info` shows the percentage); it then takes one step
  between two looks at the goo instead of making up for lost time with three, so that the slow
  motion is at least even.

## License

All rights reserved for the mod's own code. Build scripts derived from the NeoForge MDK are under
the MIT license, see `TEMPLATE_LICENSE.txt`. The mod ships no Mojang assets; it uses the game's own
honey and slime textures and sounds at run time.
