# 红旗车联（hongqiCarplay）

面向 **2022 款红旗 HS5** 原车安卓车机的开源无线 / 有线 CarPlay 与 CarPlay Ultra 互联应用，深度适配车机 5GHz 自动热点、双屏仪表导航、原车方向盘按键、通话回声消除与 360 转向影像联动。

> **快速入口**：[下载最新正式版 APK（Releases）](https://github.com/pengfengnian234-byte/hongqiCarplay/releases/latest) · [车友安装与操作手册（USER_GUIDE）](docs/USER_GUIDE.md)

---

## 适配范围与安全警示

| 项目 | 说明 |
|---|---|
| **适配车型** | 2022 款红旗 HS5 |
| **适配车机固件** | `3090` / `3092` / `3110` |
| **支持手机** | 支持无线 CarPlay / CarPlay Ultra 的 iPhone（建议升级至较新 iOS 版本） |
| **通用安卓平板** | 支持作为调试/模拟副屏使用（需使用「手动热点」模式） |

> **安全警示**：
> - 行车过程中请专注驾驶，切勿在行驶时操作设置菜单或排查网络。
> - 应用内置的 **V14 全屏仪表刷写工具** 带有固件指纹安全校验，**仅限上述目标车型与固件版本使用**，非目标车型严禁刷写；刷写期间务必保持车辆通电，严禁熄火或断电。

---

## 核心功能

- **零配置 5GHz 无线 CarPlay / CarPlay Ultra**：车机端自动拉起专用 5GHz Wi-Fi 热点（每车固定独立密码，升级不飘移），上车开机或隔夜唤醒后自动回连，免去每次手动开热点。
- **双屏仪表地图投屏**：
  - **未刷 V14 原厂双表盘**：自动按表圈安全区域等比居中显示地图，转向卡片与到达时间完整避开左侧转速表圈，零变形、零裁切。
  - **已刷 V14 全屏仪表**：1:1 全幅铺满显示。
  - **主屏独立主题**：支持在车机内选择 CarPlay Ultra 中控壁纸与配色，不影响仪表地图显示。
- **App 内蓝牙配对与一键连线**：无需跳出到系统蓝牙设置，在弹窗内直接开启蓝牙、扫描并过滤仅显示 iPhone、配对及设为首选设备，配对完成后自动发起 CarPlay 连接。
- **原车硬件深度适配**：
  - 方向盘语音键直呼 Siri（屏蔽原车语音助手冲突），保留切歌键与电话键正常可用；
  - 无线/有线通话音频与微信语音回声消除，自动管理原车蓝牙防抢音；
  - 切倒车影像、360 转向影像或返回车机桌面期间保持 CarPlay 后台在线不断连；
  - 支持原车 HUD 路名同步与 360 转向影像联动。
- **一键静默在线更新**：在应用内检查 GitHub Release 新版本，下载并校验 SHA-256 后直接后台静默覆盖安装并自动重启（绕开 22 款车机自带安装器拦截）。

---

## 文档导航

- **[车友安装与操作手册（docs/USER_GUIDE.md）](docs/USER_GUIDE.md)**：首次安装、首次连接 4 步走、在线静默升级、仪表与方向盘功能说明、常见问题排查（FAQ）。
- **[更新清单（update-manifest.json）](update-manifest.json)**：最新版版本号、更新日志与安装包 SHA-256 校验值。

---

## 开发者本地构建

本仓库提供与每个 Release 对应的完整公开源码；发布签名密钥与本地研究/测试报告均不包含在仓库中。

### 环境要求
- JDK 11+（构建脚本基于 Gradle Wrapper，Android `compileSdk = 37`、`minSdk = 28`）
- Android SDK 与对应 Build Tools

### 调试构建

```bash
./gradlew :mobile:assembleDebug
```

### 发布版签名构建

Release 构建通过环境变量读取外部签名配置（未设置时仅用于本地编译检查）：

```bash
export ANDROID_KEYSTORE_PATH="/path/to/your-release.jks"
export ANDROID_KEYSTORE_PASSWORD="your-store-password"
export ANDROID_KEY_ALIAS="your-key-alias"
export ANDROID_KEY_PASSWORD="your-key-password"

./gradlew :mobile:assembleRelease
```

生成的安装包位于 `mobile/build/outputs/apk/release/`。

> **运行时身份资源说明**：公开源码仓库与源代码归档不包含任何配件密钥与发布签名密钥；源码/CI 默认构建不包含外部配件身份资源，测试环境在运行时生成合成身份标识。

---

## 开源协议与版权声明

- 本项目基于 **xcertplay** 适配开发，主体遵循 **GNU GPL-3.0** 协议（全文见根目录 [LICENSE](LICENSE)）。
- 主页与设置界面部分改编自 xcertplay，遵循 **GNU AGPL-3.0** 协议。分发修改版本时请保留原始许可与版权声明。
- **CarPlay** 及其相关名称、图标均为 Apple Inc. 商标；**红旗 / HS5** 为中国一汽红旗品牌商标。本项目为社区开源适配作品，与 Apple Inc. 或中国一汽红旗无任何官方关联或认可关系。
