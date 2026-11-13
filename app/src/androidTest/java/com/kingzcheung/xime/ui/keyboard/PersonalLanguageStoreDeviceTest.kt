package com.kingzcheung.xime.ui.keyboard

import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import androidx.test.platform.app.InstrumentationRegistry
import com.kingzcheung.xime.keyboard.prediction.PersonalLanguageState
import com.kingzcheung.xime.keyboard.prediction.PersonalLanguageStore
import com.kingzcheung.xime.keyboard.prediction.PersonalNextKeyModel
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** 独立进程运行：真实AtomicFile加载、异步确认学习与清除代际，不操作手机输入库。 */
class PersonalLanguageStoreDeviceTest {
    @Test fun persistedLearningLoadsChangesWeightsAndClearRejectsOldQueuedSamples() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".predictivetest"))
        val file = File(context.filesDir, "prediction/personal_language.json")
        val original = file.takeIf { it.exists() }?.readBytes()
        val base = mapOf('l' to 0.1f, 'r' to 0.9f)
        try {
            file.parentFile!!.mkdirs()
            val seeded = listOf(PersonalNextKeyModel.Entry("pinyin_simp", true, "hello", 32, 1))
            file.writeBytes(PersonalLanguageState.encode(seeded))
            PersonalLanguageStore.load(context)
            assertTrue(PersonalLanguageStore.blend("pinyin_simp", true, "he", base).getValue('l') > 0.1f)
            assertEquals(base, PersonalLanguageStore.blend("pinyin_simp", false, "he", base))
            val revision = PersonalLanguageStore.revision.value
            val observed = CountDownLatch(1)
            Handler(Looper.getMainLooper()).post {
                repeat(40) { PersonalLanguageStore.observeConfirmed("pinyin_simp", true, "help") }
                observed.countDown()
            }
            assertTrue("Observation enqueue must not block UI on disk IO", observed.await(2, TimeUnit.SECONDS))
            PersonalLanguageStore.awaitIdle()
            assertTrue(PersonalLanguageStore.revision.value > revision)
            val saved = file.inputStream().use(PersonalLanguageState::read)
            assertEquals(40, saved.single { it.code == "help" }.count)
            val restored = PersonalNextKeyModel().apply { restore(saved) }
            assertEquals(restored.blend("pinyin_simp", true, "he", base), PersonalLanguageStore.blend("pinyin_simp", true, "he", base))
            val oldGeneration = PersonalLanguageStore.generation
            repeat(100) { PersonalLanguageStore.observeConfirmed("pinyin_simp", true, "help", oldGeneration) }
            PersonalLanguageStore.clear(context)
            PersonalLanguageStore.observeConfirmed("pinyin_simp", true, "hello", oldGeneration)
            PersonalLanguageStore.awaitIdle()
            assertFalse(file.exists())
            assertEquals(base, PersonalLanguageStore.blend("pinyin_simp", true, "he", base))
            PersonalLanguageStore.observeConfirmed("pinyin_simp", true, "fresh", PersonalLanguageStore.generation)
            PersonalLanguageStore.awaitIdle()
            assertEquals(listOf("fresh"), file.inputStream().use(PersonalLanguageState::read).map { it.code })
        } finally {
            PersonalLanguageStore.clear(context)
            if (original != null) {
                val atomic = AtomicFile(file)
                val output = atomic.startWrite()
                try { output.write(original); atomic.finishWrite(output) }
                catch (error: Exception) { atomic.failWrite(output); throw error }
            }
        }
    }
}
