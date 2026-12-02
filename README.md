# 充电伴侣 · Charge Companion

一款轻量的原生 Android 充电工具：在充电时查看每分钟净充入多少电量（mAh/分钟）和预计剩余时间，并根据这台手机的真实充电记录逐步学习。

**当前版本：0.1.0 预览版。** 项目面向小米 15 Ultra / HyperOS 优先验证，也保留标准 Android 的兼容路径。它不是系统充电控制器，不会修改充电功率或绕过温控。

## 安装与使用

在 [Releases](https://github.com/superblue6/charge-companion/releases) 下载预览 APK；每次提交的构建也可在 [Actions](https://github.com/superblue6/charge-companion/actions) 中下载 `charge-companion-debug` artifact。

1. 安装并打开应用，允许通知。
2. 在实时页点击 **开启充电监测**。
3. 接上电源。状态栏使用数字通知显示充入速度和 / 或 ETA；下拉通知查看完整信息。
4. 根据需要在设置里选择目标电量、电池容量、状态栏内容、采样频率和充电配置标签。国行小米 15 Ultra（`25019PNF3C`）默认容量为 6000 mAh，也可自行修改或选择自动估算。
5. 到记录页查看曲线或导出真实读数。模型在本机逐步积累，不要求刻意放空电池或连续充满若干次。

未充电时，服务保留一条安静的待命通知并监听充电变化，不轮询电池。关闭监测后不保证插电自动唤醒。重启恢复为可选功能，默认关闭。

## 第一版功能

| 能力 | 实现方式 |
| --- | --- |
| 每分钟充入电量 | 优先最近 60 秒内、跨度至少 15 秒的电荷计数变化；不足时按净电流折算，显示 mAh/分钟并标明来源 |
| 原始电流 | 读取 BatteryManager；保留原始符号与本机校准后的有符号值 |
| 状态栏与灵动岛 | 系统岛左侧单行显示剩余时间与电池侧功率，右侧显示带小数的充入速度（mAh/m） |
| 实时通知 | Android 16 尝试 promoted ongoing 短文本；不支持时保留普通通知 |
| 自绘充电岛（可选） | 大剩余时间、小功率、独立小字号 `mAh/m` 与充电动环；需手动开启专用无障碍服务，见[使用说明](docs/custom-charging-island.md) |
| 充电预测 | 5% 完整区间、时间衰减、条件相似度、当前会话速度修正 |
| 预测回退 | 历史覆盖不足时，100% 目标先参考有效系统满充估计；无适用系统估计时按容量与正向净电流粗估，单独标明来源 |
| 充电记录 | SQLite 保存真实会话、采样、学习区间与采集间断 |
| 历史曲线 | 原生 Canvas 电量曲线，长采样间断不画成连续观测 |
| 数据导出 | UTF-8 CSV，包含原始读数、预测来源 / 目标 / 状态与采样间隔 |
| 本机运行 | 没有网络权限、账号、广告或远端服务 |

### 几个重要的口径

- **mAh/分钟是电池侧净电量变化速度**，负值表示净流出。折算关系为净电流 `µA / 60 = µAh/分钟`，再除以 1000 显示为 mAh/分钟。电流不是充电器 / USB 输入电流；电池电压乘电流也不是插座输入功率。
- 容量粗估假设近期净电流不变，不能预知温控和接近充满时的减速；它不生成学习样本或经验误差区间。
- 达到 `100%` 和系统报告 `FULL` 是不同事件，界面会分开表达。
- 80% / 90% 目标只影响预测，不会自动设定手机的充电上限。
- 保护性停充、暂停与数据不足时不显示假的零分钟或继续递减的倒计时。
- 误差区间是历史离散程度形成的经验范围，不是已校准的准确率保证。

## HyperOS 上的显示边界

普通应用的通知图标由系统安排，**不能保证在状态栏左半侧任意放置一整行文字**。双行数字的清晰度、通知图标可见性以及 Android 16 胶囊是否被接受，需要在具体 ROM 上验证。固定放到时钟旁的 SystemUI 扩展不包含在本版中。

第一次启动、强制停止、权限撤销和后台被系统终止后的恢复行为也需真机验证。本版采用用户主动开启前台监测服务，保留清楚可见的停止入口，不依赖无障碍或 Root。

## 构建

固定工具版本：JDK 17、Gradle 8.11.1、Android Gradle Plugin 8.10.1、Kotlin 2.2.21、compile / target SDK 36；最低 Android 9 / API 28。

在 Android Studio 打开仓库并安装 SDK 36。也可以配置 `ANDROID_HOME` 后使用命令行：

```bash
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

Windows：

```powershell
.\gradlew.bat :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

输出：`app/build/outputs/apk/debug/app-debug.apk`。调试版包名为 `io.github.superblue6.chargecompanion.debug`，版本名带 `-dev`，可与原版并存。本机已有原版的签名与本机构建不同，调试版使用独立包名安装，不覆盖原版及其数据。这是开发调试签名，不是正式商店发行签名。GitHub Actions 的手动工作流勾选 `publish_preview` 后，会先测试和构建，再创建带 APK 和 SHA256 的预览 Release。

## 结构

- `core/`：纯 Kotlin 分段记录、ETA 预测与确定性单元测试。
- `app/`：原生界面、前台服务、标准系统 API 读取、通知和 SQLite。
- `docs/requirements.md`：需求范围与状态口径。
- `docs/algorithm.md`：学习与预测规则。
- `docs/xiaomi-validation.md`：小米真机验证步骤。
- `docs/research.md`：Android 官方文档与开源参考来源。

应用、预测器和文档为本项目原创实现。Wattz、Beam、Battery Monitor 等仅用来研究公开实现思路，未将其 GPL / AGPL 代码并入项目。Gradle wrapper 为 Gradle 官方生成的构建文件，保留其原有版权和许可声明。

## 验证状态

2026-12-02 已在国行小米 15 Ultra / Android 17 / HyperOS 4 上验证系统岛布局和历史记录导入。普通胶囊的背景及短文本字号由系统控制。仅调试版提供模拟预览，模拟数据不写入历史。

验证结果以 Actions 与 [验证记录](docs/verification.md) 为准。桌面构建和单元测试不能替代小米 15 Ultra 的实际充电测试；本项目不会将未测过的设备兼容性描述为已通过。
