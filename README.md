# Water Wakes

A fluid-simulation fidget app for Android. Swipe with one or more fingers to push the water and drop dye;
the GPU solves the Navier–Stokes equations in real time (WebGL2).

- Multi-touch: every finger makes its own wake, in rainbow, per-finger or single colours
- Tilt to pour: dye is heavier than the water and sinks toward the ground as you tilt the phone
- Shake to clear, haptic ticks while swirling
- Brush modes: wake + dye, dye only (ink pen), wake only (invisible push); stylus pressure sets the size
- Presets: Water wakes, Ink, Smoke, Calm pond, Chaos, Lava lamp
- Fountain: an emitter with shapes (point, ring, disc, bar), rhythms (sine, strobe, heartbeat, custom equation)
  and auto-moving source and aim
- Obstacles: Voronoi cells or Delaunay triangles that the fluid flows around
- Photo as dye: take a photo or pick one from the gallery and smudge it with your fingers
- Focus mode: hide every control; two-finger double-tap or Back brings them back
- Music: phone audio or microphone drives the fountain, swirl, speed, jitter, colours and more; equations can use bass, mid, high, beat
- Fountain paths: 12 ready-made loops (oval, infinity, lines, heart, spiral...) for the source and the aim, sized to the screen, with easing, or your own equations
- Note splashes: every note paints a stroke; in 2sc they can travel from screen to screen, or split by pitch
- My presets: save the current settings under a name and load them later
- Save a picture to Pictures › Water Wakes
- Second screen (2sc app only): show the fluid on a tablet (iPad included) and use the phone as its touchpad
- Settings are remembered

## Second screen (Water Wakes 2sc)

Fluid-Fidget-2sc.apk is a separate app that installs next to the one-screen version. Tap the screen button, then scan the QR code with the tablet (or type the address into its browser). The phone serves the
page itself, so nothing is installed on the tablet and no internet is needed: both devices only have to be on the same
Wi-Fi, or the tablet can join the phone's hotspot. The tablet runs the simulation; the phone sends finger positions,
tilt, music levels and settings. It needs WebGL2 (iPadOS 15 or newer). Anyone on the same network can open the address
while it is on.

Up to 20 screens (tablets, PCs, TVs with a WebGL2 browser) can connect at once. Each runs its own simulation, so they
follow the same swipes but the swirls differ a little. The list in the panel shows every screen and its frame rate; the
selected one sets the touchpad's shape and is the one that "Save picture" saves. On an iPad, "Add to Home Screen" removes
Safari's bars and the full-screen X.

## Build

Every push to `main` makes GitHub Actions build two APKs and publish them under **Releases**:

- `Fluid-Fidget.apk`: Water Wakes, one screen
- `Fluid-Fidget-2sc.apk`: Water Wakes 2sc, with the second screen

## Credits

Obstacle patterns use [d3-delaunay](https://github.com/d3/d3-delaunay) (ISC), see `app/src/main/assets/d3-delaunay-LICENSE.txt`.
QR codes use [qrcode-generator](https://github.com/kazuhikoarase/qrcode-generator) by Kazuhiko Arase (MIT).
