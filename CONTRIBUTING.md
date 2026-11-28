# 贡献与维护指南

## 1. 开始之前

实时监测位于原生 Android 层，上游专业测量位于 Ionic/TypeScript 层。修改前请先阅读：

- `README.md`：安装、构建、隐私与使用范围；
- `docs/ARCHITECTURE.md`：线程、状态机、SQLite 和已知边界；
- `TEST_REPORT.md`：已经执行过的验证，而不是未来测试计划；
- 根目录 `AGENTS.md`：项目约束。

请保持改动聚焦，不在同一提交中混合无关格式化、依赖升级和功能修改。保留上游 `AUTHORS`、`LICENSE` 与专业页声学行为。

## 2. 环境

- Node.js 20.19+ 或 22，以及 npm；
- JDK 21；
- Android SDK Platform 35、Platform Tools；
- Build Tools 34.0.0 和 35.0.0；
- Windows 推荐 PowerShell 7。

可通过 `JAVA_HOME`、`ANDROID_HOME` 指定工具，也可使用本地 `.build-tools`。工具目录、依赖、签名、缓存和输出均已被 Git 忽略，不应为了共享环境而强制加入版本控制。

## 3. 常用命令

安装锁定依赖：

```powershell
npm ci
```

分别执行 Web 构建、Capacitor 同步和 Android JVM 单元测试：

```powershell
npm run build
npx cap sync android
android/gradlew.bat -p android :app:testDebugUnitTest --console=plain
```

构建未签名 Release APK：

```powershell
./scripts/build-android.ps1
```

使用本地签名生成可分发的 APK：

```powershell
./scripts/build-android.ps1 -Sign
```

脚本会依次执行 Angular 生产构建、Capacitor 同步、Android 单元测试、Release 编译；指定 `-Sign` 后还会执行 zipalign、签名和签名校验。输出位于 `dist/OpeNoise-Modern-1.0.0.apk`，该目录不纳入 Git。

## 4. 签名与发布安全

- `.signing` 中的私钥和密码只能留在本地安全存储，不得提交、截图公开或写入日志。
- 覆盖安装必须沿用原签名，并提高 `versionCode`；更换签名会被 Android 视为不同发布身份。
- 发布前记录 APK 的 SHA-256、源码提交、构建工具和验证范围。
- 仓库中的源码不等于已签名 APK；本地下载链接和 GitHub Release 链接应明确区分。
- 不提交真实用户会话、导出的测量文件、设备令牌或个人信息。

## 5. 代码约定

### 原生 Android

- `NoiseMonitorService` 负责生命周期和共享状态，不把 Android 资源管理转移到页面组件。
- 新采集任务必须遵守 `generation` 取消语义，并在所有退出路径释放 AudioRecord、AudioEffect 和 WakeLock。
- 生产线程截取保存快照，SQLite I/O 保持在单写者执行器；不要在音频线程直接执行磁盘事务。
- 注释优先解释“为什么”：线程所有权、时间基准、API 边界、兼容行为和恢复不变量。显而易见的逐行复述不必添加。
- 不凭全零 PCM 断言具体系统原因；在状态中保留有效性、错误原因和不确定性。

### Ionic / TypeScript

- 使用 `MonitorService` 中的类型化桥接，不在页面中复制原生状态或数据库结构。
- `status`、`current`、`severity` 分别表达采集状态、有效读数和视觉提醒。
- 实时曲线刷新与音频窗口计算解耦，避免 UI 刷新率影响检测。
- 保留专业页既有算法与用户文本，新增实时功能优先放在 `pages/monitor` 和对应桥接层。

## 6. 测试要求

### 每次修改后

按项目约定执行 Web 构建、Capacitor 同步和 Android 单元测试。涉及打包时还需完成 Release 构建；若修改构建或签名脚本，应实际验证其输出。

### 按改动补充回归

| 改动范围 | 最低回归方向 |
| --- | --- |
| FFT、计权、统计 | 合成正弦、幅值比、能量平均、零输入和非有限值 |
| 阈值与提醒 | 延迟边界、迟滞、短声保持、重复触发、无效输入与暂停 |
| 服务生命周期 | 启动失败、暂停/恢复竞态、停止、销毁、资源释放和通知操作 |
| SQLite | 提交前后失败、重试幂等、最终批次、空会话、强制终止后的水位恢复 |
| 输入路由 | 同一路由恢复、暂停后换路由、采集中换路由、来源与校准边界 |
| UI | Promise 与实际状态顺序、存储失败可见性、全屏提醒、中文和横屏 |

单元测试通过不等于 Android 生命周期或 OEM 行为通过。真实麦克风隐私切换、外部输入路由、后台策略、续航和温升必须在适用真机上单独记录。

## 7. 文档与测试报告

- 行为、线程模型、数据库结构或构建流程变化时，同步更新 `docs/ARCHITECTURE.md` 和相关 README 内容。
- `TEST_REPORT.md` 只写实际执行结果，注明设备、API、合成或真实输入及未覆盖范围。
- 静态代码推导标为“代码审查发现”；本地探针、模拟器和真机结果分开记录。
- 未执行的项目写“未验证”，已知失败写“失败”，不要仅以“通过”概括。
- 若修改根目录 `AGENTS.md` 已说明的结构或工作流，同步更新该文件。

## 8. 提交前检查

```powershell
git status --short
git diff --check
git diff --stat
```

确认没有 `.signing`、`dist`、`node_modules`、本地 SDK、密码或生成缓存进入暂存区。提交信息说明具体行为或文档变化；发布分支和 GitHub Release 应指向已经验证的同一个提交。
