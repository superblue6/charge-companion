# 技术依据与开源参考

核查日期：2026 年 12 月 2 日。本文记录本项目采用的公开接口、构建兼容关系和参考项目；它不代表小米 15 Ultra 真机验证结果。

## 1. 固定构建环境

建议并采用以下可重复构建的版本组合。版本选择以官方兼容表为依据，不追逐最新版本。

| 组件 | 固定版本 | 依据 |
| --- | --- | --- |
| JDK | 17 | AGP 8.10 要求 JDK 17 |
| Android Gradle Plugin | 8.10.1 | 支持 Android API 36，包含 8.10.0 后的修复 |
| Gradle | 8.11.1 | AGP 8.10 的最低和默认 Gradle 版本 |
| Kotlin Gradle Plugin | 2.2.21 | 官方完全支持范围覆盖 Gradle 8.11.1 和 AGP 8.10.1 |
| compileSdk / targetSdk | 36 / 36 | 以 Android 16 公开接口编译，运行时仍需按 API 等级分支 |
| minSdk | 28 | 项目最低安装版本 Android 9；小米 15 Ultra 为主要适配目标 |

Kotlin 2.1.21 的官方完全支持范围只覆盖 AGP 至 8.7.2，因此没有把它与 AGP 8.10.1 作为本项目的固定组合。此判断不表示其他组合必然不能编译，而是避免在首版引入未经官方表格覆盖的组合。

来源：[Android Gradle Plugin 8.10 发布说明](https://developer.android.com/build/releases/agp-8-10-0-release-notes)、[Kotlin Gradle 兼容表](https://kotlinlang.org/docs/gradle-configure-project.html)。

## 2. 公开电池接口

本项目使用 `BatteryManager` 和 `ACTION_BATTERY_CHANGED` 读取公开的电池数据。`BATTERY_PROPERTY_CURRENT_NOW` 的标准单位是微安，标准语义中正值表示净充电、负值表示净放电；`BATTERY_PROPERTY_CHARGE_COUNTER` 是微安时。电压、电量和温度由电池广播提供。厂商是否提供有效值需要实机检查；未提供或异常值应保留为不可用，不能当成零电流。[BatteryManager 官方参考](https://developer.android.com/reference/android/os/BatteryManager)

这些数值描述电池侧，不是充电器 USB 端口的电流。电池电流乘电池电压得到的功率，也不能等同于充电器标称功率或外置 USB 功率计读数。本项目不会为了匹配标称快充瓦数而放大电流。

`computeChargeTimeRemaining()` 从 API 28 起提供系统充满时间估计。返回不可用时，不生成虚假的倒计时。系统估计可作为冷启动基线，并在界面中与本地模型来源区别显示；它不等于本项目已经学到了用户的充电曲线。[BatteryManager 官方参考](https://developer.android.com/reference/android/os/BatteryManager#computeChargeTimeRemaining())

## 3. 状态栏与后台边界

普通通知可以提供小图标和通知正文。通知小图标中的数值由应用绘制，但图标的排列、是否被隐藏、占用宽度以及在锁屏/横屏中的行为由系统决定。本项目不能通过普通 APK 把一段任意长度文字固定到系统时钟右侧，也不能承诺两枚通知图标永远相邻。[通知概览](https://developer.android.com/develop/ui/views/notifications)

普通 `TYPE_APPLICATION_OVERLAY` 位于重要系统窗口之下，包括状态栏。因此“申请悬浮窗权限”不等于“获得原生状态栏插入能力”。首版不以遮盖时钟或覆盖系统状态栏作为实现方式。[WindowManager.LayoutParams](https://developer.android.com/reference/android/view/WindowManager.LayoutParams#TYPE_APPLICATION_OVERLAY)

Android 13 及以上的普通通知需要 `POST_NOTIFICATIONS` 运行时授权。用户关闭通知后，后台服务是否存在与状态栏是否显示是两个问题，应用需要显示实际权限状态。[通知运行时权限](https://developer.android.com/develop/ui/views/notifications/notification-permission)

Android 12 及以上限制后台直接启动前台服务。插入电源不能被写成无条件拉起服务的保证；首版由用户在可见界面主动启用监测，后续事件处理遵守系统启动限制。强行停止应用、重启手机和厂商省电管理都属于需要实机验证的生命周期场景。[前台服务后台启动限制](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start)

## 4. 参考项目

以下项目用于核实可行性、了解交互和比较算法。本仓库实现为原创代码，没有从下列 GPL/AGPL/LGPL 项目复制实现。

| 项目 | 检查到的许可 | 可参考的内容 | 本项目的处理 |
| --- | --- | --- | --- |
| [Wattz](https://github.com/dubrowgn/wattz) | MIT | 电池公开接口、数字通知图标、读数符号与倍率设置 | 独立实现采集和通知；未复制源码 |
| [Beam](https://github.com/montafra/beam) | MIT | Wattz 分支的通知设置、主题和统计展示 | 仅作为功能参考；首版使用原生 View |
| [Battery Monitor](https://github.com/tswistak/Battery-Monitor) | GPL-3.0-or-later | 历史记录、目标电量、持久化时间预测、可选 Live Updates | 参考能力边界，预测器和数据结构均独立设计 |
| [HyperExtend](https://github.com/YGHFv/Hyper-Extend) | AGPL-3.0 | LSPosed 在左侧时钟旁加入电流、温度和电池侧功率 | 作为后续系统级适配研究，不纳入首版 |
| [BatteryRecorder](https://github.com/Itosang/BatteryRecorder) | 公开仓库标示 LGPL-3.0；最新版本范围需另核实 | 国产系统兼容、状态栏数据及功耗记录 | 不作为代码底座；README 表示公开仓库存放旧版源码 |

本次源码检查确认：Wattz 与 Beam 的 `Battery.kt` 把 `computeChargeTimeRemaining()` 作为充满时间来源。Battery Monitor 的预测器使用近期电量变化与长期均值，并持久化长期数据。这些功能不能直接证明其已实现按 SOC、温度、充电方式分段的个人充电曲线学习。

相关源码链接：[Wattz Battery.kt](https://github.com/dubrowgn/wattz/blob/master/app/src/main/java/dubrowgn/wattz/Battery.kt)、[Wattz StatusService.kt](https://github.com/dubrowgn/wattz/blob/master/app/src/main/java/dubrowgn/wattz/StatusService.kt)、[Beam Battery.kt](https://github.com/montafra/beam/blob/master/app/src/main/java/montafra/beam/Battery.kt)、[Battery Monitor PredictorCore.kt](https://github.com/tswistak/Battery-Monitor/blob/master/app/src/main/kotlin/codes/swistak/batterymonitor/monitoring/PredictorCore.kt)。

## 5. 许可处理原则

本仓库根目录的 `LICENSE` 是本项目原创代码的许可依据。研究记录中的项目许可证不自动赋予本项目其名称、图标、截图或其他素材的使用权。后续若引入第三方代码，应在提交前逐个核对具体文件及依赖许可，保留所需声明，并更新第三方依赖清单。

编译时使用的 Android SDK、Kotlin、Gradle 和测试库属于各自的独立依赖，适用其各自的许可证。此文只记录工程来源，不代替依赖包本身附带的版权与许可文件。
