# arportrait（移植模块）

从 `Dimerry/ar-portrait-Android` 的 `experimental` 分支整体搬入的 AR 相册功能，
保留原包名 `com.dimerry.artrack`，作为 Photon Camera 的 library 模块编译。

当前版本只做 UI 入口级整合：

- Photon Camera 设置页「AR 相册」分组 → AR 相册设置 / 目标扫描。
- 相机顶栏搜索图标 → 目标扫描。
- 目标扫描由 `MainActivity` 通过 `EXTRA_START_SCAN` 直接进入扫描模式；
  `EXTRA_SCAN_BACK_FINISH` 让返回键退出该页而不是先退回旧版拍照模式。
- 设置页的「检查更新」在宿主内关闭：旧更新源会下载 `com.dimerry.artrack` 的独立 APK，
  与 Photon Camera 包名不一致。后续由宿主统一发版。

原项目的 MIT 许可证见 `LICENSE-AR-PORTRAIT`。
