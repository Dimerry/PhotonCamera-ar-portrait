# Photon Camera AR

[English](./README_EN.md) | [简体中文](./README_CN.md) | [日本語](./README_JA.md)

Photon Camera AR is an Android fork of Photon Camera. It keeps the original
still-photography, LUT and computational-photography pipeline, and adds a
self-hostable AR album: print a photo as a target card, aim the camera at the
paper, and the matching video is overlaid on the print.

> Cloud features require an ar-portrait server. The app does not connect to any
> server by default.

## ✨ AR Album

### Target scanning and video overlay

- **Built into the camera**: the scan button in the camera top bar enters scan
  mode and reuses the current camera and preview YUV pipeline. No second camera
  session, and no separate scan activity.
- **TraceAR engine**: detection, tracking and 6DoF pose come from the vendored
  TraceAR Rust core (0.2.1, MIT) through JNI. Analysis frames only update the
  pose; the render loop projects it once per vsync, and the tracking box and
  video overlay share the same quad.
- **Stable overlay**: 640px-long-edge analysis frames; a 260 ms hold through
  short misses and a 2.5 s hidden-but-decoding window for the video reduce
  flicker and restart jumps.
- **Three tracking-box modes**: off / on / box only, under
  Settings → AR Album → Tracking Box.
- **Works offline**: the target library, compiled marker cache and overlay
  videos are stored on the device. Sync the target library first when targets
  are added or updated.
- **Lean pipeline**: the old OpenCV / ORB / optical-flow / QuadSmoother / gyro
  prediction chain is gone; filtering and projection live in the TraceAR core
  and `TracearPose`.

### Cloud album

- **Self-hosted server**: sign in to an ar-portrait server (API v1) to browse,
  upload, download, rename and delete items, and restore from the trash.
- **Video works**: upload or replace an AR video, see transcode status
  (processing / ready / failed), and play it.
- **Printing**: single-photo, sheet and ID-photo print previews, with print
  requests submitted to the server's print queue.
- **Family**: create a family group and share photos.
- **Target library sync**: download cloud photos and AR videos for offline
  scanning.
- **Security boundary**: the server URL and account are user-provided. The
  relaxed certificate check for self-signed LAN HTTPS applies only to the AR
  client's own requests; other HTTPS traffic in the process keeps normal
  verification.

## 🌟 Camera features

### 1. Advanced LUT support

- **Multi-format compatibility**: import and apply `.cube`, `.png`
  (Halfs / Fulls) and `.xmp` profile files.
- **Real-time preview**: high-performance shaders apply LUTs live with
  what-you-see-is-what-you-get preview.
- **Custom imports**: import your own LUT libraries to create a unique color
  signature.

### 2. Deep color recipes

A professional-grade color adjustment system with fine control across multiple
dimensions:

- **Basic adjustments**: exposure, contrast, highlights, shadows, saturation,
  temperature, tint.
- **Artistic effects**: color effects, vignette, grain, fade, bleach bypass.
- **Pro filters**: **HDF** (Highlight Diffusion Filter), dispersion, noise,
  low-pixel aesthetics.

### 3. Motion Photos

- **Multi-vendor adaptation**: an open-source Motion Photo implementation
  adapted for Xiaomi, Samsung, Pixel and other Android vendors.
- **Dynamic moments**: capture a short video clip alongside the still image.

### 4. High-speed burst

- **No frame limit**: high-speed burst with no cap on the number of frames.
- **LUT integration**: apply LUT filters in real time during a burst.

### 5. Multi-frame synthesis and super resolution

- **Quality enhancement**: multi-frame stacking improves image quality.
- **Noise reduction**: effective noise reduction while preserving natural
  detail, with ongoing refinements.

### 6. Large-aperture bokeh

- **AI-driven**: uses the local **Depth Anything V2** depth-estimation model.
- **Precise depth**: accurate depth sensing for natural background-blur
  transitions (ongoing refinements).
- **On-demand download**: the model is not bundled in the APK; the app prompts
  for a verified download when virtual aperture is first enabled.

### 7. Phantom Mode

- **Raw quality**: captures through the system camera while applying Photon
  Camera's LUT engine, bypassing the poor image quality and over-sharpening of
  typical third-party camera APIs.

### 8. AI color simulation

- **Smart stylization**: uses **Google Nano Banana 2** to analyze reference
  photos, restore original colors, extract color profiles and generate custom
  LUTs.

## 🛠️ Technology stack

- **UI**: Jetpack Compose
- **Camera**: Camera2 API (minSdk 30 / targetSdk 36)
- **Detection and pose**: TraceAR Rust core + JNI
- **AR album**: standalone `arportrait` library module (Kotlin / Java)
- **Build**: Gradle + CMake + NDK 29

## 🔧 Building

### Requirements

- JDK 17 or newer (CI uses 21)
- Android SDK 36, NDK 29, CMake
- Rust toolchain with the Android target:

  ```bash
  rustup target add aarch64-linux-android
  ```

- A host C toolchain (`cc` / `gcc`), required by Cargo for build scripts

`tools/env.sh` points at `$HOME/android-toolchain` by default. Adjust the script
or export `ANDROID_TOOLCHAIN` / `ANDROID_HOME` if your toolchain lives elsewhere.

### Debug build

```bash
source tools/env.sh
./gradlew assembleDefaultDebug
```

Gradle's `:arportrait:buildTracearNative` task builds the TraceAR `.so` on demand
during `preBuild` and writes it to
`arportrait/src/main/jniLibs/arm64-v8a/libtracear.so` (not committed).

### Release build

```bash
./gradlew assembleDefaultRelease
```

Signing is configured through `RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`,
`RELEASE_KEY_ALIAS` and `RELEASE_KEY_PASSWORD`; see
`.github/workflows/android-build.yml` for the CI example.

### Tests

```bash
bash tools/test-tracear-host.sh
(cd native/tracear-core && cargo test --release)
```

The first command runs synthetic frames on the desktop (marker compilation,
detection and tracking); the second runs the vendored upstream core suite.
After changing detection or pose code, do a regression pass in scan mode with a
real printed photo.

## 📁 Layout

- `app/`: camera UI, Camera2 pipeline, scan-mode host (`ScanModeController`)
- `arportrait/`: AR album, cloud client, target library and TraceAR glue
- `native/`: vendored TraceAR Rust core and the JNI bridge
- `docs/`, `doc/`: rendering, RAW, algorithm and third-party research notes

## 🔐 Data and privacy

- No public cloud service is bundled; server URL, account and CSRF session stay
  on the device.
- Target photos, overlay videos, cloud-album caches, runtime logs and AR sign-in
  state are excluded from Android cloud backup and device transfer.
- Scan frames are processed in local memory only; camera previews are not
  uploaded.

## 📄 License

- Photon Camera source code: [Apache License 2.0](./LICENSE)
- `arportrait/` port module: [MIT](./arportrait/LICENSE-AR-PORTRAIT)
- `native/tracear-core/` (TraceAR 0.2.1): [MIT](./native/tracear-core/LICENSE)
- Third-party components, models, fonts, LUTs and assets follow their own
  license notices in the repository.

## 🙏 Acknowledgements

- **Photon Camera**: camera, LUT and computational-photography pipeline
- **TraceAR**: planar-target detection, tracking and 6DoF pose
  (<https://github.com/CagKebabi/TraceAR>)
- **ar-portrait**: AR album server and the Android port foundation

## 🤝 Feedback

Issues and pull requests are welcome:
<https://github.com/Dimerry/PhotonCamera-ar-portrait>