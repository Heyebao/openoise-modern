# OpeNoise Modern

OpeNoise Meter 的第三方 Android 修改版。专为把手机放在显示器旁、在夜间游戏或语音聊天时查看环境音量而设计。应用包名为 `org.openoise.modern`，支持 Android 8.0（API 26）及以上，可和官方 OpeNoise Meter 共存。

## 开始使用

1. 在 [GitHub Releases](https://github.com/Heyebao/openoise-modern/releases/latest) 下载并安装签名 APK。用 Obtainium 时，添加 [仓库地址](https://github.com/Heyebao/openoise-modern) 即可跟踪更新。打开应用后点 **开始监测**，允许麦克风权限。允许通知后可从通知栏暂停、继续或停止。
2. 夜间游戏默认在 **50 dB(A)** 提醒，**60 dB(A)** 报警。右上角进入全屏，选择大数字、红绿灯或监控面板。设置里可调整阈值、报警保持、亮度和常亮。
3. 点 **停止并保存** 后在 **历史** 查看会话。点事件或最高值可以在曲线上定位。会话支持系统分享 CSV 或 JSON。
4. 需要用参考声级计比较绝对声级时，进入 **设置 → 实时监测校准**。专业页的校准及频率范围设置独立。

默认阈值用于个人音量管理。未经参考设备对照的读数是估算声级，手机的位置、麦克风灵敏度和输入路径都会影响结果。系统限制或其他应用占用麦克风时，界面会提示输入不可用。息屏监测需要系统允许前台服务在后台持续运行。在 HyperOS 上若会话反复中断，检查该应用的电池策略与通知权限。

## 数据与算法

- **实时监测** 使用 44.1 kHz 单声道 16 位 PCM，优先使用系统提供的未经处理输入，备选是语音识别输入。可控制时关闭 AGC、降噪和回声消除。
- 参考公开 3.3.0 的 Hann 窗、FFT 幅值布局、A 计权曲线、参考值与校准增益。游戏模式实际窗口为 `2048 / 44100` 秒，约 46.44 毫秒。实时大数值按最近四个有效窗口的能量平均，约 186 毫秒。会话 LAeq 也按能量平均。
- 窗口最高与最低是短时声级。报警根据每个窗口判断，曲线以每秒最高窗口和能量聚合为基础。持续达到提醒阈值产生一条事件，严重度可能升级。累计超限按实际达到二级阈值的窗口时长统计。
- 专业页继承上游 AudioInput、声级、FFT、声谱图、1/3 倍频程、校准和原文本文件。专业与实时视图共用手机麦克风的使用权。
- 声级和事件写入应用私有 SQLite，监测时约每 5 秒安排一次检查点，暂停时安排检查点，停止时安排最终检查点。待写批次只在事务成功后确认，失败批次按主键幂等重试。停止时显示停采和保存进度，最终提示已保存、空会话或失败。麦克风清理与数据库写入独立进行，前台服务保留到最终保存尝试结束，并等待清理完成或超时。I/O 阻塞时合并普通检查点，结束段与最终停止快照仍单独保留；清理超时未确认前拒绝新采集。异常终止后只能保证保留已提交的数据。不会录制或导出 PCM。
- 这一版移除了原来的地图与社区上传入口。APK 无网络与定位权限，无账号、广告或分析追踪。电脑端、安卓悬浮窗和高级报表在本版范围之外。

## 项目结构

```text
android/app/src/main/java/org/openoise/modern/  实时采集、提醒和 SQLite
android/app/src/test/java/org/openoise/modern/  原生纯 JVM 核心测试
src/app/pages/monitor/                          实时、历史、设置与曲线 UI
src/app/services/monitor.service.ts             Capacitor 类型化桥接与分享
src/app/services/audio.service.ts               上游专业测量路径
scripts/build-android.ps1                       构建、测试、对齐与签名脚本
docs/ARCHITECTURE.md                            线程、状态机、存储和已知边界
TEST_REPORT.md                                  已实际执行的验证及缺口
```

详细维护说明见 [架构文档](docs/ARCHITECTURE.md)，环境、代码约定与贡献流程见 [CONTRIBUTING.md](CONTRIBUTING.md)。

## 构建

需要 Node.js 20.19+ 或 22、npm、JDK 21 和 Android SDK Platform 35。安装 Build Tools 34.0.0、35.0.0 与 Platform Tools，可用 Windows PowerShell 7 执行。

```powershell
npm ci
./scripts/build-android.ps1 -Sign
```

设置 `JAVA_HOME` 和 `ANDROID_HOME`，或使用工作目录下的 `.build-tools`。命令执行 Angular 生产构建、Capacitor 同步、Android 单元测试、APK 编译和签名校验。包含中文的 Windows 工作目录由 Gradle 的本地字符编码设置兼容。

只需分别验证 Web、同步和 JVM 测试时：

```powershell
npm run build
npx cap sync android
android/gradlew.bat -p android :app:testDebugUnitTest --console=plain
```

本地签名脚本首次生成一个专用签名并保存在 Git 忽略的 `.signing`。后续覆盖安装需要该签名及更高的 `versionCode`。打包产物在 `dist`，不得把私钥、密码或本地工具目录提交到仓库。

## 验证范围

- [测试报告](TEST_REPORT.md) 记录 Android 35 模拟器上的合成 PCM 注入、离线启动、通知栏后台、历史恢复、分享和中文界面结果。
- 模拟器截图（使用合成音频）：[实时页](screenshots/modern/live-zh.png) · [横屏红绿灯报警](screenshots/modern/game-alert-zh.png)。
- 尚缺实体 Android 设备、API 26 真机、HyperOS、真实输入路由及 30 分钟至 8 小时续航与温升验证。模拟器读数不能替代校准或真机声学结果。
- 持久化批次确认、数字静音提醒保持和暂停路由比较已加入代码修复及纯 JVM 回归；完整 SQLite 故障注入、真实输入 B 路由和 Android 生命周期仍需集成验证，详见 [架构文档第 9 节](docs/ARCHITECTURE.md#9-本次修复与剩余验证)。

## 文档与版权

- [架构与维护说明](docs/ARCHITECTURE.md) · [贡献指南](CONTRIBUTING.md) · [开发范围](DEVELOPMENT_PLAN.md) · [开发进度](PROGRESS.md) · [更新记录](CHANGELOG.md)
- 上游基线为 [Arpa Piemonte OpeNoise Meter 3.3.0](https://github.com/Arpapiemonte/openoise-meter/tree/tag_openoise_3.3.0)，提交 `89f49e4`。这是能从公开仓库核对并构建的版本。
- 原作者见 [AUTHORS](AUTHORS)，原项目说明见 [README.upstream.md](README.upstream.md)，源代码按 [GPL-3.0](LICENSE) 提供。
