# OpeNoise Modern

OpeNoise Meter 的第三方 Android 修改版。专为把手机放在显示器旁、在夜间游戏或语音聊天时查看环境音量而设计。应用包名为 `org.openoise.modern`，支持 Android 8.0 及以上，可和官方 OpeNoise Meter 共存。

## 开始使用

1. 安装 [OpeNoise Modern 1.0.0 APK](dist/OpeNoise-Modern-1.0.0.apk)，打开后点 **开始监测**，允许麦克风权限。允许通知后可从通知栏暂停、继续或停止。
2. 夜间游戏默认在 **50 dB(A)** 提醒，**60 dB(A)** 报警。右上角进入全屏，选择大数字、红绿灯或监控面板。设置里可调整阈值、报警保持、亮度和常亮。
3. 点 **停止并保存** 后在 **历史** 查看会话。点事件或最高值可以在曲线上定位。会话支持系统分享 CSV 或 JSON。
4. 需要用参考声级计比较绝对声级时，进入 **设置 → 实时监测校准**。专业页的校准及频率范围设置独立。

默认阈值用于个人音量管理。未经参考设备对照的读数是估算声级，手机的位置、麦克风灵敏度和输入路径都会影响结果。系统限制或其他应用占用麦克风时，界面会提示输入不可用。息屏监测需要系统允许前台服务在后台持续运行。在 HyperOS 上若会话反复中断，检查该应用的电池策略与通知权限。

## 数据与算法

- **实时监测** 使用 44.1 kHz 单声道 16 位 PCM，优先使用系统提供的未经处理输入，备选是语音识别输入。可控制时关闭 AGC、降噪和回声消除。
- 参考公开 3.3.0 的 Hann 窗、FFT 幅值布局、A 计权曲线、参考值与校准增益。游戏模式实际窗口为 `2048 / 44100` 秒，约 46.44 毫秒。实时大数值按最近四个有效窗口的能量平均，约 186 毫秒。会话 LAeq 也按能量平均。
- 窗口最高与最低是短时声级。报警根据每个窗口判断，曲线以每秒最高窗口和能量聚合为基础。持续达到提醒阈值产生一条事件，严重度可能升级。累计超限按实际达到二级阈值的窗口时长统计。
- 专业页继承上游 AudioInput、声级、FFT、声谱图、1/3 倍频程、校准和原文本文件。专业与实时视图共用手机麦克风的使用权。
- 声级和事件写入应用私有 SQLite，监测时约每 5 秒提交一次，暂停及停止时立即提交。异常终止后保留已提交的数据。不会录制或导出 PCM。
- 这一版移除了原来的地图与社区上传入口。APK 无网络与定位权限，无账号、广告或分析追踪。电脑端、安卓悬浮窗和高级报表在本版范围之外。

## 构建

需要 Node.js 20.19+ 或 22、npm、JDK 21 和 Android SDK Platform 35。安装 Build Tools 34.0.0、35.0.0 与 Platform Tools，可用 Windows PowerShell 7 执行。

```powershell
npm ci
./scripts/build-android.ps1 -Sign
```

设置 `JAVA_HOME` 和 `ANDROID_HOME`，或使用工作目录下的 `.build-tools`。命令执行 Angular 生产构建、Capacitor 同步、Android 单元测试、APK 编译和签名校验。包含中文的 Windows 工作目录由 Gradle 的本地字符编码设置兼容。

本地签名脚本首次生成一个专用签名并保存在 Git 忽略的 `.signing`。后续覆盖安装需要该签名及更高的 `versionCode`。打包产物在 `dist`。

## 验证与版权

- 模拟器截图（使用合成音频） [实时页](screenshots/modern/live-zh.png) · [横屏红绿灯报警](screenshots/modern/game-alert-zh.png)
- [测试报告](TEST_REPORT.md) · [开发进度](PROGRESS.md) · [更新记录](CHANGELOG.md)
- 上游基线为 [Arpa Piemonte OpeNoise Meter 3.3.0](https://github.com/Arpapiemonte/openoise-meter/tree/tag_openoise_3.3.0)，提交 `89f49e4`。这是能从公开仓库核对并构建的版本。
- 原作者见 [AUTHORS](AUTHORS)，原项目说明见 [README.upstream.md](README.upstream.md)，源代码按 [GPL-3.0](LICENSE) 提供。
