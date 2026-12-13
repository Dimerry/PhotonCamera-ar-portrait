# arportrait（移植模块）

从 `Dimerry/ar-portrait-Android` 的 `experimental` 分支搬入的 AR 相册功能，
保留原包名 `com.dimerry.artrack`，作为 Photon Camera 的 library 模块编译。

## 职责

- Photon Camera 设置页「AR 相册」分组 → AR 相册设置 / 云端相册 / 家庭 / 目标库同步。
- 相机顶栏搜索图标进入 Photon Camera 自己的扫描模式，扫描 UI 在宿主 `CameraScreen`；
  旧的独立 `MainActivity` / `SettingsActivity` 已删除，不再有第二套扫描界面。
- 目标识别、跟踪与 6DoF 位姿全部由 TraceAR 的 Rust 核心完成（`native/`，JNI）。
  `ScanEngine` 是宿主预览 YUV 管线与 TraceAR 之间的胶水层；`ScanModeController`
  每个 vsync 用 `TracearPose` 把位姿外推并投影成四角，追踪框与叠加视频共用这组四角。
- 远距离目标放大（ROI）：`RoiFollow` 每帧按目标在分析帧里的四角重算裁切区域，
  JNI 从预览分辨率裁切后再放大到 640 长边；设置页「AR 相册 → 远距离目标放大」
  开关，适合单个小/远目标，多目标分散时自动退回接近全帧。
  旧 OpenCV / ORB / LK / QuadSmoother / 陀螺仪预测链路已全部移除。
- 设置页的「检查更新」在宿主内关闭：旧更新源会下载 `com.dimerry.artrack` 的独立 APK，
  与 Photon Camera 包名不一致。后续由宿主统一发版。

## TraceAR 内核

- Rust 源码在 `native/`（版本见 `native/TRACEAR_VERSION`），JNI 导出在 `native/src/lib.rs`。
- `bash tools/build-tracear.sh` 产出 `arportrait/src/main/jniLibs/arm64-v8a/libtracear.so`；
  Gradle 的 `buildTracearNative` 任务挂在 `preBuild` 上自动补编。`.so` 不入库。
- 目标编译缓存是 `files/targets/.tracear/*.s640.tracear`，文件名含源文件长度/mtime。
- 改造内核后先跑 `bash tools/test-tracear-host.sh`（桌面合成帧，单应误差 < 1 px）。

原项目的 MIT 许可证见 `LICENSE-AR-PORTRAIT`；TraceAR 内核的 MIT 许可证见
`native/tracear-core/LICENSE`。