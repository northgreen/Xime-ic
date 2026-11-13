package com.kingzcheung.xime.settings

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kingzcheung.xime.rime.RimeEngine
import com.kingzcheung.xime.ui.settings.UserDictContent
import com.kingzcheung.xime.viewmodel.UserDictViewModel
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** 真实librime导入/磁盘快照/实际页面翻页搜索；只在独立模拟器包内生成数据。 */
@RunWith(AndroidJUnit4::class)
class LargeUserDictBrowseDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun wikipediaScaleDictionaryBrowsesAndSearchesWithBoundedPageMemory() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".predictivetest"))
        val root = File(context.cacheDir, "large-userdict-native-test").apply { mkdirs() }
        val user = SchemaManager.getRimeDir(context).apply { mkdirs() }
        val shared = File(root, "shared").apply { mkdirs() }
        val source = File(root, "source.txt")
        val engine = RimeEngine.getInstance()
        var snapshot: File? = null
        try {
            val count = 2_300_000
            val padding = "维".repeat(18)
            source.bufferedWriter().use { writer ->
                repeat(count) { index -> writer.appendLine("测试词$index$padding\tcode${index.toString().padStart(7, '0')}\t1") }
            }
            val sourceBytes = source.length()
            assertTrue(sourceBytes >= 184L * 1024 * 1024)
            engine.initialize(user.absolutePath, shared.absolutePath)
            assertEquals(count, engine.importUserDict("large_browse_test", source.absolutePath))
            source.delete()
            snapshot = kotlinx.coroutines.runBlocking { UserDictIoManager.createBrowseSnapshot(context, "large_browse_test") }
            val first = UserDictIoManager.readPage(snapshot, "", 0)
            assertEquals(count, first.totalEntries)
            assertEquals(200, first.entries.size)
            assertTrue(first.hasNext)
            val final = UserDictIoManager.readPage(snapshot, "", 11_499)
            assertEquals(200, final.entries.size)
            assertFalse(final.hasNext)
            val search = UserDictIoManager.readPage(snapshot, "code2299999", 0)
            assertEquals(count, search.totalEntries)
            assertEquals(1, search.matchingEntries)
            assertEquals("测试词2299999$padding", search.entries.single().word)
            snapshot.delete()
            snapshot = null
            lateinit var model: UserDictViewModel
            compose.runOnIdle {
                model = ViewModelProvider(compose.activity)[UserDictViewModel::class.java]
                model.selectDict("large_browse_test")
            }
            compose.setContent { MaterialTheme { UserDictContent(onBack = {}) } }
            compose.waitUntil(60_000) { !model.uiState.value.isReading && model.uiState.value.totalEntries == count }
            compose.runOnIdle { assertEquals(200, model.uiState.value.entries.size) }
            compose.onNodeWithText("下一页").performClick()
            compose.waitUntil(60_000) { !model.uiState.value.isReading && model.uiState.value.pageIndex == 1 }
            compose.onNode(hasSetTextAction()).performTextInput("code2299999")
            compose.waitUntil(60_000) { !model.uiState.value.isReading && model.uiState.value.matchingEntries == 1 }
            compose.runOnIdle {
                assertEquals("测试词2299999$padding", model.uiState.value.entries.single().word)
                assertEquals(0, model.uiState.value.pageIndex)
                assertFalse(model.uiState.value.hasNextPage)
            }
            InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply {
                putString(android.app.Instrumentation.REPORT_KEY_STREAMRESULT,
                    "Large userdict: $count entries; source=$sourceBytes bytes; first=${first.entries.size}; last=${final.entries.size}; UI next-page and search passed\n")
            })
        } finally {
            compose.runOnIdle { compose.activity.viewModelStore.clear() }
            snapshot?.delete()
            engine.destroy()
            File(user, "large_browse_test.userdb").deleteRecursively()
            root.deleteRecursively()
        }
    }
}
