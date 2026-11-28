# OpeNoise Modern

- Android 包名为 `org.openoise.modern`。保留上游 `AUTHORS`、`LICENSE` 和专业页的声学计算。
- 实时监测在 `android/app/src/main/java/org/openoise/modern/` 运行，界面通过 Capacitor 读取声级。报警使用每个音频窗口，绘图独立刷新。
- 应用保持离线。会话只保存声级数据和提醒事件。私钥、本地缓存和生成产物留在 Git 之外。
- 实时监测的线程、状态机、SQLite 与已知可靠性边界见 `docs/ARCHITECTURE.md`；贡献流程见 `CONTRIBUTING.md`。`TEST_REPORT.md` 只记录实际执行的验证及覆盖范围。
- 修改后运行 `npm run build`、`npx cap sync android` 和 Android 单元测试。Windows 可使用 `scripts/build-android.ps1`。
