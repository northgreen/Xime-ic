package com.kingzcheung.xime.keyboard.prediction

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PredictiveTouchIntegrationTest {
    @Test fun `pinyin edge recovery is bounded and uncertain next letters keep their baseline`() {
        val model = NextKeyModel.pinyin()
        val samples = listOf("zhon" to 'g', "beijin" to 'g', "zhonggu" to 'o', "shuan" to 'g')
        var recovered = 0
        for ((prefix, intended) in samples) {
            val wrong = if (intended == 'g') 'f' else 'i'
            val keys = listOf(
                TouchKey(1, wrong, 0f, 0f, 100f, 100f),
                TouchKey(2, intended, 100f, 0f, 200f, 100f),
            )
            val weights = model.predict(prefix)
            assertTrue("missing legal successor for $prefix: $weights", (weights[intended] ?: 0f) > 0f)
            assertEquals(1L, PredictiveHitTest.resolve(99f, 50f, keys, emptyMap()))
            if (PredictiveHitTest.resolve(99f, 50f, keys, weights) == 2L) recovered++
            assertEquals(1L, PredictiveHitTest.resolve(50f, 50f, keys, weights))
            assertEquals(2L, PredictiveHitTest.resolve(150f, 50f, keys, weights))
        }
        // 固定落点实验验证链路收益，不把合成样本当作真实用户准确率。
        // gu 后 a/o 等都合法，不能声称这个无语义模型知道用户要输入“中国”。
        assertEquals(3, recovered)
    }
}
