# Changelog

## 0.9.1 - 2026-12-30

### Fixed
- **Every `/sbv spawn <type>` (and vehicle items placed from the hand) failed with an NPE** - 21 of 21 types. Root cause:
  `Vehicle` created its `VehiclePartState` in a FIELD INITIALIZER (`Vehicle.java:80`), which runs before the
  constructor body assigns `Vehicle.plugin` (`Vehicle.java:103`); `VehiclePartState` copied `v.plugin` (null) and
  `rigBound` (`VehiclePartState.java:143`) dereferenced it. It now reads the plugin from the vehicle when used.
  Found by joining a real `ServerPlayer` to a test server and running every `/sbv` subcommand as a player; the console
  never showed it because console spawns need coordinates and nobody had spawned anything.
- The Maven/Gradle build pointed at a Firearms 0.38.0 jar that no longer exists; it now defaults to 0.45.0.

### Added
- Every command runs inside a guard: an unexpected exception is logged with its stack trace and the sender gets
  `SuperbVehicles error: <class>: <message> (see console)` instead of "Unhandled exception executing ...".
- Unknown vehicle ids list the ids that exist. `/sbv selftest` spawns and removes every type and reports each.
- Start-up steps that are not needed for commands (pack host, Firearms hook, network, pack build, saved vehicles) can
  no longer take the plugin down: failure is logged and `/sbv` stays registered.
- **PackCombiner pipeline**: with PackCombiner installed the pack zip is registered as source `superbvehicles`
  (priority 400) and the shader HUD base zip as `superbvehicles-hud` (410); own player pushes and the extra `self` port
  are skipped (`pack.host.defer-to-packcombiner`, default true; per send, so it falls back when PackCombiner stops);
  the combined pack's load result drives the shader HUD choice. Not client-verified.

## 0.9.0 - 2026-12-06

Not verified on a real client yet: everything visual below (holes, cracked glass, swinging doors, flying debris,
sparks, smoke) was checked headless only - unit tests on the maths, a boot test next to Firearms 0.38.0.

### Added
- **Firearms ballistic bridge** (`damage/SBVBallisticDamageBridge`). Firearms 0.38+ fires
  `FirearmsVehicleHitEvent` before it damages a vehicle; with Firearms installed this plugin takes the hit over
  and cancels the event. Firearms stops its ray at the hull `Interaction` (an axis-aligned box as wide as the hull
  is long), so the event point is on that box, not on the car: the shot is re-cast from before the point against the
  oriented boxes of every PANEL of the model - one box per bone from its own cubes (`Rig.Panel`), carried through
  the live bone matrices - and the nearest face is where the bullet struck. Then, by what it struck:
  - **Bullet holes.** A pooled `ItemDisplay` decal (generated hole texture on a flat quad, `damage.decals`) stored
    in the frame of the bone that draws the panel (hit point and surface normal through the inverse of the bone's
    live matrix) and re-placed every tick at `boneMatrix * local`, 3 mm along the normal against z-fighting. Holes
    ride the car, tilt over bumps, swing with an opened door and fly off with a torn-off one. Oldest reused.
  - **Windows.** Bones `windshield` / `windscreen`, `window_*`, `rear_window`, `glass_*` (new role WINDOW, a part of
    their own) have `damage.windows.health`. The first hit cracks the pane: its part swaps to a generated
    cracked-glass variant of its model (the atlas with cracks drawn across it, written at pack build). At zero it
    shatters: hidden, glass particles, glass sound, and its box no longer catches bullets - the re-cast ray goes on
    into the cabin and hurts a rider in its path. Intact or cracked, a pane passes `pass-through` (50 %) of the damage.
  - **Tyres.** A hit on a `wheel_*` bone punctures the nearest rigid-body contact point: that corner rides
    `ride-drop` lower and the body leans onto it, the heading pulls toward the flat (`steer-pull` deg/s, rear flats
    half), grip drops (`grip-loss`), the rim throws sparks and grinds while rolling.
  - **Engine.** Hits on the `hood`, an `engine`/`motor` bone or the front third of the hull fill an engine damage
    gauge: smoke from the hood (heavier above half, flames near full), the hood sits crooked, peak torque falls to
    `min-torque`. Repair kits and `/sbv repair` clear all of it.
  - The hull then takes the round through the normal armour model (`DamageModel`, zone armour vs. penetration =
    Firearms `ap` x `ap-penetration-scale`), so a 7.62 (ap 3) bounces off a LAV-150's front (45) but not its side (30).
  - Without Firearms nothing changes: the bridge class is only loaded when the plugin is found (`paper-plugin.yml`
    lists Firearms as an optional `load: BEFORE` dependency - the paper-plugin form of `softdepend`). The event class
    is compiled against the Firearms jar and never copied (a copy would be a different class and never fire).
- **Hinged doors, hood, trunk.** Bones `door_*`, `hood`/`bonnet`, `trunk`/`boot`/`tailgate` get an `Interaction`
  click box each, kept on the part every tick. Right-click: CLOSED -> OPENING -> OPEN -> CLOSING -> CLOSED about the
  bone pivot - doors on the vertical axis `doors.open-angle` (65) outward, lids on the lateral axis `lid-angle` (45)
  up, eased (smoothstep) over `swing-ticks` (10); a click mid-swing turns the swing around where it is. The outward
  sign follows from where the panel lies relative to its pivot, so a rear-hinged door opens outward too. Doors are
  not persisted: a restored vehicle starts with everything closed and whole.
- **Break-off.** Above `doors.break-off.min-speed` (8 blocks/s) an open part is swept every tick: nine sample points
  from the hinge to the outer edge at three heights, through the live bone matrix, against the collision boxes of
  the blocks around them (`Block#getCollisionShape` via `WorldVoxels`) and the hulls of other vehicles. On contact
  the part snaps off: its displays become free debris with the vehicle's motion plus an outward and upward kick and
  a tumble, fall under gravity, bounce twice on the ground (anvil clang, sparks), lie still and after
  `debris-seconds` vanish - or drop as a salvage item that looks like the part (`drop-item`). The holes in the door
  go with it. The slot is BROKEN_OFF (an open doorway, no click box) until a repair. Metallic wrench sound and
  sparks at the tear.
- The wheeled placeholder model has a `windshield` bone, and with two seats or over 1000 kg `door_l` / `door_r`
  with `window_fl` / `window_fr` and a `hood`, as a template for the names. The shipped `truck`, `sodayo`,
  `sodayo_mg`, `lav150` and `wheelchair` placeholders were regenerated with them (the wheelchair only gets the
  windshield bone).
- `vehicles/<id>.yml` `sounds:` keys `door-open`, `door-close`, `lid-open`, `lid-close`, `part-break`, `tyre-burst`.
- Config `doors.*`, `damage.firearms.*`, `damage.decals.*`, `damage.windows.*`, `damage.tyres.*`, `damage.engine.*`.

### Verified (spec 2.2, climbing and collisions - unchanged code, read and tested)
- Slabs, stairs, snow, trapdoors and any ledge up to `free-step` (0.55) are rolled over at speed with no speed
  loss; the nose lifts while the front wheels climb and the body rolls when one side is on a slab (the chassis plane
  is the plane through the contact points: `slabIsRolledOverWithoutLosingSpeed`, `aSlabUnderTheLeftWheelsRollsTheBody`,
  the 306-run `SlopeClimbTest` ramps).
- A full block (up to `step-height`) needs kinetic energy (`full-block-climb-threshold` of m g h) or drive force
  (`full-block-climb-traction` of the weight), costs at least m g h of speed and pitches the body up sharply
  (`fullBlockIsClimbedAtSpeedAndCostsSpeed`, `fullBlockIsRefusedWithoutSpeedOrTorque`,
  `fullBlockIsClimbedFromStandstillWithEnoughTorque`).
- Anything taller, or a ledge under a ceiling too low for the lifted body, is a hard collision with a rebound and a
  yaw kick, and crash damage by the speed taken away (`wallIsAHardCollisionWithReboundAndYawKick`,
  `ledgeUnderALowCeilingIsNotClimbed`). No gaps found; nothing in the physics was rewritten.

### Tests
- 123 tests (22 new): decal local-frame round trip and rigid motion with the door, hinge signs (left / right / rear-
  hinged doors, hood, trunk), sweep points and their rotation about the hinge, the door state machine, tyre / engine
  bookkeeping, the rigid body with a flat tyre (sag, lean, pull, longer braking), panels and cracked variants in the
  pack output, the decal art.

## 0.8.2 - 2026-11-24

- The shader HUD pack is sent with the most complete sibling text shader (Intercom, SCP079, IdCards, Radio) so their
  HUDs keep working when the vehicle pack ends up on top (`pack/HudAdopt`, `hud.shader.adopt-*`). See README.

## 0.8.1 - 2026-11-18

Not verified on a real client yet.

### Fixed
- **Stuck on slab ramps, stairs and other slanted builds.** The body was tested against the blocks as a flat box, so
  the second and third step of a ramp counted as a wall before the front wheels had lifted the nose, and a long
  vehicle could hang on the crest. A block now counts as an obstacle only by how far it rises above the step in front
  of it: a ramp of slabs or stairs is a row of small steps however high it goes, a wall is still a wall.
- **Ramps were as hard as real 50% grades.** A slab per block is a 27 degree slope; at full weight most vehicles could
  not climb it at all. Going up anything but a full-block ledge now works against 30% of the slope force
  (`uphill-gravity` per vehicle; 1.0 = real). Downhill is unchanged. Full blocks are still the hard ones: they need
  speed or a strong engine and cost speed.
- A vehicle that is already inside a block (one was placed into it) can always drive out.
- The body can no longer be turned onto its side in the air.

### Added
- **Contact points in the model.** Bones (with a small marker cube or just a pivot) or locators named `vertex_*` or
  `contact_*` are where the vehicle touches the ground: one in each corner, optionally two more in the middle. They
  are not drawn. Without them the wheel bones are used as before. The hitbox comes from `hitbox_*` bones as before.

### Tests
- 306 combinations of heading (every 7.5 degrees), entry speed, ramp pitch and vehicle (car, 8-block truck) must all
  reach the top; weaving up a ramp; stairs; crawling at 30% throttle.

## 0.8.0 - 2026-11-18

Not verified on a real client yet: how the new driving looks and feels, the exit positions, the prompts.

### Added
- **Rigid-body ground model** for cars, trucks and tanks (`physics.ground-model: rigid`, the default; `classic` brings
  the 0.7 controller back, also per vehicle with `physics.ground-model`). Wheel force from a torque curve, limited by
  the grip of the block under the wheels; air drag, rolling resistance; gravity along the slope, so vehicles gain
  speed downhill and lose it uphill; spring-and-damper suspension on four or six contact points; the body's pitch and
  roll come from the plane through those points.
- **Step classes from real block shapes.** Up to `free-step` (0.55: slabs, stairs, snow, trapdoors) the wheels roll
  up without losing speed. A full block (up to `step-height`) is climbed only with enough speed
  (`full-block-climb-threshold`) or drive force (`full-block-climb-traction`), and costs speed. Anything taller, or a
  ledge under a ceiling too low for the lifted body, is a hard hit with a rebound and a spin.
- **Surfaces.** Ice, sand, gravel, mud, snow and dirt change grip and rolling resistance (`physics.surfaces`).
- **Sleep.** Empty vehicles at rest are not ticked at all. They wake when entered, clicked, damaged, rammed, or when
  the ground under them changes. `/sbv debug perf` shows awake / asleep and why each awake vehicle is awake.
- **One bundle per tick.** All movement and part updates of vehicle entities reach a client as one bundle packet.
  Part interpolation is 2 ticks by default (`network.interpolation-ticks`, `network.teleport-ticks`).
- **Safe exit.** Getting out puts the rider on the first safe place: own-side door, other door, rear, roof, above.
  Safe = room for a standing player, floor or water within 3 blocks, no lava / fire / magma / cactus / berry bush
  (`seats.dismount`).
- Action-bar prompts: "Right-click to enter" when looking at a vehicle, "Sneak to exit" when seated (`seats.prompts`).

### Changed
- Gravity for ground vehicles on the rigid model is 9.81 blocks/s^2 (vehicle YAML `physics.gravity`), not 32.
- Without `drag-area` in a vehicle file, drag is solved so that top speed is still `max-speed`.
- `render.interpolation-ticks` / `render.teleport-ticks` are replaced by the `network.` keys.
- A vehicle with a looping idle animation holds its last frame while asleep (`physics.sleep.keep-animations: true`
  keeps it awake instead).

### Fixed
- `/sbv debug physics` subscriptions were kept after the player left.

## 0.7.0 - 2026-11-15

### Fixed
- **The shader HUD broke every server pack on 26.3 clients.** Its text shader used `gl_VertexID`, which Minecraft 26.3
  (SPIR-V) rejects. One failing core shader makes the client drop ALL server packs, so CCTV's camera looks / HUD and
  Lighting's coloured light disappeared with it (SuperbVehicles then re-sent only its own models). Now
  `gl_VertexIndex`; checked with glslang and on a real 26.3 client together with CCTV and Lighting.
- **Vehicles stuck at slabs and blocks.** The step height was multiplied by the model scale (0.6 at scale 0.6 was
  0.36 blocks, lower than a slab), and servers still had 0.1.0 vehicle files with 0.6-0.7. Step heights are now in
  world blocks and never below `physics.min-step-height` (1.05): every car and tank drives up slabs and full blocks by
  just driving at them, from any angle and speed (unit sweep of every ground type, plus real Paper blocks).
- The same-port pack host answered 404 to downloads meant for other plugins on the same port; it now passes them on
  (CCTV 0.7 and Lighting 0.2 serve their packs on the Minecraft port the same way).

### Added
- Chase view zoom: the mouse wheel moves the camera closer / further (`camera.zoom-step`, `min-zoom`, `max-zoom`);
  `/sbv camera zoom <percent>` too. While the chase view is on, the held hotbar slot is pinned to `camera.scroll-slot`
  (7) so the wheel can be read; number keys 1-5 still pick weapons.
- With the CCTV plugin installed, the HUD text shader carries CCTV's hooks and include files (`hud.merge-cctv`), so
  both plugins' shaders work whichever pack ends up on top.
- `/sbv debug drive <seconds> [throttle]`: every empty vehicle drives straight ahead (console testing).

## 0.6.0 - 2026-11-15

### Added
- **Third-person chase view for helicopter pilots.** The pilot's seat moves behind and above the helicopter along
  their view direction (like F5 with the aircraft centred), pulled in front of walls. Others see a mannequin with the
  pilot's skin, name and equipment in the cockpit; the pilot's own body is hidden (short self-refreshing
  invisibility, equipment sent empty to other players; the tab list is untouched). Riders in the chase view take no
  suffocation, fire or contact damage at the camera spot. `/sbv camera [chase|cockpit]` per player (saved),
  `camera:` in config.yml (default view, distance, height, classes, seats, stand-in).
- **Simple helicopter flight model (new default).** W/S fly forward / back, A/D strafe, the helicopter turns to face
  where you look, Space climbs, Shift descends; no keys brakes to a hover and holds altitude. Speed builds up over
  `accel-time` and bleeds off over `brake-time`; the body lean is only visual. Ctrl fires, right-click pops flares,
  F toggles the engine (`controls.helicopter-simple`). The 0.2 model stays available with
  `physics.flight-model: realistic`.
- Pilots see a short controls line when they take the pilot seat.

### Fixed
- Chat messages showed vehicle names with raw MiniMessage tags ("<gold>AH-6 ...").

### Changed
- Simple-model pilots: a Shift held from the air no longer dismounts at touchdown (press it again to get out);
  bailing out is Space + Shift held for `seats.bail-hold-seconds` (1 s) instead of a double-tapped Shift.
- `/sbv seat <n>` also enters the vehicle you are looking at (before, only while already seated).
- Driver weapon keys that are one-shot presses (right-click, Q, F, left-click) now also reach the driver's weapons.

## 0.5.0 - 2026-11-14

### Fixed
- **Crashing did not damage vehicles.** The impact was measured as the distance missed in one sub-step of a tick, so a
  25 blocks/s wall hit read as 0-8 blocks/s and rarely passed the 6 blocks/s crash threshold. The impact is now the
  speed the collision actually takes away, for every class (cars, tanks, boats, helicopters, planes). Hard hits damage
  the vehicle (`physics.crash.vehicle-damage` per block/s) and its riders.

### Added
- Curb strikes: a step higher than `free-step` (0.55, so slabs and paths stay free) taken faster than `curb-speed`
  (8 blocks/s) damages the vehicle and slows it. Creeping onto a full block is still free.
- Ramming: mobs, players and other vehicles in the way are damaged and knocked back by the closing speed (heavier
  vehicles hit harder); the rammer takes part of the damage and loses speed. Vehicle-on-vehicle hits share momentum.
  `physics.ram.enabled`, `min-speed`, `self-damage`, `physics.crash.ram-damage`.

## 0.4.0 - 2026-11-14

### Fixed
- **Vehicles got stuck at slabs and small blocks.** The ride height came from the average of four corner probes; half
  on a slab, that average lowered the flat collision box into the slab and from inside a block the collider refused to
  move. Ground contact now comes from the collider itself: the box rests on the highest block under it, is snapped down
  steps so it stays on the ground, and the corners only tilt the visible body. The collision skin no longer sits on the
  bottom face (vehicles rested 2 cm into the floor).
- Steps are eased visually (body and riders) instead of snapping up a slab in one tick.

### Changed
- Default `step-height` 1.05 for cars and trucks (slabs, paths, stairs and full blocks), 1.1 for tracked vehicles.
- Boats: new model. They run up slabs and shores (`step-height`), slow down hard on land (`land-friction`), get
  `land-grace` seconds (3) of engine push toward the water (`land-push`), then they are stranded. Driver messages when
  running aground and when stranded.
- Seats: `offset` is now in blocks [right, up, forward]. New `/sbv seatoffset <type> <seat> <r> <u> <f> | add | reset`
  sets it live for every vehicle of the type and saves it to the YAML.

### Tests
- 48 tests: slab strip at three angles, a slab road 4 blocks up and down, full blocks, carpet and path blocks, a
  two-block wall, parking half on a slab; boats in open water, beaching and stranding, reversing back into the water.

## 0.3.0 - 2026-11-14

### Fixed
- **Models were drawn scrambled**: the client turns an item display's item 180 degrees about Y before drawing it
  (verified in the 26.3 client); the renderer did not cancel it, so every part was drawn rotated half a turn about its
  own centre. Invisible on the symmetric placeholders, broken on real models. Each part's display now carries the
  inverse turn. A new end-to-end test checks every cube corner of an asymmetric model against Blockbench.
- Importer: faces with no texture are left out (were drawn with the first texture); tall textures are no longer turned
  into animations (a 256x512 atlas showed half its texture, flickering); textures that are not embedded are loaded from
  PNG files next to the .bbmodel; null objects count as locators.

### Changed
- The plugin no longer spins wheels, steers them or moves tracks: animate them in the model. Driving clips play at a
  speed-proportional rate (`animation-speed`). Un-animated wheel and track groups fold into the hull.
- Pack report: warning above 48 parts per vehicle, count of left-out textureless faces.

## 0.2.0 - 2026-11-13

### Fixed
- **Cars, trucks and tanks did not move.** The drive force was `engine-power / mass x 20` (a truck got 0.8 blocks/s^2)
  while rolling resistance was a fixed 1.2 blocks/s^2, so trucks, the LAV-150 and every tank could never leave zero
  and pickups barely crawled. New `WheeledVehicleController` with SI-style units (newtons, kilograms, blocks/s):
  engine force falling off toward max speed, service brake, handbrake, parking brake, rolling resistance and quadratic
  drag that never reverse the motion, lateral grip on the sideways component only, bicycle or differential steering,
  velocity rebuilt on the new heading.
- Resting contact with the floor counted as a collision: every horizontal move was blocked and vehicles only advanced
  through the step-up path (1-2 cm hover jitter). The collider now tests with a 2 cm skin, depenetrates hulls spawned
  slightly inside blocks, and ground vehicles collide with a yaw-aligned hull (the body lean is visual).
- **Helicopters were far too fast.** Vertical speed grew without limit (collective added to velocity every tick) and
  horizontal acceleration was ~30 blocks/s^2. New `HelicopterModel`: rotor-tilt thrust, quadratic drag that saturates
  at `max-speed`, auto-stabilise to hover, climb/descent targets, hard clamps for horizontal, climb, descent and yaw.
- Units audit: physics velocities are blocks/second everywhere (weapons, seats and HUD converted); one per-tick
  conversion point (`Units`).

### Added
- Shader HUD: speedometer, fuel bar/arc, warning and engine-off icons, aircraft VSI, artificial horizon and altimeter,
  rendered by modified 26.3 core text shaders from colour-encoded glyphs; three skins; separate resource pack; automatic
  text fallback; `/sbv hud shader|text|off`, `/sbv hud units kmh|mph`.
- `/sbv debug physics` per-tick toggle with a "why not moving" line; startup self-check; chunk-loading speed limit;
  NaN guard and 3x-overspeed freeze; parked vehicles sleep (about 0.001-0.004 ms per tick).
- Vehicle YAML keys: `engine-force`, `max-reverse-speed`, `rolling-resistance`, `drag-coefficient`, `brake-force`,
  `handbrake-force`, `parking-brake-force`, `lateral-grip`, `drift-grip`, `steer-falloff`, `max-yaw-rate`,
  `auto-start-engine`, `fuel.initial-fuel`, helicopter `climb-rate`/`descent-rate`/`max-tilt`/`hover-settle-time`/
  clamps, plane `engine-force`/clamps, `hud-skin`, `gauge`.
- Defaults retuned: cars 25-30 blocks/s, APCs and tanks 12-18, AH-6 28, Mi-28 32, A-10 55 (stall 18), boat 22.

### Compatibility
- Old 0.1.0 YAMLs still load: missing `engine-force` is derived from mass and max speed; per-tick config values
  (`physics.gravity: 0.08`, `max-speed-cap: 4`) are converted.

## 0.1.0 - 2026-11-12
- First release.
