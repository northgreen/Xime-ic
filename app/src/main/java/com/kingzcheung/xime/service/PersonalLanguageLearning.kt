package com.kingzcheung.xime.service

import com.kingzcheung.xime.keyboard.prediction.ConfirmedCodeTracker
import com.kingzcheung.xime.keyboard.prediction.PersonalLanguageStore
import com.kingzcheung.xime.rime.RimeEngine
import com.kingzcheung.xime.settings.SettingsPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong
import com.kingzcheung.xime.keyboard.prediction.LearningSelectionGuard

/** Service-owned confirmation ledger. Editor evidence is collected only on Main. */
internal class PersonalLanguageLearning(private val service: XimeInputMethodService) {
    private val tracker = ConfirmedCodeTracker()
    private val sessionId = AtomicLong()
    @Volatile private var ready = false
    private val selection = LearningSelectionGuard()

    fun load() {
        service.serviceScope.launch(Dispatchers.IO) {
            runCatching { PersonalLanguageStore.load(service) }.onSuccess { ready = true }
        }
    }

    @Synchronized
    fun resetSession(start: Int = -1, end: Int = -1) {
        noteSelection(start, end)
        invalidate()
    }

    /** 选区来自生命周期/回调，不向宿主要整篇文档验证单词边界。Main only。 */
    fun noteSelection(start: Int, end: Int) = selection.reset(start, end)

    fun onSelection(oldStart: Int, oldEnd: Int, newStart: Int, newEnd: Int, composingStart: Int) {
        if (!selection.onSelection(oldStart, oldEnd, newStart, newEnd, composingStart)) invalidate("selection:$oldStart/$oldEnd->$newStart/$newEnd")
    }

    fun noteEditorWrite(length: Int, composing: Boolean = false) = selection.noteWrite(length, composing)

    @Synchronized
    fun invalidate(reason: String = "state") {
        sessionId.incrementAndGet()
        com.kingzcheung.xime.util.FileLogger.d("PersonalLanguageLearning", "invalidate epoch=${sessionId.get()} reason=$reason")
        tracker.invalidate()
    }

    fun context(): ConfirmedCodeTracker.Context? {
        val state = service.uiState.value
        if (!ready || !SettingsPreferences.isPredictiveTouchEnabled(service) ||
            (!state.isAsciiMode && state.currentSchemaId != "pinyin_simp") ||
            EditorInfoClassifier.isRestrictedEditor(service.currentInputEditorInfo) ||
            EditorInfoClassifier.isSecretEditor(service.currentInputEditorInfo) ||
            service.pluginEvents.isCurrentEditorSensitive || state.showQuickSendForm ||
            state.quickSendFormFocused || state.toolPanelInputFocused ||
            !RimeEngine.isInitialized() || service.rimeEngine.isMaintaining()
        ) return null
        return ConfirmedCodeTracker.Context(sessionId.get(), state.currentSchemaId, state.isAsciiMode, PersonalLanguageStore.generation)
    }

    fun isCurrent(context: ConfirmedCodeTracker.Context?): Boolean = context != null && context == context()

    @Synchronized
    fun onLetter(context: ConfirmedCodeTracker.Context?, before: String, after: String, letter: Char, trusted: Boolean, accepted: Boolean) {
        com.kingzcheung.xime.util.FileLogger.d("PersonalLanguageLearning", "letter epoch=${context?.session} current=${isCurrent(context)} trusted=$trusted accepted=$accepted before=${before.length} after=${after.length}")
        if (!isCurrent(context)) {
            return
        }
        tracker.onLetter(context!!, before, after, letter, trusted, accepted)
    }

    @Synchronized
    fun confirm(context: ConfirmedCodeTracker.Context?, before: String, fullyConsumed: Boolean, verified: Boolean) {
        if (!isCurrent(context)) {
            return
        }
        val sample = tracker.confirm(context!!, before, fullyConsumed, verified)
        com.kingzcheung.xime.util.FileLogger.d("PersonalLanguageLearning", "confirmation consumed=$fullyConsumed verified=$verified accepted=${sample != null}")
        if (sample == null) return
        if (!isCurrent(sample.context)) return
        PersonalLanguageStore.observeConfirmed(sample.context.schema, sample.context.ascii, sample.code, sample.context.generation)
    }

    /** A short read cannot prove a word boundary: require a known absolute start or an extra character. */
    fun hasEnglishSuffix(word: String, requireBoundary: Boolean): Boolean {
        if (word.isEmpty()) return false
        return runCatching {
            val ic = service.currentInputConnection ?: return@runCatching false
            if (selection.start < 0 || selection.start != selection.end) return@runCatching false
            val before = ic.getTextBeforeCursor(word.length + 1, 0)?.toString() ?: return@runCatching false
            if (!before.endsWith(word)) return@runCatching false
            if (!requireBoundary) return@runCatching true
            if (before.length > word.length) {
                val left = before[before.length - word.length - 1]
                !left.isLetterOrDigit() && left != '\'' && left != '_'
            } else {
                selection.expectedCursor == word.length
            }
        }.getOrDefault(false)
    }
}
