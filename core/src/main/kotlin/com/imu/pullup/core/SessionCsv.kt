package com.imu.pullup.core

import java.io.File
import java.io.Reader
import java.io.Writer

/** Numeric CSV, UTF-8. Empty vision cells mean missing values. Use one writer
 * per session, include the calibration hang and preserve callback order. */
class SessionCsv(private val out: Writer) {
    init { out.write("$HEADER\n") }

    /** Append an IMU row. Caller owns and closes the writer. */
    fun write(sample: ImuSample) {
        require(sample.valid())
        val values = sample.accG + sample.gyroDps + sample.angleDeg
        out.write("imu,${sample.tNanos},${values.joinToString(",")},,,,,,,\n")
    }

    /** Append a pose row, including partial frames. */
    fun write(features: VisionFeatures) = with(features) {
        fun finite(v: Float?) = v?.takeIf(Float::isFinite)
        val distance = finite(noseToBarNorm)
        val fields = listOf(chinAboveBar.takeIf { distance != null }, distance, finite(elbowAngleDeg),
            finite(shoulderTiltDeg), finite(gripWidthRatio), if (distance == null) 0f else finite(confidence) ?: 0f,
            finite(imageWidth))
        out.write("vision,$tNanos,,,,,,,,,,${fields.joinToString(",") { it?.toString().orEmpty() }}\n")
    }

    /** Record each external advanceTime in callback order. */
    fun writeTime(tNanos: Long) = out.write("time,$tNanos" + ",".repeat(16) + "\n")

    companion object {
        private const val LEGACY = "type,tNanos,axG,ayG,azG,gxDps,gyDps,gzDps,rollDeg,pitchDeg,yawDeg," +
            "chinAboveBar,noseToBarNorm,elbowAngleDeg,shoulderTiltDeg,gripWidthRatio,confidence"

        private const val HEADER = "$LEGACY,imageWidth"

        /** Stream rows in recorded order without closing [input]. Malformed rows fail with line number. */
        fun read(input: Reader, onImu: (ImuSample) -> Unit, onVision: (VisionFeatures) -> Unit) {
            read(input, onImu, onVision) {}
        }

        fun read(input: Reader, onImu: (ImuSample) -> Unit, onVision: (VisionFeatures) -> Unit,
                 onTime: (Long) -> Unit) {
            val reader = input.buffered()
            val columns = when (reader.readLine()) {
                HEADER -> 18
                LEGACY -> 17
                else -> throw IllegalArgumentException("Invalid session header")
            }
            var line = 1
            while (true) {
                val row = reader.readLine() ?: break
                line++
                val fields = row.split(',')
                fun invalid(): Nothing = throw IllegalArgumentException("Invalid session row $line")
                if (fields.size != columns) invalid()
                val t = fields[1].toLongOrNull() ?: invalid()
                fun number(i: Int) = fields[i].toFloatOrNull()?.takeIf { it.isFinite() } ?: invalid()
                fun optional(i: Int) = if (fields[i].isEmpty()) null else number(i)
                fun triple(i: Int) = FloatArray(3) { number(i + it) }
                when (fields[0]) {
                    "time" -> onTime(t)
                    "imu" -> onImu(ImuSample(t, triple(2), triple(5), triple(8)))
                    "vision" -> {
                        val chin = fields[11].takeIf { it.isNotEmpty() }?.let { it.toBooleanStrictOrNull() ?: invalid() }
                        onVision(VisionFeatures(t, chin, optional(12), optional(13), optional(14), optional(15), number(16),
                            if (columns == 18) optional(17) else null))
                    }
                    else -> invalid()
                }
            }
        }
    }
}

/** Replay with the same config and initial calibration as live capture. */
object ReplayRunner {
    /** Feed the original timestamps without wall-clock delays and flush pending reps. */
    fun run(file: File, engine: RepEngine) {
        file.bufferedReader().use { SessionCsv.read(it, engine::onImu, engine::onVision, engine::advanceTime) }
        engine.flush()
    }
}
