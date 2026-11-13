package com.kingzcheung.xime.settings

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.activity.ComponentActivity
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.kingzcheung.xime.rime.RimeEngine
import com.kingzcheung.xime.util.FileLogger
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 原生Activity输入连接，避免Compose测试输入服务替身掩盖真实IME生命周期。 */
class ImeBrowseLockDeviceTest {
    @get:Rule val activity = ActivityScenarioRule(ComponentActivity::class.java)

    @Test fun actualImeRestartNeverBlocksMainWhenUserDictionaryHoldsEngineLock() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.packageName.endsWith(".predictivetest"))
        val ime = context.packageName + "/com.kingzcheung.xime.service.XimeInputMethodService"
        val previousIme = shell("settings get secure default_input_method").trim()
        val previousHardware = shell("settings get secure show_ime_with_hard_keyboard").trim()
        val oldSchema = SettingsPreferences.getCurrentSchema(context)
        val user = SchemaManager.getRimeDir(context).apply { mkdirs() }
        val schema = File(user, "build/browse_anr_test.schema.yaml")
        schema.parentFile!!.mkdirs()
        schema.writeText("schema:\n  schema_id: browse_anr_test\n  name: ANR test\nengine:\n  processors: [ascii_composer, express_editor]\n  segmentors: [ascii_segmentor]\n  translators: [echo_translator]\n")
        val shared = File(context.cacheDir, "ime-lock-shared").apply { mkdirs() }
        val engine = RimeEngine.getInstance()
        val release = CountDownLatch(1)
        var editor: EditText? = null
        try {
            engine.initialize(user.absolutePath, shared.absolutePath)
            SettingsPreferences.setCurrentSchema(context, "browse_anr_test")
            shell("settings put secure show_ime_with_hard_keyboard 1")
            val enabled = shell("ime enable $ime")
            val selected = shell("ime set $ime")
            assertEquals("$enabled $selected", ime, shell("settings get secure default_input_method").trim())
            activity.scenario.onActivity { host ->
                host.setShowWhenLocked(true)
                host.setTurnScreenOn(true)
                host.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                editor = EditText(host)
                host.setContentView(editor)
                assertTrue(editor!!.requestFocus())
            }
            instrumentation.waitForIdleSync()
            val focusDeadline = android.os.SystemClock.elapsedRealtime() + 10_000
            while (editor?.hasWindowFocus() != true && android.os.SystemClock.elapsedRealtime() < focusDeadline) Thread.sleep(50)
            assertTrue("Native editor must own a real focused window: ${shell("dumpsys window windows")}", editor?.hasWindowFocus() == true)
            activity.scenario.onActivity { host ->
                val manager = host.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                manager.restartInput(editor)
                manager.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
            }
            // 轮询的是有界测试观察条件，不驱动生产逻辑。
            val deadline = android.os.SystemClock.elapsedRealtime() + 15_000
            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                FileLogger.flushNow()
                if (FileLogger.getCurrentLogFile()?.readText()?.contains("schema restore queued") == true) break
                Thread.sleep(50)
            }
            FileLogger.flushNow()
            val log = FileLogger.getCurrentLogFile()
            assertTrue("No real IME callback: selected=$selected log=${log?.readText()} dump=${shell("dumpsys input_method")}",
                log?.readText()?.contains("schema restore queued") == true)
            instrumentation.waitForIdleSync()
            activity.scenario.onActivity { host ->
                assertTrue("Native editor must be the served input connection",
                    (host.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).isActive(editor))
            }
            val before = log!!.length()
            val held = CountDownLatch(1)
            val thread = Thread {
                RimeEngine.rimeLock.lock()
                try { held.countDown(); release.await(8, TimeUnit.SECONDS) }
                finally { RimeEngine.rimeLock.unlock() }
            }.apply { start() }
            assertTrue(held.await(5, TimeUnit.SECONDS))
            val mainStack = java.util.concurrent.atomic.AtomicReference("")
            val sampler = Thread {
                Thread.sleep(750)
                mainStack.set(Looper.getMainLooper().thread.stackTrace.joinToString("\n"))
            }.apply { start() }
            instrumentation.sendStatus(0, android.os.Bundle().apply {
                putString(android.app.Instrumentation.REPORT_KEY_STREAMRESULT, "ENGINE LOCK HELD\n")
            })
            val start = android.os.SystemClock.elapsedRealtime()
            try {
                activity.scenario.onActivity { host ->
                    (host.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).restartInput(editor)
                }
                val heartbeat = CountDownLatch(1)
                Handler(Looper.getMainLooper()).post { heartbeat.countDown() }
                assertTrue(heartbeat.await(2, TimeUnit.SECONDS))
                val limit = start + 2_000
                var queued = false
                while (android.os.SystemClock.elapsedRealtime() < limit) {
                    FileLogger.flushNow()
                    queued = java.io.RandomAccessFile(log, "r").use {
                        it.seek(before)
                        val bytes = ByteArray((it.length() - before).toInt()); it.readFully(bytes)
                        bytes.toString(Charsets.UTF_8).contains("schema restore queued")
                    }
                    if (queued) break
                    Thread.sleep(20)
                }
                assertTrue("Real restart must enqueue while lock remains held; main stack:\n${mainStack.get()}", queued)
                assertTrue(android.os.SystemClock.elapsedRealtime() - start < 2_000)
            } finally { release.countDown(); thread.join(10_000); sampler.join(2_000) }
        } finally {
            release.countDown()
            if (previousIme.isNotBlank() && previousIme != "null") shell("ime set $previousIme")
            shell("ime disable $ime")
            if (previousHardware == "null") shell("settings delete secure show_ime_with_hard_keyboard")
            else shell("settings put secure show_ime_with_hard_keyboard $previousHardware")
            SettingsPreferences.setCurrentSchema(context, oldSchema)
            engine.destroy()
            schema.delete()
            shared.deleteRecursively()
        }
    }

    private fun shell(command: String): String = InstrumentationRegistry.getInstrumentation().uiAutomation
        .executeShellCommand(command).use { ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().use { reader -> reader.readText() } }
}
