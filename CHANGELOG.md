# Changelog

All notable changes to Pinpoint are documented here.

## 1.2.1

- Use your current location in a route: as a stop, or as either end of directions.
- The back gesture goes one step back on the map, out of directions, a selected stop, the Route tab or a pin, before it leaves the app.
- Fixed the back gesture also counting as a tap on the map, which dropped pins and stops at the edge of the screen.

## 1.2.0

A calmer look, and your real location on the map.

- New light and dark maps, painted on the phone from OpenFreeMap vector tiles. Fewer labels, no shop icons, and sharp at every zoom.
- A blue dot shows your real location. While mocking, it marks the last real one known, and the mock position is orange.
- Tap the location button again while mocking to jump between the mock and the real position.
- The panel folds down to what is running after a teleport, and controls share one capsule.
- Controls over the map are liquid glass: they blur and bend the map behind them on Android 13 and newer, blur it on Android 12, and stay solid before that.
- Neutral light and dark colors, sliding segment controls and softer shapes.
- On a half-open foldable, controls stay on the left page and clear of the hinge.

## 1.1.0

Adaptive foldable and tablet layout.

- Two-pane layout on unfolded foldables (including near-square screens) and tablets: Search, Library, Routines and Settings dock as a left rail while keeping the live map visible on the right.
- Proportional side-pane sizing (45% of screen width, clamped between 330 dp and 400 dp) so the map keeps over half the screen and 4-tab controls never clip.
- Floating map controls (Layers, Joystick, My Location) anchor at bottom-right for thumb reach on wide displays, and fold/unfold transitions keep state without activity flicker.
- Offline banner, attribution and snackbars align inside the visible right-hand map viewport.

## 1.0.0

First release.

- Teleport to any place by name, address, coordinates or map link, on a standard, dark, satellite or terrain map.
- Directions by car, public transport, foot or bike, travelled at realistic speeds with corners, waits and timetabled stops.
- Lingering inside real building outlines, from a pin or at the end of a route.
- Routines that chain places through the day, by hand or on a schedule, and commands for Tasker and adb.
- Hand-drawn routes that snap to roads, with loop and ping-pong playback and GPX import and export.
- A floating joystick with adjustable speed and direction lock.
- Favorites, saved routes, history and a Quick Settings tile.
