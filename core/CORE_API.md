# Core API — 第一版约定

包：`io.github.superblue6.chargecompanion.core`。纯 Kotlin/JVM、JDK 17；没有 Android、JSON 或数据库依赖。app 负责 JSON/SQLite 存储与权限。

```kotlin
enum class PowerSource { NONE, AC, USB, WIRELESS, DOCK, UNKNOWN }
enum class ChargeState { CHARGING, FULL, NOT_CHARGING, DISCHARGING, UNKNOWN }

data class BatteryReading(
  val elapsedRealtimeMs: Long,
  val timestampEpochMs: Long,
  val levelPercent: Int?,
  val currentMicroAmps: Long? = null,
  val voltageMilliVolts: Int? = null,
  val temperatureDeciCelsius: Int? = null,
  val chargeCounterMicroAh: Long? = null,
  val powerSource: PowerSource = PowerSource.UNKNOWN,
  val chargeState: ChargeState = ChargeState.UNKNOWN,
  val isScreenOn: Boolean = false,
  val systemRemainingTimeMs: Long? = null,
  val profileId: String? = null,
)

data class ChargeSegment(
  val id: String,
  val sessionId: String,
  val startLevelPercent: Int,
  val endLevelPercent: Int,
  val durationMs: Long,
  val startTimestampEpochMs: Long,
  val endTimestampEpochMs: Long,
  val powerSource: PowerSource,
  val profileId: String?,
  val meanTemperatureDeciCelsius: Double?,
  val screenOnFraction: Double,
  val sampleCount: Int,
  val interpolatedBoundaryCount: Int = 0,
)

enum class EtaStatus {
  ESTIMATING, TARGET_REACHED, SYSTEM_FULL, NOT_PLUGGED,
  PAUSED, LEARNING, DATA_UNAVAILABLE
}
enum class EtaSource { NONE, LEARNED, SYSTEM }
enum class PredictionTarget { TARGET_LEVEL, SYSTEM_FULL }
enum class Confidence { NONE, LOW, MEDIUM, HIGH }

data class EtaPrediction(
  val status: EtaStatus,
  val source: EtaSource = EtaSource.NONE,
  val target: PredictionTarget = PredictionTarget.TARGET_LEVEL,
  val targetPercent: Int = 100,
  val remainingTimeMs: Long? = null,
  val lowerBoundMs: Long? = null,
  val upperBoundMs: Long? = null,
  val confidence: Confidence = Confidence.NONE,
  val observedSegmentCount: Int = 0,
  val observedSessionCount: Int = 0,
  val coveredRemainingPercent: Double = 0.0,
)

data class ObservationResult(
  val segmentsAdded: List<ChargeSegment>,
  val prediction: EtaPrediction,
)

class SegmentRecorder(config: RecorderConfig = RecorderConfig()) {
  fun onReading(reading: BatteryReading): List<ChargeSegment>
  fun reset()
}

class EtaEngine(
  initialSegments: List<ChargeSegment> = emptyList(),
  recorderConfig: RecorderConfig = RecorderConfig(),
) {
  fun record(reading: BatteryReading, targetPercent: Int = 100): ObservationResult
  fun predict(reading: BatteryReading, targetPercent: Int = 100): EtaPrediction
  fun snapshotSegments(): List<ChargeSegment>
  fun clearHistory()
}
```

## 语义

- 电流单位 µA，按 Android 约定正数为净流入。core 不取绝对值、不补造缺失值；app 可在显式校准后传入规范化值，并另存 raw 原始值。瞬时非正电流不单独判定暂停，首版不做电流外推。
- `PowerSource.UNKNOWN` 表示电源来源采集不可用，不能当作已确认接电；不训练，预测状态为 DATA_UNAVAILABLE。NONE 为确认未插电。
- 对“系统仍报告 CHARGING，但重负载导致净放电”的情况，`record()` 要求至少3次有效负电流读数、跨越至少90秒，且期间电量及可比较的有效电荷计数均未增长，才临时返回 PAUSED、撤下 ETA，并丢弃当前未完成训练区间。不改写原始读数或系统充电状态。
- 单次负电流不触发；正电流或观测到 SOC/电荷计数增长会解除。0、缺失或异常电流也会断开证据并撤回该推断（不把撤回称为确认恢复）；缺少电流本身不会阻止正常历史/系统预测。长缺口、电源/profile变化、重启/时钟异常会重置证据。
- 持续净放电检测只由顺序 `record()` 更新。`predict()` 仅将检测结果用于与最近一次 record 完全相同的观测快照，不能把较晚的暂停状态泄漏到更早的回放查询。恢复一个历史时刻的完整运行状态应从头按时间顺序 record，而不是用未来模型查询过去读数。
- 5% 区间；初次读数所在的未完整区间不训练。只有观察到后续两个边界才能形成训练样本；边界在小幅电量跨越时可按相邻采样线性插值并保留标记。
- 拔电/暂停/电量下降/长采样缺口/电源类型或 profile 变化会丢弃当前未完成区间。已经完成的区间仍保留。
- `record()` 先记录截至该读数已完成的区间，再给出截至此刻的预测；持久化 `segmentsAdded`。启动时用数据库已保存的 segments 重建。
- `predict()` 只读，不更改模型；按 `endTimestampEpochMs <= reading.timestampEpochMs` 排除未来历史，方便时间顺序回放。建议回放时新建 engine 后按顺序调用 record。
- 历史只在剩余每个区间都有覆盖时给出 learned ETA；不足则尝试有效系统 ETA，否则 LEARNING。不会凭早期快充速度编造尾段。
- 系统 ETA 仅允许在目标 100%、状态 CHARGING 时使用，`source=SYSTEM`、`target=SYSTEM_FULL`，不是已校准的“达到显示100%时间”。目标80/90不能按比例缩放系统 ETA。
- 目标已达到时 `status=TARGET_REACHED`，即便系统还在 CHARGING；真正收到 FULL 时 `status=SYSTEM_FULL`。app 应据此区分“达到100%”与“系统报告充满”。
- lower/upper 首版仅为经验离散范围（非统计保证），数据不足可为 null。confidence 为启发式可靠性提示，不是准确率。
- app 将枚举映射为中文。只在 `status=ESTIMATING` 时显示分钟；LEARNING/PAUSED/不可用不能显示0分钟。

## 验证

JUnit 4.13.2，执行 `./gradlew :core:test`（由根项目提供 Gradle wrapper 与构建配置）。覆盖部分会话学习、区间隔离、系统来源/目标语义、回放未来过滤、缺失覆盖与重复数据。
