package io.github.superblue6.chargecompanion.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import io.github.superblue6.chargecompanion.core.BatteryReading
import io.github.superblue6.chargecompanion.core.ChargeSegment
import io.github.superblue6.chargecompanion.core.ChargeState
import io.github.superblue6.chargecompanion.core.EtaEngine
import io.github.superblue6.chargecompanion.core.PowerSource
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.io.OutputStreamWriter

/** One local database; no telemetry, external storage permission, or network dependency. */
class BatteryStore private constructor(private val owner: Context) : SQLiteOpenHelper(owner, "charging.db", null, 2) {
    init {
        setWriteAheadLoggingEnabled(true)
    }

    companion object {
        private val SESSION_BACKUP_COLUMNS = listOf("started_at", "ended_at", "start_percent", "end_percent",
            "source", "profile_id", "completed", "end_reason")
        private val SAMPLE_BACKUP_COLUMNS = listOf("timestamp_ms", "elapsed_ms", "level_percent", "raw_current_ua",
            "current_ua", "voltage_mv", "temperature_dc", "charge_counter_uah", "capacity_uah", "power_source",
            "charge_state", "screen_on", "profile_id", "system_eta_ms", "eta_ms", "eta_low_ms", "eta_high_ms",
            "eta_source", "eta_status", "eta_target_kind", "target_percent", "confidence", "gap_ms",
            "charge_rate_uah_min", "rate_source")
        @Volatile private var instance: BatteryStore? = null
        fun get(context: Context): BatteryStore {
            val application = context.applicationContext
            instance?.takeIf { it.owner === application }?.let { return it }
            return synchronized(this) {
                instance?.takeIf { it.owner === application } ?: BatteryStore(application).also { instance = it }
            }
        }
    }

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE sessions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                started_at INTEGER NOT NULL, ended_at INTEGER,
                start_percent INTEGER, end_percent INTEGER,
                source TEXT NOT NULL, profile_id TEXT NOT NULL,
                sample_count INTEGER NOT NULL DEFAULT 0,
                completed INTEGER NOT NULL DEFAULT 0, end_reason TEXT
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE samples (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                session_id INTEGER NOT NULL REFERENCES sessions(id) ON DELETE CASCADE,
                timestamp_ms INTEGER NOT NULL, elapsed_ms INTEGER NOT NULL,
                level_percent INTEGER, raw_current_ua INTEGER, current_ua INTEGER,
                voltage_mv INTEGER, temperature_dc INTEGER, charge_counter_uah INTEGER, capacity_uah INTEGER,
                power_source TEXT NOT NULL, charge_state TEXT NOT NULL,
                screen_on INTEGER NOT NULL, profile_id TEXT, system_eta_ms INTEGER,
                eta_ms INTEGER, eta_low_ms INTEGER, eta_high_ms INTEGER,
                eta_source TEXT NOT NULL, eta_status TEXT NOT NULL,
                eta_target_kind TEXT NOT NULL, target_percent INTEGER NOT NULL,
                confidence TEXT NOT NULL, gap_ms INTEGER, charge_rate_uah_min REAL, rate_source TEXT,
                UNIQUE(session_id, elapsed_ms)
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX samples_session_time ON samples(session_id, elapsed_ms)")
        db.execSQL("CREATE INDEX samples_wall_time ON samples(timestamp_ms)")
        db.execSQL("CREATE TABLE segments (id TEXT PRIMARY KEY, end_timestamp_ms INTEGER NOT NULL, payload TEXT NOT NULL)")
        db.execSQL("CREATE INDEX segments_end_time ON segments(end_timestamp_ms)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE samples ADD COLUMN capacity_uah INTEGER")
            db.execSQL("ALTER TABLE samples ADD COLUMN charge_rate_uah_min REAL")
            db.execSQL("ALTER TABLE samples ADD COLUMN rate_source TEXT")
        }
    }

    fun beginSession(reading: BatteryReading): Long {
        val values = ContentValues().apply {
            put("started_at", reading.timestampEpochMs)
            put("start_percent", reading.levelPercent)
            put("end_percent", reading.levelPercent)
            put("source", reading.powerSource.name)
            put("profile_id", reading.profileId ?: "default")
        }
        return writableDatabase.insertOrThrow("sessions", null, values)
    }

    fun closeSession(id: Long, reading: BatteryReading?, reason: String, completed: Boolean = false) {
        val values = ContentValues().apply {
            put("ended_at", reading?.timestampEpochMs ?: System.currentTimeMillis())
            if (reading?.levelPercent != null) put("end_percent", reading.levelPercent)
            put("completed", if (completed) 1 else 0)
            put("end_reason", reason)
        }
        writableDatabase.update("sessions", values, "id = ? AND ended_at IS NULL", arrayOf(id.toString()))
    }

    /** A dead process must not turn an unobserved interval into a completed charging session. */
    fun closeInterruptedSessions() {
        writableDatabase.execSQL("""
            UPDATE sessions SET
              ended_at = COALESCE((SELECT MAX(timestamp_ms) FROM samples WHERE samples.session_id = sessions.id), started_at),
              end_reason = 'process_interrupted', completed = 0
            WHERE ended_at IS NULL
        """.trimIndent())
    }

    fun recordSample(sessionId: Long, snapshot: LiveSnapshot, segments: List<ChargeSegment>) {
        val reading = snapshot.reading
        val estimate = snapshot.prediction
        val values = ContentValues().apply {
            put("session_id", sessionId)
            put("timestamp_ms", reading.timestampEpochMs)
            put("elapsed_ms", reading.elapsedRealtimeMs)
            put("level_percent", reading.levelPercent)
            put("raw_current_ua", snapshot.rawCurrentMicroAmps)
            put("current_ua", reading.currentMicroAmps)
            put("voltage_mv", reading.voltageMilliVolts)
            put("temperature_dc", reading.temperatureDeciCelsius)
            put("charge_counter_uah", reading.chargeCounterMicroAh)
            put("capacity_uah", reading.batteryCapacityMicroAh)
            put("power_source", reading.powerSource.name)
            put("charge_state", reading.chargeState.name)
            put("screen_on", if (reading.isScreenOn) 1 else 0)
            put("profile_id", reading.profileId)
            put("system_eta_ms", reading.systemRemainingTimeMs)
            put("eta_ms", estimate?.remainingTimeMs)
            put("eta_low_ms", estimate?.lowerBoundMs)
            put("eta_high_ms", estimate?.upperBoundMs)
            put("eta_source", estimate?.source?.name ?: "NONE")
            put("eta_status", estimate?.status?.name ?: "DATA_UNAVAILABLE")
            put("eta_target_kind", estimate?.target?.name ?: "TARGET_LEVEL")
            put("target_percent", estimate?.targetPercent ?: 100)
            put("confidence", estimate?.confidence?.name ?: "NONE")
            put("gap_ms", snapshot.samplingGapMs)
            put("charge_rate_uah_min", snapshot.chargeRate?.microAhPerMinute)
            put("rate_source", snapshot.chargeRate?.source?.name)
        }
        val db = writableDatabase
        db.beginTransaction()
        try {
            val sampleId = db.insertWithOnConflict("samples", null, values, SQLiteDatabase.CONFLICT_IGNORE)
            if (sampleId != -1L) {
                db.execSQL("UPDATE sessions SET sample_count = sample_count + 1, end_percent = ? WHERE id = ?", arrayOf<Any?>(reading.levelPercent, sessionId))
            }
            for (segment in segments) {
                val segmentValues = ContentValues().apply {
                    put("id", segment.id)
                    put("end_timestamp_ms", segment.endTimestampEpochMs)
                    put("payload", segmentToJson(segment).toString())
                }
                db.insertWithOnConflict("segments", null, segmentValues, SQLiteDatabase.CONFLICT_IGNORE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun loadSegments(): List<ChargeSegment> = buildList {
        readableDatabase.rawQuery("SELECT payload FROM segments ORDER BY end_timestamp_ms, id", null).use { cursor ->
            while (cursor.moveToNext()) {
                // A damaged row must not prevent opening all of the user's history.
                runCatching { segmentFromJson(JSONObject(cursor.getString(0))) }.getOrNull()?.let { add(it) }
            }
        }
    }

    fun listSessions(limit: Int = 100): List<SessionSummary> = buildList {
        readableDatabase.query("sessions", null, null, null, null, null, "started_at DESC, id DESC", limit.coerceIn(1, 10_000).toString()).use { cursor ->
            while (cursor.moveToNext()) add(SessionSummary(
                id = cursor.long("id"), startedAtMs = cursor.long("started_at"), endedAtMs = cursor.nullLong("ended_at"),
                startPercent = cursor.nullInt("start_percent"), endPercent = cursor.nullInt("end_percent"),
                source = cursor.string("source"), profileId = cursor.string("profile_id"), sampleCount = cursor.int("sample_count"),
                completed = cursor.int("completed") == 1, endReason = cursor.nullString("end_reason")
            ))
        }
    }

    fun getSamples(sessionId: Long, limit: Int = 5000): List<StoredSample> = buildList {
        readableDatabase.query("samples", null, "session_id = ?", arrayOf(sessionId.toString()), null, null, "elapsed_ms ASC", limit.coerceIn(1, 100_000).toString()).use { cursor ->
            while (cursor.moveToNext()) add(cursor.toSample())
        }
    }

    /** Query the tail in SQLite so long sessions keep showing their newest observations. */
    fun getRecentSamples(sessionId: Long, limit: Int = 150): List<StoredSample> = buildList {
        readableDatabase.query("samples", null, "session_id = ?", arrayOf(sessionId.toString()), null, null, "elapsed_ms DESC", limit.coerceIn(1, 100_000).toString()).use { cursor ->
            while (cursor.moveToNext()) add(cursor.toSample())
        }
    }.asReversed()

    fun summary(): HistorySummary {
        fun count(table: String): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM $table", null).use { c ->
            c.moveToFirst(); c.getInt(0)
        }
        return HistorySummary(count("sessions"), count("samples"), count("segments"))
    }

    /** Merge a versioned history backup without overwriting local sessions or readings. */
    fun importHistory(input: InputStream): HistorySummary {
        val limit = 16 * 1024 * 1024
        val bytes = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val size = input.read(buffer)
            if (size < 0) break
            require(bytes.size() + size <= limit) { "历史备份文件过大" }
            bytes.write(buffer, 0, size)
        }
        val backup = JSONObject(bytes.toString("UTF-8"))
        require(backup.getString("format") == "charge-companion-history-v1") { "历史备份格式不受支持" }
        val sessions = backup.getJSONArray("sessions")
        val samples = backup.getJSONArray("samples")
        val rawSegments = backup.getJSONArray("segments")
        val segments = EtaEngine(List(rawSegments.length()) { segmentFromJson(rawSegments.getJSONObject(it)) }).snapshotSegments()
        val sessionIds = mutableMapOf<Long, Long>()
        val updatedSessions = mutableSetOf<Long>()
        var addedSessions = 0
        var addedSamples = 0
        var addedSegments = 0
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (index in 0 until sessions.length()) {
                val row = sessions.getJSONObject(index)
                val sourceId = row.getLong("id")
                val startedAt = row.getLong("started_at")
                val source = PowerSource.valueOf(row.getString("source"))
                val profile = row.getString("profile_id")
                require(sourceId !in sessionIds && startedAt > 0 && source !in setOf(PowerSource.NONE, PowerSource.UNKNOWN))
                val existing = db.rawQuery(
                    "SELECT id FROM sessions WHERE started_at = ? AND source = ? AND profile_id = ? ORDER BY id LIMIT 1",
                    arrayOf(startedAt.toString(), source.name, profile),
                ).use { if (it.moveToFirst()) it.getLong(0) else null }
                val localId = existing ?: db.insertOrThrow("sessions", null, row.backupValues(SESSION_BACKUP_COLUMNS).apply {
                    put("sample_count", 0)
                    if (row.isNull("ended_at")) {
                        put("ended_at", startedAt)
                        put("completed", 0)
                        put("end_reason", "process_interrupted")
                    }
                }).also { addedSessions++ }
                sessionIds[sourceId] = localId
            }
            for (index in 0 until samples.length()) {
                val row = samples.getJSONObject(index)
                val sessionId = requireNotNull(sessionIds[row.getLong("session_id")])
                require(row.getLong("timestamp_ms") > 0 && row.getLong("elapsed_ms") >= 0)
                require(row.isNull("level_percent") || row.getInt("level_percent") in 0..100)
                PowerSource.valueOf(row.getString("power_source"))
                ChargeState.valueOf(row.getString("charge_state"))
                val values = row.backupValues(SAMPLE_BACKUP_COLUMNS).apply { put("session_id", sessionId) }
                if (db.insertWithOnConflict("samples", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L) {
                    addedSamples++
                    updatedSessions += sessionId
                }
            }
            for (sessionId in updatedSessions) {
                db.execSQL("UPDATE sessions SET sample_count = (SELECT COUNT(*) FROM samples WHERE session_id = ?) WHERE id = ?",
                    arrayOf(sessionId, sessionId))
            }
            for (segment in segments) {
                val values = ContentValues().apply {
                    put("id", segment.id)
                    put("end_timestamp_ms", segment.endTimestampEpochMs)
                    put("payload", segmentToJson(segment).toString())
                }
                if (db.insertWithOnConflict("segments", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L) addedSegments++
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return HistorySummary(addedSessions, addedSamples, addedSegments)
    }

    private fun JSONObject.backupValues(columns: List<String>) = ContentValues().apply {
        for (column in columns) {
            when (val value = this@backupValues.get(column)) {
                JSONObject.NULL -> putNull(column)
                is Int -> put(column, value)
                is Long -> put(column, value)
                is Double -> put(column, value)
                is String -> put(column, value)
                else -> error("无法读取备份字段：$column")
            }
        }
    }

    /** Caller owns the stream. Numeric current columns retain signs and original units. */
    fun exportCsv(destination: OutputStream) {
        val writer = OutputStreamWriter(destination, Charsets.UTF_8)
        writer.write("\uFEFF")
        val columns = listOf(
            "id", "session_id", "timestamp_ms", "elapsed_ms", "level_percent", "raw_current_ua", "current_ua",
            "voltage_mv", "temperature_dc", "charge_counter_uah", "capacity_uah", "power_source", "charge_state", "screen_on", "profile_id",
            "system_eta_ms", "eta_ms", "eta_low_ms", "eta_high_ms", "eta_source", "eta_status", "eta_target_kind", "target_percent", "confidence", "gap_ms", "charge_rate_uah_min", "rate_source"
        )
        writer.write(columns.joinToString(",") + "\r\n")
        readableDatabase.query("samples", columns.toTypedArray(), null, null, null, null, "timestamp_ms ASC, id ASC").use { cursor ->
            while (cursor.moveToNext()) {
                val row = columns.indices.map { index ->
                    if (cursor.isNull(index)) "" else {
                        val value = cursor.getString(index)
                        // User supplied profile names are quoted and formula-neutralized for spreadsheets.
                        val safe = if (columns[index] == "profile_id" && value.firstOrNull() in listOf('=', '+', '-', '@', '\t', '\r')) "'$value" else value
                        "\"${safe.replace("\"", "\"\"")}\""
                    }
                }
                writer.write(row.joinToString(",") + "\r\n")
            }
        }
        writer.flush()
    }

    private fun Cursor.toSample() = StoredSample(
        id = long("id"), sessionId = long("session_id"),
        reading = BatteryReading(
            elapsedRealtimeMs = long("elapsed_ms"), timestampEpochMs = long("timestamp_ms"), levelPercent = nullInt("level_percent"),
            currentMicroAmps = nullLong("current_ua"), voltageMilliVolts = nullInt("voltage_mv"), temperatureDeciCelsius = nullInt("temperature_dc"),
            chargeCounterMicroAh = nullLong("charge_counter_uah"), powerSource = PowerSource.valueOf(string("power_source")),
            chargeState = ChargeState.valueOf(string("charge_state")), isScreenOn = int("screen_on") == 1,
            systemRemainingTimeMs = nullLong("system_eta_ms"), profileId = nullString("profile_id"),
            batteryCapacityMicroAh = nullLong("capacity_uah")
        ),
        rawCurrentMicroAmps = nullLong("raw_current_ua"), etaMs = nullLong("eta_ms"), etaLowMs = nullLong("eta_low_ms"),
        etaHighMs = nullLong("eta_high_ms"), estimateSource = string("eta_source"), gapMs = nullLong("gap_ms")
    )

    private fun segmentToJson(segment: ChargeSegment) = JSONObject().apply {
        put("id", segment.id); put("sessionId", segment.sessionId)
        put("startLevelPercent", segment.startLevelPercent); put("endLevelPercent", segment.endLevelPercent)
        put("durationMs", segment.durationMs); put("startTimestampEpochMs", segment.startTimestampEpochMs)
        put("endTimestampEpochMs", segment.endTimestampEpochMs); put("powerSource", segment.powerSource.name)
        put("profileId", segment.profileId ?: JSONObject.NULL)
        put("meanTemperatureDeciCelsius", segment.meanTemperatureDeciCelsius ?: JSONObject.NULL)
        put("screenOnFraction", segment.screenOnFraction); put("sampleCount", segment.sampleCount)
        put("interpolatedBoundaryCount", segment.interpolatedBoundaryCount)
    }

    private fun segmentFromJson(json: JSONObject) = ChargeSegment(
        id = json.getString("id"), sessionId = json.getString("sessionId"), startLevelPercent = json.getInt("startLevelPercent"),
        endLevelPercent = json.getInt("endLevelPercent"), durationMs = json.getLong("durationMs"),
        startTimestampEpochMs = json.getLong("startTimestampEpochMs"), endTimestampEpochMs = json.getLong("endTimestampEpochMs"),
        powerSource = PowerSource.valueOf(json.getString("powerSource")), profileId = if (json.isNull("profileId")) null else json.getString("profileId"),
        meanTemperatureDeciCelsius = if (json.isNull("meanTemperatureDeciCelsius")) null else json.getDouble("meanTemperatureDeciCelsius"),
        screenOnFraction = json.getDouble("screenOnFraction"), sampleCount = json.getInt("sampleCount"),
        interpolatedBoundaryCount = json.optInt("interpolatedBoundaryCount", 0)
    )

    private fun Cursor.long(name: String) = getLong(getColumnIndexOrThrow(name))
    private fun Cursor.int(name: String) = getInt(getColumnIndexOrThrow(name))
    private fun Cursor.string(name: String): String = getString(getColumnIndexOrThrow(name))
    private fun Cursor.nullLong(name: String): Long? = getColumnIndexOrThrow(name).let { if (isNull(it)) null else getLong(it) }
    private fun Cursor.nullInt(name: String): Int? = getColumnIndexOrThrow(name).let { if (isNull(it)) null else getInt(it) }
    private fun Cursor.nullString(name: String): String? = getColumnIndexOrThrow(name).let { if (isNull(it)) null else getString(it) }
}
