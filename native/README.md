# TraceAR native core (Android)

This directory vendors [TraceAR](https://github.com/Dimerry/TraceAR)'s portable
Rust tracking core and wraps it in a small JNI library. The web SDK's
worker/WASM layer is **not** used: the core is plain `std` Rust and compiles
directly for Android.

- Upstream: `Dimerry/TraceAR` tag `v0.4.6-photon.1` (maintained fork of
  `CagKebabi/TraceAR`, fork base `36e7694`, MIT). Pinned in
  `TRACEAR_VERSION`.
- `tracear-core/` is synced from that tag. Local algorithm patches live in the
  fork itself (see its `UPSTREAM.md`); this repository should not add new
  patches to the vendored crate.
- `src/lib.rs` is ours: JNI exports used by
  `arportrait/src/main/java/com/dimerry/artrack/TracearNative.java`.

## Layout

```text
native/
├── Cargo.toml              cdylib "libtracear.so"
├── src/lib.rs              JNI bridge (engine, compile, Y-plane process)
├── TRACEAR_VERSION         pinned Dimerry/TraceAR release tag
├── tracear-core/           vendored upstream crate (MIT, see LICENSE)
└── tests/.../TracearHostSmoke.java   desktop JNI smoke test
```

## Build

```bash
bash tools/build-tracear.sh                  # arm64-v8a
TRACEAR_ABIS="arm64-v8a armeabi-v7a" bash tools/build-tracear.sh
```

The script sources `tools/env.sh`, finds the NDK, sets the per-target linker
(`aarch64-linux-android24-clang` / `armv7a-linux-androideabi24-clang`), runs
Cargo, strips and copies to `arportrait/src/main/jniLibs/<abi>/libtracear.so`.
aarch64 builds add `-C target-feature=+neon`; `TRACEAR_CPU=cortex-a76` is an
optional local codegen experiment (not the default, to stay compatible with all
ARMv8 devices).

`arportrait/build.gradle.kts` also declares a `buildTracearNative` task wired to
`preBuild`: a normal Gradle build produces the `.so` if the Rust sources or
script changed, and skips it otherwise. A host C toolchain is still needed by
Cargo for build-script linking; this machine falls back to `~/opt/gcc12/bin`.

## Test

```bash
bash tools/test-tracear-host.sh    # desktop: compile + synthetic detection + tracking
(cd native && cargo test --release)            # JNI helpers
(cd native/tracear-core && cargo test --release)  # core suite (66 tests incl. fork scheduling/duplicate tests)
```

Photon Camera 的扫描界面没有独立的自检页；改内核后跑上面的桌面测试，
再在相机扫描模式里用真实照片验证 `TracearScanner: build done: N/N markers`
和 `PhotonScanMode` 的命中日志。

## JNI surface

`TracearNative` is intentionally thin and mirrors TraceAR's WASM engine API:

| method | purpose |
| --- | --- |
| `nativeCreate/Destroy` | engine lifetime |
| `nativeAddMarker(bytes, physWidth)` | add one `.tracear` blob |
| `nativeAddPack(bytes, widths)` | add a multi-marker pack |
| `nativeCompileArgb(argb, w, h)` | marker compiler (`.tracear` v2) |
| `nativeMarkerSize(handle, idx)` | marker pixel dimensions |
| `nativeSetMaxTracked/MaxPerFrame` | scheduling (Android: maxTracked=5, adaptive maxPerFrame 1..8) |
| `nativeProcessY(...)` | one camera frame from a Java `byte[]` Y plane (tests/fallback) |
| `nativeProcessYBuffer(...)` | zero-copy direct `ByteBuffer` Y plane, rotates/grayscales in one pass |
| `...ProcessY*(..., roiX, roiY, roiW, roiH, ...)` | optional normalized ROI, cropped from the rotated preview frame |
| `nativeReset` | drop tracking/filter state |

`nativeProcessYBuffer` takes the direct Y plane with its row stride, a
clockwise display rotation (`0/90/180/270`), and output dimensions. Rotation
and area-resize happen in Rust, so the Java side does not need an OpenCV Mat
or a Java `byte[]` copy for the camera path. Photon Camera 的预览 YUV 帧要在
Camera2 回调返回前结束租约，所以 `ScanEngine` 先把它拷成紧凑 `byte[]`，
再用 `nativeProcessY` 交给 Rust；旋转/缩放仍由 Rust 一遍完成，输出长边封顶 640。

### ROI digital zoom

`nativeProcessY` / `nativeProcessYBuffer` take an optional normalized ROI
(`x, y, width, height` of the rotated full analysis frame; width <= 0 disables
it). The bridge rotates the preview frame at full resolution, crops the ROI
there and area-resizes it to the ROI's share of the 640-px process long side,
then calls `Session::process_roi`. Homographies, pose, focal ratio and
intrinsics stay in full-frame coordinates, so the Java overlay code needs no
changes. The follow state machine lives in Java (`RoiFollow` / `RoiMath`) and
runs on the scan thread; it is enabled from AR settings (`roi_follow`).
The returned buffer is `37` doubles per loaded marker:

```text
[status, h00..h22, nGood, nTotal, quality, poseValid,
 qx,qy,qz,qw, tx,ty,tz, vx,vy,vz, wx,wy,wz, posLag, rotLag,
 rqx,rqy,rqz,rqw, rtx,rty,rtz, focalRatio]
```

Homographies map marker level-0 px → output-frame px. `TracearScanner` parses
the pose fields into a `ScanResult`; `TracearPose` then uses the filtered 6DoF
pose + SE(3) velocity to predict the display-time pose and project the marker
plane. The old homography smoothing / gyro chain no longer exists.

## Keeping tracear-core in sync

The core is a vendored copy of `Dimerry/TraceAR` at the tag in
`TRACEAR_VERSION`. Algorithm changes (detection scheduling, mutual exclusion,
filtering) are made in the fork, not here:

1. Land the change in `Dimerry/TraceAR`, run `cargo test`, tag a release.
2. Copy `core/tracear-core` from that tag over `native/tracear-core/`.
3. Update `TRACEAR_VERSION`, rebuild the Android library and commit.

The current tag already contains the priority-scheduling fix
(`DetectSchedule::priority_attempts`, `Pipeline::priority_cursor`), so no
local patch remains in the vendored crate.

After changing anything under `tracear-core/`, rebuild the Android library:
`bash tools/build-tracear.sh` (the Gradle `buildTracearNative` task does it
automatically when a Rust toolchain is present).
