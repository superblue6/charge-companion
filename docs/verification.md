# 验证记录

## 2026-12-02 本地调试更新

在国行小米 15 Ultra 上验证了电流方向校准、mAh/m 充入速度、系统岛左侧同排时间与功率，以及历史导入与重复导入去重。调试模拟数据不会写入历史。剩余时间算法已做真机记录的时间顺序回放，完整尾段样本仍少，其他充电条件有待验证。

以下为最初提交 `225463b` 的历史记录，未验证项描述的是当时状态；本地更新以以上报告为准。

## 0.1.0 首版历史记录

验证日期：2026 年 12 月 2 日。以下记录区分桌面验证与真机行为，不将编译通过等同于小米兼容性通过。

## 已实际执行的桌面验证

环境：Linux、JDK 17、Gradle 8.11.1、Android Gradle Plugin 8.10.1、Kotlin 2.2.21、Android SDK 36。

```bash
./gradlew --no-daemon :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

| 项目 | 结果 | 覆盖内容 |
| --- | --- | --- |
| 核心预测测试 | 43 项通过，0 失败、0 跳过 | 完整区间采集、历史条件匹配、目标口径、缺口与异常、回退、经验范围、持续净放电防护 |
| Android UI 冒烟测试 | 5 项通过，0 失败、0 跳过 | 首次启动、三页导航、目标持久化和 Activity 重建、拒绝通知不启动服务、CSV 保存入口 |
| Kotlin / Android 编译 | 通过 | 应用及测试源码实际编译 |
| Android Lint | 通过；0 错误、13 警告 | 尚有绘制分配、工具构造器、资源/本地化、备份声明和 stopService Intent 构造提示；不宣称零警告 |
| Debug APK | 已实际生成 | `app/build/outputs/apk/debug/app-debug.apk` |

核心测试细分为 EtaEngine 18 项、SegmentRecorder 12 项、NetDischargeGuard 13 项。UI 测试使用 Robolectric 的 Android 14 / API 34 运行环境，不是真实 HyperOS。

构建时曾遇到隔离环境的测试依赖下载失败；配置现有代理与系统可信 CA 后已重新运行通过，未关闭 TLS 校验。仓库不包含该环境的代理配置、凭据、SDK、本机签名密钥或 `local.properties`。Robolectric 依赖使用 Maven Central 官方地址。

## 自动构建与下载

GitHub Actions 对 `main` 提交和 Pull Request 执行相同的测试、Lint 与 APK 构建。每次运行上传 APK、SHA256 和验证报告；具体提交的结果以 [Actions](https://github.com/superblue6/charge-companion/actions) 为准。

手动执行 `Android build and preview` 并勾选 `publish_preview` 后，仅在验证通过时发布预览 Release。Release 使用该次 CI 实际构建的 APK，并附对应 SHA256；本机 APK 与 CI APK 的开发签名可能不同。

## 尚未验证

- 未连接用户的小米 15 Ultra，没有实际充电曲线、通知截图或 HyperOS 版本信息。
- 尚不能确认该 ROM 的电流单位/方向是否符合标准、熄屏后的采样连续性、数字图标是否可见，以及系统是否批准实时更新胶囊。
- Android 16 的实时更新分支已经编译和静态检查，尚未在 Android 16 真机执行。
- 尚未实测服务被终止、重启恢复、锁屏、无线充电及系统充电保护的完整行为。
- 未用用户真实充电记录测量预测误差；代码中的经验范围与置信等级不代表已经达到某个准确率。

请按 [小米真机验证步骤](xiaomi-validation.md) 验证，并用应用导出的真实 CSV 评估模型。测试不要求刻意深度放电，也不要求为了训练而禁用系统温控或充电保护。
