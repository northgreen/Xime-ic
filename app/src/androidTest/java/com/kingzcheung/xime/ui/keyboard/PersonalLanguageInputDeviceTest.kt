package com.kingzcheung.xime.ui.keyboard

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.text.InputType
import android.util.AtomicFile
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.kingzcheung.xime.R
import com.kingzcheung.xime.i18n.tr
import com.kingzcheung.xime.keyboard.prediction.PersonalLanguageState
import com.kingzcheung.xime.keyboard.prediction.PersonalLanguageStore
import com.kingzcheung.xime.rime.RimeEngine
import com.kingzcheung.xime.settings.SchemaManager
import com.kingzcheung.xime.settings.SettingsPreferences
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Real system IME and native editor; no Compose test input-connection replacement. */
class PersonalLanguageInputDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private lateinit var editor: EditText
    private lateinit var host: ActivityScenario<ComponentActivity>

    @Test fun realTouchesLearnOnlyConfirmedNonSecretOriginalHits() = runBlocking {
        check(context.packageName.endsWith(".predictivetest")) { "Isolated test package required" }
        check(Build.HARDWARE in setOf("ranchu", "goldfish")) { "Emulator only; never run on a phone" }
        val ime = "${context.packageName}/com.kingzcheung.xime.service.XimeInputMethodService"
        val previousIme = shell("settings get secure default_input_method").trim()
        val previousEnabled = shell("ime list -s").lineSequence().any { it.trim() == ime }
        val previousHardware = shell("settings get secure show_ime_with_hard_keyboard").trim()
        val previousSchema = SettingsPreferences.getCurrentSchema(context)
        val previousPredictive = SettingsPreferences.isPredictiveTouchEnabled(context)
        val previousDetection = SettingsPreferences.isHardwareKeyboardDetectionEnabled(context)
        val previousVerbose = SettingsPreferences.isVerboseLoggingEnabled(context)
        val model = File(context.filesDir, "prediction/personal_language.json")
        PersonalLanguageStore.load(context)
        PersonalLanguageStore.awaitIdle()
        val original = model.takeIf(File::exists)?.readBytes()
        val user = SchemaManager.getRimeDir(context)
        val schemas = listOf(File(user, "$SCHEMA.schema.yaml"), File(user, "build/$SCHEMA.schema.yaml"))
        check(schemas.none(File::exists)) { "Test schema already exists; refusing to overwrite" }
        val custom = File(user, "$SCHEMA.custom.yaml")
        check(!custom.exists()) { "Test schema customization already exists; refusing to overwrite" }
        val created = mutableListOf<File>()
        val engine = RimeEngine.getInstance()
        try {
            schemas.forEach { file ->
                file.parentFile!!.mkdirs()
                check(file.createNewFile()) { "Cannot create test schema: $file" }
                created += file
                file.writeText(SCHEMA_YAML)
            }
            engine.initialize(user.absolutePath, user.absolutePath)
            await("Rime must be initialized and idle") { RimeEngine.isInitialized() && !engine.isMaintaining() }
            PersonalLanguageStore.clear(context)
            SettingsPreferences.setCurrentSchema(context, SCHEMA)
            SettingsPreferences.setPredictiveTouchEnabled(context, true)
            SettingsPreferences.setHardwareKeyboardDetectionEnabled(context, false)
            SettingsPreferences.setVerboseLoggingEnabled(context, true)
            shell("settings put secure show_ime_with_hard_keyboard 1")
            shell("ime enable $ime")
            shell("ime set $ime")
            assertEquals(ime, shell("settings get secure default_input_method").trim())
            host = ActivityScenario.launch(ComponentActivity::class.java)
            openEditor(InputType.TYPE_CLASS_TEXT)
            await("Real IME deployment must finish before sampling", 120_000) { !engine.isMaintaining() }
            assertTrue("Test schema must become the active native schema", engine.switchSchema(SCHEMA))
            engine.setOption("ascii_mode", true)
            openEditor(InputType.TYPE_CLASS_TEXT)
            val keys = keyboardBounds()
            // Store.load above is a barrier; allow the service-owned asynchronous ready flag to follow.
            SystemClock.sleep(1_000)
            repeat(6) { index ->
                typeWord(keys)
                await("hello must really reach the native editor") { editorText() == "hello ".repeat(index + 1) }
                await("Confirmed touch must persist hello #${index + 1}") {
                    runBlocking { PersonalLanguageStore.awaitIdle() }
                    helloCount(model) == index + 1
                }
            }
            assertEquals(6, helloCount(model))

            // 语义点击与改派都不携带可信原始触摸资格；改派→false映射另有路由回归覆盖。
            openEditor(InputType.TYPE_CLASS_TEXT)
            val remapKeys = keyboardBounds()
            for (letter in "hell") typeLetter(remapKeys, letter)
            clickWithoutTrustedTouch(remapKeys.getValue("o"))
            await("Untrusted dispatch must still reach the editor") { editorText() == "hello" }
            tap(remapKeys.getValue("space"))
            await("Untrusted word must still commit") { editorText() == "hello " }
            assertNoLearning(model, 6)

            openEditor(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            val passwordKeys = keyboardBounds()
            SystemClock.sleep(1_000)
            repeat(3) { typeWord(passwordKeys) }
            await("Password input must really reach EditText") { editorText() == "hello ".repeat(3) }
            assertNoLearning(model, 6)

            SettingsPreferences.setCurrentSchema(context, "pinyin_simp")
            assertTrue("Built-in pinyin must activate", engine.switchSchema("pinyin_simp"))
            engine.setOption("ascii_mode", false)
            openEditor(InputType.TYPE_CLASS_TEXT)
            val chineseKeys = keyboardBounds()
            var raw = ""
            for (letter in "nihao") {
                raw += letter
                tap(chineseKeys.getValue(letter.toString()))
                await("Pinyin raw code must match the real touches") { engine.getInput() == raw }
            }
            tap(chineseKeys.getValue("space"))
            await("Chinese confirmation must consume the entire native composition") { editorText().isNotEmpty() && engine.getInput().isEmpty() }
            await("Confirmed pinyin code must persist separately from English") {
                runBlocking { PersonalLanguageStore.awaitIdle() }
                PersonalLanguageState.decode(model.readText()).any { it.schema == "pinyin_simp" && !it.ascii && it.code == "nihao" && it.count == 1 }
            }
        } finally {
            if (::host.isInitialized) host.close()
            if (previousIme.isNotBlank() && previousIme != "null") shell("ime set $previousIme")
            else shell("settings delete secure default_input_method")
            if (!previousEnabled) shell("ime disable $ime")
            if (previousHardware == "null") shell("settings delete secure show_ime_with_hard_keyboard")
            else shell("settings put secure show_ime_with_hard_keyboard $previousHardware")
            SettingsPreferences.setCurrentSchema(context, previousSchema)
            SettingsPreferences.setPredictiveTouchEnabled(context, previousPredictive)
            SettingsPreferences.setHardwareKeyboardDetectionEnabled(context, previousDetection)
            SettingsPreferences.setVerboseLoggingEnabled(context, previousVerbose)
            if (RimeEngine.isInitialized()) engine.switchSchema(previousSchema)
            (created + custom).forEach { check(it.delete() || !it.exists()) { "Cannot remove test schema: $it" } }
            PersonalLanguageStore.clear(context)
            if (original != null) restoreModel(model, original)
        }
    }

    private fun openEditor(inputType: Int) {
        host.onActivity { activity ->
            activity.setShowWhenLocked(true)
            activity.setTurnScreenOn(true)
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            editor = EditText(activity).apply {
                this.inputType = inputType
                setSingleLine(true)
            }
            activity.setContentView(editor)
            assertTrue(editor.requestFocus())
        }
        await("Native editor must own a focused window") {
            var focused = false
            host.onActivity { focused = editor.hasWindowFocus() }
            focused
        }
        host.onActivity { activity ->
            val manager = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            manager.restartInput(editor)
            manager.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
        }
        await("Native editor must be the system IME's active connection") {
            var active = false
            host.onActivity { activity ->
                active = (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).isActive(editor)
            }
            active
        }
        SystemClock.sleep(500)
    }

    private fun keyboardBounds(): Map<String, Rect> {
        val wanted = setOf("h", "e", "l", "o", "p", "space")
        val space = tr(R.string.s_kongge)
        var result = emptyMap<String, Rect>()
        var labelsSeen = mutableListOf<String>()
        var rectangles = mutableListOf<Rect>()
        val automation = instrumentation.uiAutomation
        val info = automation.serviceInfo
        info.flags = info.flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        automation.serviceInfo = info
        fun visit(node: android.view.accessibility.AccessibilityNodeInfo?, found: MutableMap<String, Rect>) {
            if (node == null) return
            if (node.isClickable) labelsSeen += "${node.packageName}:${node.text}:${node.contentDescription}"
            if (node.packageName?.toString() == context.packageName && node.isClickable) {
                val buttonBounds = Rect()
                node.getBoundsInScreen(buttonBounds)
                if (!buttonBounds.isEmpty) rectangles += buttonBounds
                val labels = listOf(node.text?.toString().orEmpty(), node.contentDescription?.toString().orEmpty())
                val key = labels.firstNotNullOfOrNull { label ->
                    when {
                        label.equals(space, true) -> "space"
                        else -> label.lowercase().split(Regex("\\s+")).firstOrNull { it in wanted }
                    }
                }
                if (key != null) {
                    val bounds = Rect()
                    node.getBoundsInScreen(bounds)
                    if (!bounds.isEmpty) found[key] = bounds
                }
            }
            repeat(node.childCount) { visit(node.getChild(it), found) }
        }
        try { await("Real IME accessibility tree must expose H/E/L/O/P and space") {
            val found = mutableMapOf<String, Rect>()
            labelsSeen = mutableListOf()
            rectangles = mutableListOf()
            automation.windows.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD }
                .forEach { visit(it.root, found) }
            // Canvas字形不会导出Text节点；标准测试布局按真实按钮矩形的10/9键行定位。
            if (!found.keys.containsAll(wanted)) {
                val rows = mutableListOf<MutableList<Rect>>()
                for (rect in rectangles.distinct().sortedWith(compareBy({ it.centerY() }, { it.left }))) {
                    if (rows.lastOrNull()?.firstOrNull()?.let { kotlin.math.abs(it.centerY() - rect.centerY()) <= 3 } == true) rows.last().add(rect)
                    else rows.add(mutableListOf(rect))
                }
                val top = rows.firstOrNull { it.size == 10 }
                val middle = top?.let { q -> rows.firstOrNull { it.first().centerY() > q.first().centerY() && it.size == 9 } }
                if (top != null && middle != null) {
                    "qwertyuiop".forEachIndexed { index, letter -> found[letter.toString()] = top[index] }
                    "asdfghjkl".forEachIndexed { index, letter -> found[letter.toString()] = middle[index] }
                    rows.firstOrNull { it.size == 9 && it.first().centerY() > middle.first().centerY() }?.let { bottom ->
                        "zxcvbnm".forEachIndexed { index, letter -> found[letter.toString()] = bottom[index + 1] }
                    }
                    rectangles.filter { it.top > middle.first().bottom }.maxByOrNull { it.width() }?.let { found["space"] = it }
                }
            }
            result = found
            result.keys.containsAll(wanted)
        } } catch (failure: AssertionError) { throw AssertionError("${failure.message}; found=${result.keys}; nodes=$labelsSeen", failure) }
        return result
    }

    private fun typeWord(keys: Map<String, Rect>) {
        for (letter in "hello") typeLetter(keys, letter)
        val before = editorText()
        tap(keys.getValue("space"))
        await("Space must really reach the native editor before the next word") { editorText() == before + " " }
    }

    private fun typeLetter(keys: Map<String, Rect>, letter: Char) {
        val before = editorText()
        tap(keys.getValue(letter.toString()))
        await("Touch $letter must reach EditText") { editorText() == before + letter }
        // The async prediction for this prefix must arrive before the next DOWN.
        SystemClock.sleep(250)
    }

    private fun tap(bounds: Rect) = tap(bounds.centerX(), bounds.centerY())

    private fun clickWithoutTrustedTouch(bounds: Rect) {
        fun visit(node: android.view.accessibility.AccessibilityNodeInfo?): Boolean {
            if (node == null) return false
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (node.isClickable && rect == bounds) return node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
            repeat(node.childCount) { if (visit(node.getChild(it))) return true }
            return false
        }
        assertTrue("Semantic action must be dispatched by the actual keyboard", instrumentation.uiAutomation.windows.any { visit(it.root) })
    }

    private fun tap(x: Int, y: Int) {
        shell("input tap $x $y")
        instrumentation.waitForIdleSync()
    }

    private fun editorText(): String {
        var text = ""
        host.onActivity { text = editor.text.toString() }
        return text
    }

    private fun helloCount(file: File): Int {
        if (!file.exists()) return 0
        return PersonalLanguageState.decode(file.readText()).singleOrNull {
            it.schema == SCHEMA && it.ascii && it.code == "hello"
        }?.count ?: 0
    }

    private suspend fun assertNoLearning(file: File, expected: Int) {
        // Observe for a bounded quiet interval, not just before the IME's queued confirmation runs.
        repeat(10) {
            SystemClock.sleep(200)
            instrumentation.waitForIdleSync()
            PersonalLanguageStore.awaitIdle()
            assertEquals("Untrusted/secret input must not increase persisted counts", expected, helloCount(file))
        }
        assertEquals("No alternate word may have been learned", 1, PersonalLanguageState.decode(file.readText()).size)
    }

    private fun restoreModel(file: File, bytes: ByteArray) {
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try { output.write(bytes); atomic.finishWrite(output) }
        catch (failure: Exception) { atomic.failWrite(output); throw failure }
    }

    private fun await(message: String, timeout: Long = 15_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeout
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(50)
        }
        fail("$message; editor=${editorText()}; defaultIME=${shell("settings get secure default_input_method")}")
    }

    private fun shell(command: String): String = instrumentation.uiAutomation.executeShellCommand(command).use {
        ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().use { reader -> reader.readText() }
    }

    private companion object {
        const val SCHEMA = "personal_english_test"
        val SCHEMA_YAML = """
            schema:
              schema_id: personal_english_test
              name: Personal English test
              version: '1'
            switches:
              - name: ascii_mode
                reset: 1
                states: [Chinese, English]
            engine:
              processors: [ascii_composer, express_editor]
              segmentors: [ascii_segmentor]
              translators: [echo_translator]
        """.trimIndent() + "\n"
    }
}
