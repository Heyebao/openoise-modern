# 开发进度

| 阶段 | 结果 | 主要文件 |
| --- | --- | --- |
| 上游核对 | `tag_openoise_3.3.0` 与仓库默认分支指向同一提交 | `README.upstream.md`、`AUTHORS`、`LICENSE` |
| 实时与游戏模式 | 完成 Android 麦克风服务、短窗口分析、两级提醒和全屏界面 | `AcousticWindow.java`、`LimitDetector.java`、`NoiseMonitorService.java`、`src/app/pages/monitor/` |
| 历史与导出 | 完成本地会话、事件和保峰曲线，支持按时间范围查询 | `SessionStore.java`、`Measurement.java`、`monitor.service.ts` |
| 打包与验证 | 签名构建和验证命令见 README，实测范围见测试报告 | `scripts/build-android.ps1`、`TEST_REPORT.md` |
| 可靠性修复 | 已完成持久化批次确认、静音视觉保持、输入配置比较、检查点合并和 Reset 代际隔离；9 项核心 JVM 测试及 Android 35 模拟器的停止、重启与 SQLite 写锁验证通过，真机验证待做 | `NoiseMonitorService.java`、`SessionStore.java`、`Measurement.java`、`LimitDetector.java` |
