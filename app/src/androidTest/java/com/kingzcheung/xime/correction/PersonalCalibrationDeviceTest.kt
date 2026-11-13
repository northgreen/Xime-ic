package com.kingzcheung.xime.correction

import android.content.Context
import androidx.compose.ui.geometry.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kingzcheung.xime.R
import com.kingzcheung.xime.i18n.tr
import com.kingzcheung.xime.keyboard.prediction.TouchCalibration
import com.kingzcheung.xime.util.FileLogger
import java.io.File
import java.lang.reflect.Field
import java.util.ArrayDeque
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PersonalCalibrationDeviceTest {
    @Test
    fun legacyStateLoadsWithoutNativeAndColdReadFallsBackSafely() = isolated { context, _ ->
        coldLoad(context, LEGACY)
        val snapshot = CorrectionPriors.personalTouchPriors()
        assertEquals(26, snapshot.size)
        assertEquals(TouchCalibration(0.2f, -0.1f, 0.18f, 0.32f), snapshot['b'])
        assertEquals(TouchCalibration(0.05f, 0.1f, 0.18f, 0.32f), snapshot['a'])
        assertFalse(CorrectionPriors.enabled)
        assertFalse(read(CorrectionPriors, "nativeActive") as Boolean)
        val nativeLoadedBefore = nativeLibraryInitialized()

        stateFile(context).writeText("{}")
        CorrectionPriors.loadPersonalState()
        assertEquals(snapshot, CorrectionPriors.personalTouchPriors())
        assertEquals(nativeLoadedBefore, nativeLibraryInitialized())
        try {
            @Suppress("UNCHECKED_CAST")
            (snapshot as MutableMap<Char, TouchCalibration>).clear()
            throw AssertionError("personalTouchPriors must be immutable")
        } catch (_: UnsupportedOperationException) {
            // The caller cannot change the singleton through its snapshot.
        }
        coldLoad(context, null)
        assertTrue(CorrectionPriors.personalTouchPriors().isEmpty())
        assertEquals(26, snapshot.size)
        for (text in listOf("{", "null", "[]", "")) {
            coldLoad(context, text)
            assertTrue("Malformed state: $text", CorrectionPriors.personalTouchPriors().isEmpty())
        }
        for (bad in listOf("\"NaN\"", "\"Infinity\"", "\"-Infinity\"", "1e100", "0.56")) {
            coldLoad(context, """{"global":[$bad,0],"keys":{"b":[0,$bad],"c":[0.1,0.2]},"sigma":[$bad,$bad]}""")
            val priors = CorrectionPriors.personalTouchPriors()
            assertEquals(setOf('c'), priors.keys)
            assertEquals(TouchCalibration(0.1f, 0.2f, 0.25f, 0.25f), priors['c'])
            coldLoad(context, """{"global":[0.05,0.1],"keys":{"b":[$bad,0]},"sigma":[$bad,0.3]}""")
            assertEquals(TouchCalibration(0.05f, 0.1f, 0.25f, 0.3f), CorrectionPriors.personalTouchPriors()['b'])
        }
        coldLoad(context, """{"keys":{"b":[0.2,-0.1]}}""")
        assertEquals(TouchCalibration(0.2f, -0.1f, 0.25f, 0.25f), CorrectionPriors.personalTouchPriors()['b'])
        coldLoad(context, """{"sigma":[0.4,0.3]}""")
        assertEquals(26, CorrectionPriors.personalTouchPriors().size)
        assertEquals(TouchCalibration(0f, 0f, 0.4f, 0.3f), CorrectionPriors.personalTouchPriors()['b'])
        assertFalse(read(CorrectionPriors, "nativeActive") as Boolean)
        assertEquals(nativeLoadedBefore, nativeLibraryInitialized())
    }

    @Test
    fun reassignedTapKeepsTargetResidualAndOrdinaryTapLearnsWithRealNative() = isolated { context, scratch ->
        coldLoad(context, LEGACY)
        System.loadLibrary("rime_jni")
        CorrectionPriors.enabled = true
        assertTrue("Real native activation must succeed", read(CorrectionPriors, "nativeActive") as Boolean)
        assertTrue(nativeLibraryInitialized())
        assertTrue(CorrectionPriors.isCorrectionSchema("pinyin_simp"))
        KeyTapLogger.enabled = true
        val beforeX = rings("ringX").map { it.toList() }
        val beforeY = rings("ringY").map { it.toList() }
        val total = read(CorrectionPriors, "ringTotal")
        val estimates = read(CorrectionPriors, "sinceEstimate")
        val priors = CorrectionPriors.personalTouchPriors()

        for ((x, y) in listOf(-10f to 40f, 50f to -10f)) {
            CorrectionPriors.clear()
            tap(x, y, learn = false)
            assertEquals(listOf('b'), deque<Char>("letters").toList())
            val residualX = (x - 50f) / 100f - 0.2f
            val residualY = (y - 50f) / 100f + 0.1f
            assertEquals(residualX, deque<Float>("offX").last, EPSILON)
            assertEquals(residualY, deque<Float>("offY").last, EPSILON)
            CorrectionPriors.lastPush = "not yet synced"
            CorrectionPriors.syncWithComposition("b")
            val offsets = StringBuilder().append(String.format("%.2f/%.2f ", residualX, residualY))
            assertEquals(tr(R.string.s_yituisong_code_off, "b", offsets), CorrectionPriors.lastPush)
            assertEquals(beforeX, rings("ringX").map { it.toList() })
            assertEquals(beforeY, rings("ringY").map { it.toList() })
            assertEquals(total, read(CorrectionPriors, "ringTotal"))
            assertEquals(estimates, read(CorrectionPriors, "sinceEstimate"))
            assertEquals(priors, CorrectionPriors.personalTouchPriors())
        }
        drainTapLogger()
        CorrectionPriors.awaitPersistence()
        val events = File(scratch, "key_tap.jsonl").readLines().map { Json.parseToJsonElement(it).jsonObject }
        assertEquals(2, events.size)
        events.forEach {
            assertEquals("b", it.getValue("key").jsonPrimitive.content)
            assertEquals("pinyin_simp", it.getValue("s").jsonPrimitive.content)
            assertEquals("false", it.getValue("learn").jsonPrimitive.content)
        }
        CorrectionPriors.clear()
        val count = rings("ringX").sumOf { it.size }
        tap(60f, 40f, learn = true)
        assertEquals(count + 1, rings("ringX").sumOf { it.size })
        assertEquals(count + 1, rings("ringY").sumOf { it.size })
        assertEquals(0.1f, rings("ringX")[1].last, EPSILON)
        assertEquals(-0.1f, rings("ringY")[1].last, EPSILON)
        assertEquals(-0.1f, deque<Float>("offX").last, EPSILON)
        assertEquals(0f, deque<Float>("offY").last, EPSILON)
        // lastPush proves Kotlin alignment, not C++ receipt or translator candidate generation.
    }

    @Test
    fun reestimatePersistsOffMainThreadAndPreservesHistoricalKeys() = isolated { context, _ ->
        coldLoad(context, """{"global":[0.05,0.1],"keys":{"b":[0.2,-0.1],"z":[-0.1,0.15]},"sigma":[0.18,0.32]}""")
        CorrectionPriors.enabled = true
        assertTrue(read(CorrectionPriors, "nativeActive") as Boolean)
        write(CorrectionPriors, "lastPersistAt", 0L)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val old = android.os.StrictMode.getThreadPolicy()
            android.os.StrictMode.setThreadPolicy(android.os.StrictMode.ThreadPolicy.Builder(old).detectDiskWrites().penaltyDeath().build())
            try {
                repeat(128) { CorrectionPriors.onTapLetter(1, 0.1f, 0.05f, "pinyin_simp") }
            } finally {
                android.os.StrictMode.setThreadPolicy(old)
            }
        }
        CorrectionPriors.awaitPersistence()
        val persisted = stateFile(context).readText()
        assertEquals(0.1f, parsePersonalOffsetState(persisted).keys.getValue('b').first, EPSILON)
        assertEquals(-0.1f to 0.15f, parsePersonalOffsetState(persisted).keys['z'])
        coldLoad(context, persisted)
        assertEquals(TouchCalibration(-0.1f, 0.15f, 0.18f, 0.32f), CorrectionPriors.personalTouchPriors()['z'])
        repeat(128) { CorrectionPriors.onTapLetter(2, 0.1f, 0.05f, "pinyin_simp") }
        write(CorrectionPriors, "lastPersistAt", 0L)
        repeat(128) { CorrectionPriors.onTapLetter(3, 0.1f, 0.05f, "pinyin_simp") }
        CorrectionPriors.awaitPersistence()
        val updated = parsePersonalOffsetState(stateFile(context).readText())
        assertFalse("Global fallback must not become an explicit per-key estimate", updated.keys.containsKey('a'))
        assertEquals(0.1f, CorrectionPriors.personalTouchPriors().getValue('a').offsetX, EPSILON)
        assertEquals(0.05f, CorrectionPriors.personalTouchPriors().getValue('a').offsetY, EPSILON)
    }

    @Test
    fun interruptedAtomicWriteKeepsPreviousPersonalState() = isolated { context, _ ->
        coldLoad(context, LEGACY)
        val atomic = android.util.AtomicFile(stateFile(context))
        val stream = atomic.startWrite()
        stream.write("{".toByteArray())
        atomic.failWrite(stream)
        write(CorrectionPriors, "personalStateLoaded", false)
        CorrectionPriors.loadPersonalState()
        assertEquals(TouchCalibration(0.2f, -0.1f, 0.18f, 0.32f), CorrectionPriors.personalTouchPriors()['b'])
        // 模拟中断遗留的.new，读取仍应使用最后成功的文件并清理未完成版本。
        File(stateFile(context).path + ".new").writeText("{")
        write(CorrectionPriors, "personalStateLoaded", false)
        CorrectionPriors.loadPersonalState()
        assertEquals(TouchCalibration(0.2f, -0.1f, 0.18f, 0.32f), CorrectionPriors.personalTouchPriors()['b'])
    }

    @Test
    fun correctionDisabledNeverLearnsRegardlessOfLearnFlag() = isolated { context, _ ->
        coldLoad(context, LEGACY)
        val priors = CorrectionPriors.personalTouchPriors()
        val nativeBefore = nativeLibraryInitialized()
        val beforeX = rings("ringX").map { it.toList() }
        val beforeY = rings("ringY").map { it.toList() }
        for (learn in listOf(false, true)) {
            tap(60f, 40f, learn)
            assertEquals(beforeX, rings("ringX").map { it.toList() })
            assertEquals(beforeY, rings("ringY").map { it.toList() })
            assertEquals(0, read(CorrectionPriors, "ringTotal"))
            assertEquals(0, read(CorrectionPriors, "sinceEstimate"))
            assertTrue(deque<Char>("letters").isEmpty())
            assertTrue(deque<Float>("offX").isEmpty())
            assertTrue(deque<Float>("offY").isEmpty())
            assertEquals(priors, CorrectionPriors.personalTouchPriors())
            assertFalse(read(CorrectionPriors, "nativeActive") as Boolean)
            assertEquals(nativeBefore, nativeLibraryInitialized())
        }
    }

    private fun isolated(test: (Context, File) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue("Use an independently named test app, never the personal installation",
            context.packageName != "com.kingzcheung.xime")
        // Native has no state getter: do not overwrite an already active session.
        assertFalse("Run in an idle dedicated instrumentation process",
            read(CorrectionPriors, "nativeActive") as Boolean)
        drainTapLogger()
        val priors = save(CorrectionPriors, listOf(
            "appContext", "enabled", "lastPush", "nativeActive", "personalStateLoaded",
            "ringTotal", "sinceEstimate", "lastPersistAt", "globalX", "globalY",
            "scaleX", "scaleY", "stateActive", "personalKeyOffsets", "letters", "offX", "offY",
            "ringX", "ringY", "actX", "actY",
        ))
        val logger = save(KeyTapLogger, listOf("enabled", "schemaProvider", "keyboardBounds", "logFile"))
        val fileLogger = save(FileLogger, listOf("isInitialized", "verboseLoggingEnabled", "logsDir"))
        val sequence = (read(KeyTapLogger, "seq") as AtomicLong).get()
        val corrector = File(context.filesDir, "corrector")
        val hadCorrector = corrector.exists()
        val files = listOf("personal_offset.json", "channel.onnx", "wubi_freq.bin").map {
            val file = File(corrector, it)
            file to file.takeIf { it.exists() }?.readBytes()
        }
        val scratch = File.createTempFile("personal-calibration-", ".tmp", context.cacheDir)
        check(scratch.delete() && scratch.mkdir())
        try {
            write(FileLogger, "isInitialized", false)
            write(FileLogger, "verboseLoggingEnabled", false)
            write(FileLogger, "logsDir", scratch)
            resetMemory()
            CorrectionPriors.init(context)
            KeyTapLogger.enabled = false
            KeyTapLogger.schemaProvider = { "pinyin_simp" }
            KeyTapLogger.keyboardBounds = Rect(0f, 0f, 1000f, 400f)
            write(KeyTapLogger, "logFile", File(scratch, "key_tap.jsonl"))
            test(context, scratch)
        } finally {
            try {
                drainTapLogger()
                CorrectionPriors.awaitPersistence()
                if (nativeLibraryInitialized()) {
                    CorrectionPriors.enabled = false
                    CorrectionNative.clearTaps()
                    CorrectionNative.setEnabled(false)
                    CorrectionNative.setLogFile("")
                }
            } finally {
                try {
                    files.forEach { (file, bytes) ->
                        if (bytes == null) check(!file.exists() || file.delete())
                        else { check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs()); file.writeBytes(bytes) }
                    }
                    if (!hadCorrector) check(!corrector.exists() || corrector.delete())
                    check(scratch.deleteRecursively())
                } finally {
                    restore(priors)
                    restore(logger)
                    (read(KeyTapLogger, "seq") as AtomicLong).set(sequence)
                    restore(fileLogger)
                }
            }
        }
    }

    private fun coldLoad(context: Context, text: String?) {
        val file = stateFile(context)
        if (text == null) check(!file.exists() || file.delete())
        else { check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs()); file.writeText(text) }
        write(CorrectionPriors, "personalStateLoaded", false)
        CorrectionPriors.loadPersonalState()
    }

    private fun resetMemory() {
        write(CorrectionPriors, "enabled", false)
        write(CorrectionPriors, "nativeActive", false)
        write(CorrectionPriors, "personalStateLoaded", false)
        listOf("letters", "offX", "offY").forEach { deque<Any>(it).clear() }
        listOf("ringX", "ringY").forEach { name -> rings(name).forEach { it.clear() } }
        listOf("ringTotal", "sinceEstimate").forEach { write(CorrectionPriors, it, 0) }
        write(CorrectionPriors, "lastPersistAt", Long.MAX_VALUE)
        listOf("actX", "actY").forEach { (read(CorrectionPriors, it) as FloatArray).fill(Float.NaN) }
        listOf("globalX", "globalY", "scaleX", "scaleY").forEach { write(CorrectionPriors, it, Float.NaN) }
        write(CorrectionPriors, "stateActive", false)
    }

    private fun tap(x: Float, y: Float, learn: Boolean) = KeyTapLogger.recordTap(
        "b", x, y, Rect(200f, 100f, 300f, 200f), 1f, learnPersonal = learn,
    )

    private fun stateFile(context: Context) = File(context.filesDir, "corrector/personal_offset.json")

    private fun drainTapLogger() {
        (read(KeyTapLogger, "executor") as ExecutorService).submit {}.get(5, TimeUnit.SECONDS)
    }

    private fun nativeLibraryInitialized(): Boolean {
        val delegate = read(CorrectionNative, "loaded\$delegate") as Lazy<*>
        return delegate.isInitialized() && delegate.value == true
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> deque(name: String) = read(CorrectionPriors, name) as ArrayDeque<T>

    @Suppress("UNCHECKED_CAST")
    private fun rings(name: String) = read(CorrectionPriors, name) as Array<ArrayDeque<Float>>

    private fun field(owner: Any, name: String): Field =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }

    private fun read(owner: Any, name: String): Any? = field(owner, name).get(owner)
    private fun write(owner: Any, name: String, value: Any?) = field(owner, name).set(owner, value)

    private data class SavedField(val owner: Any, val field: Field, val value: Any?)

    private fun save(owner: Any, names: List<String>) = names.map { name ->
        val field = field(owner, name)
        SavedField(owner, field, copy(field.get(owner)))
    }

    private fun copy(value: Any?): Any? = when (value) {
        is FloatArray -> value.copyOf()
        is ArrayDeque<*> -> ArrayDeque(value)
        is Array<*> -> value.map { copy(it) }.toTypedArray()
        else -> value
    }

    private fun restore(saved: List<SavedField>) {
        saved.forEach { entry ->
            val current = entry.field.get(entry.owner)
            when (current) {
                is FloatArray -> (entry.value as FloatArray).copyInto(current)
                is ArrayDeque<*> -> restoreDeque(current, entry.value)
                is Array<*> -> current.forEachIndexed { i, item ->
                    restoreDeque(item as ArrayDeque<*>, (entry.value as Array<*>)[i])
                }
                else -> entry.field.set(entry.owner, entry.value)
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun restoreDeque(target: ArrayDeque<*>, saved: Any?) {
        (target as ArrayDeque<Any>).apply { clear(); addAll(saved as ArrayDeque<Any>) }
    }

    private companion object {
        const val EPSILON = 0.00001f
        const val LEGACY = """{"unit":"legacy","n_taps":9000,"global":[0.05,0.1],"keys":{"b":[0.2,-0.1]},"sigma":[0.18,0.32]}"""
    }
}
