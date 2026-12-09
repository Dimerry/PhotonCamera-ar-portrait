# 光子相机 AR版

[English](./README_EN.md) | [简体中文](./README_CN.md) | [日本語](./README_JA.md)

光子相机 AR版是 Photon Camera https://github.com/bjzhou/PhotonCamera 的非官方fork，由ar-portrait项目管理者维护。它保留原项目的静态摄影、LUT 与计算摄影能力，
并加入一套可自托管的「AR云相册」：上传动态照片或视频+照片，再把照片打印成实体照片（可选 通过ar-portrait管理的打印机），用相机对准实体照片即可识别，
并让对应视频贴着纸面播放。

> 云端功能需要自己或家人部署一个 ar-portrait 服务端；应用没有默认服务器。

## ✨ AR 相册

### 目标扫描与视频叠加

- **原生集成**：相机顶栏的扫描按钮直接进入扫描模式，复用当前相机与预览 YUV 管线。
- **TraceAR 内核**：识别、跟踪与 6DoF 位姿由 vendored TraceAR Rust 核心（Dimerry/TraceAR fork，v0.4.2-photon.1，MIT）
  通过 JNI 完成。分析帧只更新位姿；渲染线程每个 vsync 投影一次，
  追踪框与叠加视频共用同一组四角。
- **稳定叠加**：640 长边分析帧；短暂丢帧保持 260ms，视频隐藏后保留 2.5s 解码窗口，
  减少闪烁与重新起播的跳变。
- **追踪框三态**：关闭 / 开启 / 仅追踪框，可在「设置 → AR 相册 → 追踪框」切换。用于调试追踪。
- **离线扫描**：目标库、编译缓存与叠加视频保存在本机；新增或更新目标前先同步目标库。
- **轻量链路**：位姿滤波与投影全部由 TraceAR 内核和 `TracearPose` 负责。

### 云端相册

- **AR云相册**：登录自建的 ar-portrait 服务端后上传、浏览、下载、申请打印、重命名、删除，并可从回收站恢复。
- **上传和查看作品**：上传动态照片或照片+视频，查看转码状态、播放、申请打印和分享（分享含单张照片的 AR 扫描）。
- **打印**：单张、拼版与证件照打印预览，参数调整，并把打印申请提交到服务端打印队列，由服务端 Web 界面审核和打印。
- **家庭**：创建家庭组并选择照片分享。
- **目标库同步**：把云端照片与 AR 视频下载到本机，供离线扫描。
- **安全边界**：服务器地址与账号由 ar-portrait 服务端管理者分发；局域网自签 HTTPS 的放宽只作用于 AR 客户端自己的请求，不改变进程内其它 HTTPS 连接。

## 🌟 相机能力（PhotonCamera原版能力继承）

### 1. 极致的 LUT 支持

- **全格式兼容**：支持 `.cube`、`.png`（Halfs / Fulls）及 `.xmp` 配置文件的导入与应用。
- **实时预览**：高性能着色器实现实时 LUT 滤镜预览，所见即所得。
- **自定义导入**：支持用户自行导入个性化 LUT 库，打造专属色彩风格。

### 2. 深度色彩配方（Color Recipes）

基于专业摄影逻辑的色彩调整系统，支持多维度的参数精调：

- **基础调整**：曝光、对比度、高光、阴影、饱和度、色温、色调。
- **艺术效果**：色彩效果、晕影、颗粒、褪色、留银冲洗（Bleach Bypass）。
- **进阶滤镜**：**HDF**（高光扩散滤镜）、色散、噪点、低像素风格。

### 3. 动图（Motion Photos）

- **多厂商适配**：针对 Android 多厂商（小米、三星、Pixel 等）进行深度适配的开源动图方案。
- **动态瞬间**：在拍摄照片的同时记录精彩的短视频片段。

### 4. 高速连拍

- **性能爆发**：支持高速、无上限数量限制的连拍模式。
- **实时处理**：支持连拍状态下实时挂载并应用 LUT 滤镜。

### 5. 多帧合成与超分辨率（Computational Photography）

- **画质增强**：通过多帧堆栈合成，显著提升照片的画质表现。
- **降噪技术**：具备有效的降噪效果，并在持续优化中。

### 6. 大光圈虚化

- **AI 驱动**：使用 **Depth Anything V2** 本地深度检测模型。
- **精准测距**：提供较为准确的深度信息检测，实现自然的虚化过渡效果（持续优化中）。
- **按需下载**：模型不随安装包内置，首次启用虚拟光圈时由应用提示下载并校验。

### 7. 幻影模式（Phantom Mode）

- **画质飞跃**：直接调用系统相机进行采集，通过挂载 Photon Camera 的 LUT 引擎，
  绕过第三方相机 API 画面质量差、锐化过度的问题。

### 8. AI 仿色（AI Color Simulation）

- **智能色彩提取**：利用 **Google Nano Banana 2** 技术，通过分析样张快速还原并提取色彩信息，
  生成专属 LUT 滤镜。

## 🌟 相机UI改动

- **镜头选择与变焦环**：模拟真实相机的镜头切换和变焦，取景区上方显示自动识别的镜头按钮与常驻变焦环，显示当前焦距读数，支持连续变焦，视频模式支持电子变焦。
- **AR 扫描入口**：相机顶栏新增扫描按钮（搜索图标），可进入/退出扫描模式；扫描中按钮高亮，并隐藏计时器与实况按钮。
- **扫描模式UI**：复用拍摄页取景与底部布局，取景框下方状态胶囊显示识别状态与弱信号提示；识别后叠加透视变化的视频（设置中可选显示追踪框）。可通过顶栏按钮、底部「退出扫描」或系统返回退出。
- **视频电子变焦块**：视频模式在三个镜头图标下方新增三档胶囊拨杆，按住左/右按固定速度连续变焦、松手回中；下方 S/M/F 三个圆形按钮对应慢/中/快三档速度。当前焦距显示到 0.1mm，变焦只在当前镜头内进行，拨动中不切换镜头。
- **变焦尺刻度**：标准焦距用长刻度并带标签，镜头首尾用短刻度；两者位置重叠时标准焦距优先。细刻度按对数等距分布，读数保留 1 位小数。
- **扫描补光**：扫描模式闪光灯改为「补光常亮 / 关闭」两档，进入时默认关闭，退出恢复原来的闪光模式。
- **取景与滤镜面板**：LUT/滤镜面板改为从快门行上方向上展开，快门、相册和滤镜键位置固定；直方图移到右上角测光按钮下方；移除动态照片取景器提示，仅保留顶栏按钮的颜色变化。
- **3:2 视频与预览**：新增 3:2 视频比例；3:2 预览从 4:3 基础流 1920×1440 裁切，拍照和录像的 3:2 预览更清晰。

## 🛠️ 技术框架

- **UI**：Jetpack Compose
- **相机**：Camera2 API（minSdk 30 / targetSdk 36）
- **识别与位姿**：TraceAR Rust 核心 + JNI
- **AR 相册**：独立 `arportrait` library 模块（Kotlin / Java）
- **构建**：Gradle + CMake + NDK 29

## 🔧 构建

### 环境

- JDK 17 或更高（CI 使用 21）
- Android SDK 36、NDK 29、CMake
- Rust 工具链与 Android target：

  ```bash
  rustup target add aarch64-linux-android
  ```

- 主机 C 工具链（`cc` / `gcc`，Cargo 链接 build script 时需要）

`tools/env.sh` 默认把工具链定位到 `$HOME/android-toolchain`；
路径不同时修改脚本，或先导出 `ANDROID_TOOLCHAIN` / `ANDROID_HOME`。

### 调试构建

```bash
source tools/env.sh
./gradlew assembleDefaultDebug
```

TraceAR 的 `.so` 由 Gradle 的 `:arportrait:buildTracearNative` 在 `preBuild` 阶段按需编译，
产物在 `arportrait/src/main/jniLibs/arm64-v8a/libtracear.so`，不入库。

### Release 构建

```bash
./gradlew assembleDefaultRelease
```

签名参数通过 `RELEASE_STORE_FILE`、`RELEASE_STORE_PASSWORD`、`RELEASE_KEY_ALIAS`、
`RELEASE_KEY_PASSWORD` 注入；CI 示例见 `.github/workflows/android-build.yml`。

### 测试

```bash
bash tools/test-tracear-host.sh
(cd native/tracear-core && cargo test --release)
```

第一条命令在桌面上跑合成帧（目标编译、识别与跟踪），第二条跑 vendored 上游内核测试。
改识别或位姿代码后，再用真实打印照片在扫描模式里做回归。

## 📁 目录结构

- `app/`：相机 UI、Camera2 管线、扫描模式宿主（`ScanModeController`）
- `arportrait/`：AR 相册、云端客户端、目标库与 TraceAR 胶水层
- `native/`：TraceAR Rust 核心（vendored）与 JNI 桥
- `docs/`、`doc/`：渲染、RAW、算法与第三方组件调研文档

## 🔐 数据与隐私

- 应用不内置公共云服务；服务端需要自行搭建。云端地址、账号与 CSRF 会话只保存在本机。
- 目标照片、叠加视频、云相册缓存、运行日志与 AR 登录态不进入 Android 云备份 / 设备迁移。
- 扫描帧只在本机内存中处理，不上传相机预览。

## 📄 许可证

- Photon Camera 源代码：[Apache License 2.0](./LICENSE)
- 修改说明：[MODIFICATIONS.md](./MODIFICATIONS.md)；归属声明：[NOTICE](./NOTICE)
- `arportrait/` 移植模块：[MIT](./arportrait/LICENSE-AR-PORTRAIT)
- `native/tracear-core/`（TraceAR，Dimerry/TraceAR fork）：[MIT](./native/tracear-core/LICENSE)
- 第三方组件、模型、字体、LUT 与素材各自遵循仓库中的许可说明。

## 🙏 致谢

- **Photon Camera**：相机、LUT 与计算摄影管线
- **TraceAR**：平面目标识别、跟踪与 6DoF 位姿（上游 <https://github.com/CagKebabi/TraceAR>；本项目使用维护分支 <https://github.com/Dimerry/TraceAR>）
- **ar-portrait**：AR 相册服务端与 Android 移植基础

## 🤝 反馈

- **本项目 / AR 相册问题**：欢迎在本仓库提交 Issue 或 Pull Request：<https://github.com/Dimerry/PhotonCamera-ar-portrait>
- **上游相机问题**：请先用原版 Photon Camera（<https://github.com/bjzhou/PhotonCamera>）复现，再向上游仓库提交 Issue 或 PR。
