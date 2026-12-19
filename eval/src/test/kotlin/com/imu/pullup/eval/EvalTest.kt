package com.imu.pullup.eval

import com.imu.pullup.core.*
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.math.sqrt
import kotlin.test.*

private const val SETS = "session,set,planned_reps,actual_reps,rpe,to_failure,subject,notes\n"
private const val FORMS = "session,set,rep_index,form_label,notes\n"

private class Fixture(val root: File) {
    val sessions = root.resolve("sessions").apply { mkdir() }
    val labels = root.resolve("labels").apply { mkdir() }
    val out = root.resolve("out")
    val args = arrayOf(sessions.path, labels.path, out.path)

    fun label(sets: String, forms: String = "") {
        labels.resolve("sets.csv").writeText(SETS + sets)
        labels.resolve("reps.csv").writeText(FORMS + forms)
    }

    fun session(name: String, sets: Int = 1, imu: Boolean = true, vision: Boolean = true): File {
        val dir = sessions.resolve(name).apply { mkdir() }
        dir.resolve("meta.json").writeText("""{"device":"a\"b","configOutputHz":"99.5"}""")
        dir.resolve("events.csv").writeText("tNanos,type,detail\n3,rep,\"index=8,\nsource=仅视觉\"\n")
        dir.resolve("reps.csv").writeText(
            "index,concentricSec,eccentricSec,velocityMps,romCm,source,alerts,confidence\n" +
                "8,1,1,0.4,40,仅视觉,,0.5\n"
        )
        dir.resolve("imu.csv").bufferedWriter().use { writer ->
            val csv = SessionCsv(writer)
            var tick = 0
            fun frame(height: Double = 0.0, acceleration: Double = 0.0, swing: Float = 0f) {
                val time = tick * 10_000_000L
                if (imu) csv.write(ImuSample(time, floatArrayOf(0f, 0f, (1 + acceleration / 9.80665).toFloat()),
                    floatArrayOf(swing, 0f, 0f), FloatArray(3)))
                if (vision && tick % 4 == 0) csv.write(VisionFeatures(time, null,
                    (0.65 - height / 0.4).toFloat(), null, null, null, 1f))
                tick++
            }
            repeat(260) { frame() }
            repeat(sets) { set ->
                if (set > 0) repeat(800) { frame() }
                repeat(4) { rep ->
                    // Smooth quintic motion. Final rep is slower and has excess swing.
                    val ticks = if (rep == 3) 180 else 120
                    val duration = ticks / 100.0
                    repeat(2 * ticks) { j ->
                        val u = (j % ticks + 0.5) / ticks
                        val displacement = if (j < ticks) 0.4 else -0.4
                        val h = u * u * u * (10 - 15 * u + 6 * u * u)
                        val a = 60 * u * (1 - u) * (1 - 2 * u) / (duration * duration)
                        frame((if (j < ticks) 0.0 else 0.4) + displacement * h, displacement * a,
                            if (rep == 3) 30f else 1f)
                    }
                    repeat(45) { frame() }
                }
            }
        }
        return dir
    }

    fun failure(file: String, line: Int) {
        val messages = mutableListOf<String>()
        assertEquals(2, runCli(args, messages::add))
        assertContains(messages.single(), "$file 第 $line 行")
        assertFalse(out.exists())
    }
}

private fun fixture(block: Fixture.() -> Unit) {
    val root = createTempDirectory("pullup-eval-").toFile()
    try {
        Fixture(root).block()
    } finally {
        root.deleteRecursively()
    }
}

class EvalTest {
    @Test fun replayAndCounting() = fixture {
        session("a", 2)
        session("b")
        label("a,1,4,2,8,1,\"甲,乙\",\"引号\"\"和\n换行\"\na,2,4,5,6,0,\"甲,乙\",\nb,1,4,4,5,0,,\n")
        val results = evaluate(sessions, labels, out)
        val stats = summarize(results)
        assertEquals(6, stats.size)
        for ((mode, source) in mapOf(Mode.FUSED to Source.CONFIRMED,
            Mode.IMU_ONLY to Source.IMU_ONLY, Mode.VISION_ONLY to Source.VISION_ONLY)) {
            val sets = results.filter { it.mode == mode }
            assertEquals(listOf(2, -1, 0), sets.map { it.error }, mode.name)
            assertTrue(sets.all { it.hz == 99.5 && it.count(source) == 4 })
            val overall = stats.single { it.mode == mode && it.subject == null }
            assertEquals(3L, overall.n)
            assertEquals(1.0, overall.mae)
            assertEquals(1.0 / 3, overall.exact)
            assertEquals(2.0 / 3, overall.within)
            assertEquals(2L, overall.over)
            assertEquals(1L, overall.under)
            assertEquals(SetKey("a", 1), overall.large.single().key)
            assertEquals(1.0, overall.share(source))
            assertEquals(1.5, stats.single { it.mode == mode && it.subject == "甲,乙" }.mae)
            assertEquals(3, overall.fatigueN)
            assertTrue(overall.failure.single() > 0)
            assertEquals(2, overall.other.size)
        }
        assertEquals(setOf("counting.csv", "alerts.csv", "fatigue.csv", "per_set.csv", "summary.md"),
            out.list()!!.toSet())
        assertContains(out.resolve("per_set.csv").readText(), "fused,a,1,\"甲,乙\",99.5,2,4,2,")
        assertContains(out.resolve("summary.md").readText(), "相关系数没有解释意义")
        assertContains(out.resolve("counting.csv").readText(), "overall,,fused,3,1.0,")
    }

    @Test fun alertsRespectSetAndSessionAndDeduplicate() = fixture {
        session("a", 2)
        session("b")
        label("a,1,4,4,7,0,,\na,2,4,4,8,1,,\nb,1,4,4,5,0,,\n",
            "a,1,4,kipping,\na,1,4,kipping,\na,1,4,twist_lean,\na,2,4,standard,\n" +
                "b,1,1,kipping,\nb,1,2,standard,\nb,1,3,kipping,\n")
        val all = summarize(evaluate(sessions, labels, out))
        val forms = all.single { it.mode == Mode.FUSED }.forms
        val k = forms.faults.getValue(AlertType.KIPPING)
        assertEquals(5L, forms.labelled)
        assertEquals(1L, k.tp)
        assertEquals(1L, k.fp)
        assertEquals(2L, k.fn)
        assertEquals(0.5, k.precision)
        assertEquals(1.0 / 3, k.recall)
        assertEquals(0.4, k.f1)
        assertEquals(1L, forms.faults.getValue(AlertType.TWIST_LEAN).fn)
        assertEquals(0.5, forms.falseRate)
        assertEquals(0L, forms.suspectedOnly)
        val imu = all.single { it.mode == Mode.IMU_ONLY }.forms
        assertEquals(1L, imu.suspectedOnly)
        assertEquals(3L, imu.faults.getValue(AlertType.KIPPING).fn)
        assertNull(imu.faults.getValue(AlertType.KIPPING).precision)
        assertContains(out.resolve("alerts.csv").readText(), "overall,,fused,KIPPING,5,2,3,1,1,2,0.5,")
    }

    @Test fun visionMissingAndWholeSetMissed() = fixture {
        session("x", vision = false).resolve("meta.json").writeText("{}")
        label("x,1,4,4,7,1,,\n", "x,1,4,kipping,\n")
        val results = evaluate(sessions, labels, out)
        assertTrue(results.all { it.hz == 100.0 })
        assertEquals(4, results.single { it.mode == Mode.FUSED }.count(Source.IMU_ONLY))
        val vision = summarize(results).single { it.mode == Mode.VISION_ONLY }
        assertEquals(-4, vision.large.single().error)
        assertEquals(1L, vision.forms.faults.getValue(AlertType.KIPPING).fn)
        assertEquals(0, vision.fatigueN)
        assertNull(vision.lossRho)
        assertNull(vision.forms.falseRate)
        assertNull(vision.share(Source.CONFIRMED))
        assertContains(out.resolve("fatigue.csv").readText(), "overall,,vision_only,0,n/a,n/a,0,n/a,0,n/a,true")
    }

    @Test fun imuMissingAndUnlabelledExtraSet() = fixture {
        session("v", 2, imu = false)
        label("v,1,4,4,7,1,,\n")
        val stats = summarize(evaluate(sessions, labels, out))
        val fused = stats.single { it.mode == Mode.FUSED }
        assertEquals(1L, fused.n)
        assertEquals(1, fused.unlabelled)
        assertEquals(8L, fused.sources[Source.VISION_ONLY])
        assertEquals(0L, stats.single { it.mode == Mode.IMU_ONLY }.reps)
    }

    @Test fun rankCorrelation() {
        val x = listOf(1.0, 2.0, 2.0, 4.0, 5.0)
        val y = listOf(1.0, 3.0, 2.0, 4.0, 5.0)
        assertEquals(sqrt(0.95), spearman(x, y)!!, 1e-12)
        assertEquals(-1.0, spearman(x, x.map { -it }))
        assertNull(spearman(x, List(5) { 1.0 }))
        assertNull(spearman(emptyList(), emptyList()))
    }

    @Test fun fatigueUsesLastUpdateAndPairedValues() {
        val sets = (1..5).map { i ->
            val detected = DetectedSet()
            detected.last = FatigueUpdate(i * 10, 60.0 - i * 10, null, 1f)
            SetResult(Mode.FUSED, SetKey("x", i), 100.0, Label(1, i.toDouble(), i > 3, ""), detected)
        }
        val stats = Stats(Mode.FUSED, null, sets)
        assertEquals(5, stats.fatigueN)
        assertEquals(1.0, stats.indexRho)
        assertEquals(-1.0, stats.lossRho)
        assertEquals(45.0, stats.failure.average())
        assertEquals(20.0, stats.other.average())
    }

    @Test fun malformedLabelAfterQuotedNote() = fixture {
        session("a", 0)
        label("a,1,4,3,7,0,,\"多行\n备注\"\na,2,4,2,11,1,,\n")
        failure("sets.csv", 4)
        label("a,1,4,3,7,0,,\n", "a,1,1,standard,\na,1,1,kipping,\n")
        failure("reps.csv", 3)
        label("a,1,4,3,7,0,,\n", "a,1,1,kipping,\"未闭合\n")
        failure("reps.csv", 2)
    }

    @Test fun malformedRecordingAndMissingFiles() = fixture {
        val dir = session("x", 0)
        label("x,1,4,4,7,1,,\n")
        val raw = dir.resolve("imu.csv")
        val line = raw.readLines().size + 1
        raw.appendText("imu,oops\n")
        failure("imu.csv", line)
        dir.resolve("events.csv").appendText("oops,rep,bad\n")
        failure("events.csv", 4)
        dir.resolve("meta.json").writeText("{\n\"configOutputHz\":\"NaN\"}")
        failure("meta.json", 2)
        labels.resolve("reps.csv").delete()
        failure("reps.csv", 1)
    }

    @Test fun zeroRepSessionAcceptsHeaderOnlyLogsAndPreservesOutput() = fixture {
        val dir = session("z", 0)
        label("z,1,0,0,0,0,,\n")
        dir.resolve("meta.json").writeText("""{"repCount":"0"}""")
        dir.resolve("reps.csv").delete()
        dir.resolve("events.csv").delete()
        // The recorder creates these lazily, so a 0-rep session may have neither file: accepted.
        assertTrue(evaluate(sessions, labels, out).all { it.error == 0 })
        assertEquals(2, runCli(args) { assertContains(it, "已有结果") })
    }

    @Test fun emptyLabelsAndInvalidHeader() = fixture {
        val raw = session("none", 0).resolve("imu.csv")
        label("")
        val header = raw.useLines { it.first() }
        raw.writeText("type,wrong\n")
        failure("imu.csv", 1)
        raw.writeText("$header\r\nvision,invalid")
        failure("imu.csv", 2)
        raw.writeText(header)
        val stats = summarize(evaluate(sessions, labels, out))
        assertEquals(3, stats.size)
        assertTrue(stats.all { it.mae == null && it.within == null && it.exact == null })
        assertFalse(out.resolve("summary.md").readText().contains("NaN"))
    }

    @Test fun multipleFalseAlertsOnOneStandardRepCountOnce() {
        val label = Label(1, 6.0, true, "a")
        label.forms[1] = emptySet()
        val detected = DetectedSet()
        detected.alerts[1] = AlertType.entries.toMutableSet()
        val forms = FormStats(listOf(SetResult(Mode.FUSED, SetKey("s", 1), 100.0, label, detected)))
        assertEquals(1L, forms.falseAlerts)
        assertEquals(1.0, forms.falseRate)
        assertTrue(forms.faults.values.all { it.fp == 1L && it.f1 == 0.0 && it.recall == null })
    }
}
