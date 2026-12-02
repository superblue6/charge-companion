# Android app integration API

All classes use package `io.github.superblue6.chargecompanion` plus the folder suffix below. Plain Android Views, no AndroidX dependency.

Debug builds use application ID `io.github.superblue6.chargecompanion.debug` and version suffix `-dev` so they can coexist with the original app. The original app installed on this device has a different signing certificate and is not overwritten by the local debug build.

## Settings (`data`)

`AppSettings(context).read(): MonitorSettings`; `save(settings: MonitorSettings)` writes a complete immutable settings object.

`MonitorSettings` fields (defaults):

- `targetPercent: Int = 100` (50..100)
- `invertCurrent: Boolean = false` (the Xiaomi `25019PNF3C` device default is calibrated to `true`; an explicit saved choice wins, and raw signed current is always preserved separately)
- `iconMode: String = "both"` (`both`, `current`, `eta`; the legacy `current` key now selects charge rate in mAh/minute)
- `enableLiveUpdates: Boolean = true` (attempt only on API 36+, system decides promotion)
- `resumeOnBoot: Boolean = false`
- `screenOnIntervalSeconds: Int = 5` (2..60)
- `screenOffIntervalSeconds: Int = 30` (15..60; core rejects gaps over 120 seconds)
- `chargerProfile: String = "default"` (user label; not an automatically identified charger)
- `batteryCapacityMah: Int = 0` (0 means automatic estimation; explicit values 1000..20,000 mAh; Xiaomi `25019PNF3C` defaults to 6000 mAh)

The service reads changes on each sample or battery event; call `MonitorService.refresh(context)` to apply immediately while already running.

## Monitoring (`service`)

- `MonitorService.start(context)` — call from visible user action after explaining notification permission; may throw if Android disallows a background start.
- `MonitorService.stop(context)` — stop and close active session, detach foreground notification.
- `MonitorService.refresh(context)` — notify the running service of settings changes; does not start an inactive service.
- `MonitorService.isRunning: Boolean` — in-process runtime state, not a guarantee against OS termination.

Foreground notification stays visible in standby; no periodic sampling occurs when unplugged. Plugged-in samples default to 5 seconds screen on, 30 seconds screen off. No wake lock: sleep gaps are recorded and excluded from learned segments by core. Optional boot receiver respects `resumeOnBoot` and the last explicitly enabled monitoring state.

## Current UI (`data`)

`AppRuntime.latest: LiveSnapshot?` is volatile. UI may poll using a 2-second Handler. `BatteryReader(context).read(settings)` can obtain a one-off `RawBatteryReading` when monitoring is off.

`LiveSnapshot` fields:

- `reading: io.github.superblue6.chargecompanion.core.BatteryReading`
- `rawCurrentMicroAmps: Long?`
- `prediction: io.github.superblue6.chargecompanion.core.EtaPrediction?`
- `sessionId: Long?`
- `statusText: String` (Chinese status line)
- `notificationMode: String` (Chinese diagnostic text; includes ordinary notification, system promotion result, or disabled notification permission)
- `samplingGapMs: Long?` (actual monotonic delta only when strictly greater than 120,000 ms, matching core's excluded-gap threshold; smaller scheduling delays remain real elapsed observations)
- `errorMessage: String?`
- `chargeRate: io.github.superblue6.chargecompanion.core.ChargeRate?`

`RawBatteryReading` contains `reading` and `rawCurrentMicroAmps`.

`chargeRate` is the signed battery-side rate in µAh/minute; the main display and numeric notifications divide by 1000 to show mAh/minute. `CHARGE_COUNTER` uses a 15-second-or-longer interval within the last 60 seconds, otherwise `CURRENT` converts calibrated µA by dividing by 60. Non-charging or unavailable rates are null. This is net charge flow, not charger-input current or power.

`BatteryReader` supplies `reading.batteryCapacityMicroAh` from the configured full capacity, or estimates it from charge counter and SOC only at 20..95%. ETA prefers complete learned history, then an applicable system full estimate, then a separately labelled `CAPACITY` approximation using positive net current. Capacity estimates have low confidence and no empirical bounds; they do not create learned segments.

## History (`data`)

`BatteryStore.get(context)` returns application-context singleton SQLite store.

- `listSessions(limit: Int = 100): List<SessionSummary>`
- `getSamples(sessionId: Long, limit: Int = 5000): List<StoredSample>`
- `getRecentSamples(sessionId: Long, limit: Int = 150): List<StoredSample>` — newest samples returned in chronological order, used by the live chart even in long sessions.
- `summary(): HistorySummary`
- `exportCsv(destination: OutputStream)` — UTF-8 CSV with BOM and a header, all real samples; write via ACTION_CREATE_DOCUMENT stream from UI, preferably on a worker thread.

`SessionSummary`: `id:Long`, `startedAtMs:Long`, `endedAtMs:Long?`, `startPercent:Int?`, `endPercent:Int?`, `source:String`, `profileId:String`, `sampleCount:Int`, `completed:Boolean`, `endReason:String?`.

`HistorySummary`: `sessionCount:Int`, `sampleCount:Int`, `segmentCount:Int`.

`StoredSample`: `id:Long`, `sessionId:Long`, `reading:BatteryReading`, `rawCurrentMicroAmps:Long?`, `etaMs:Long?`, `etaLowMs:Long?`, `etaHighMs:Long?`, `estimateSource:String`, `gapMs:Long?`.

Core API details are in `core/CORE_API.md`. No model values should be interpreted as measured charger-input current or power.
