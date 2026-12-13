# Modifications

This repository is an unofficial fork of
[Photon Camera](https://github.com/bjzhou/PhotonCamera), maintained by
Dimerry. The upstream project is Copyright 2025-2026 Hinnka and Photon
Camera contributors and is licensed under Apache-2.0 (see `LICENSE`).
This file summarizes the fork's changes as required by Apache-2.0 §4(b).
The complete diff is in the git history (`git log upstream/main..main`).

## AR cloud album

- Connects to a self-hosted [ar-portrait](https://github.com/Dimerry/ar-portrait)
  server: cloud album, family sharing, trash, upload/sync and print queue.
- Target library sync from the server, including server-compiled TraceAR
  markers and local caching.
- AR gallery, print and video playback screens.

## Scanning and AR overlay

- `arportrait/` module (MIT, see `arportrait/LICENSE-AR-PORTRAIT`) with the
  TraceAR native core and JNI bridge.
- Multi-target video overlay with target slots, hold/recycle and handoff
  between views.
- Adaptive detection budget and scan-mode diagnostics.
- Hardware-intrinsic focal pinning and zoom following.
- Optional ROI digital-zoom auto-follow for small/far targets (`RoiFollow`
  state machine, JNI crops at preview resolution), toggled in AR settings.
- Dedicated scan UI and AR settings.

## Camera, UI and packaging

- Dedicated application id `com.dimerry.photoncamera`.
- Rebranded as 光子相机 AR版 / Photon Camera AR, with AR-specific navigation,
  settings, gallery and scan screens.
- Gradle task that builds the TraceAR Android library from `native/`.
- Release signing is provided by CI secrets; local keystores are not tracked.

## Removed or replaced

- Third-party crash-reporting hooks (Bugly) were removed.
- Upstream components that are not needed by the AR album flow were removed
  or replaced as recorded in the git history.

## Third-party components

Third-party code keeps its own license. In particular:

- TraceAR core: MIT, Copyright Ahmet Güleş, vendored at
  `native/tracear-core/` (see its `LICENSE`). This fork tracks
  [Dimerry/TraceAR](https://github.com/Dimerry/TraceAR).
- Other libraries, models, fonts, LUTs and assets follow the notices in the
  repository.
