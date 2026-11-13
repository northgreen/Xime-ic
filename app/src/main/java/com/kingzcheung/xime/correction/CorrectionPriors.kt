package com.kingzcheung.xime.correction

import com.kingzcheung.xime.R

import com.kingzcheung.xime.i18n.tr

import android.content.Context
import com.kingzcheung.xime.keyboard.prediction.TouchCalibration
import com.kingzcheung.xime.rime.RimeEngine
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.util.FileLogger
import java.io.File
import java.util.ArrayDeque
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * 邻键误触纠错的**先验推送器**（Kotlin 侧薄适配层）。
 *
 * 职责边界（推倒重来后的分工）：
 *  - 这里只负责：收集最近字母按键的几何 → 端上自校准（每键偏移滑窗中位数，
 *    行为数据只存本机 filesDir，APK 不携带任何人的偏移）
 *    → 与 Rime 当前组合编码**对齐** → 经侧信道送给插件；
 *  - 候选生成/打分/出词/排序全部在 librime 插件（correction_translator）里做，
 *    用同一份词典与用户词典，拿得到权重与用户调频。
 *
 * 对齐规则（宁可不用先验，也不用错位的）：
 *  只有当窗口尾部与当前编码完全一致时才推送；不一致（拼音反查、T9、部分提交等）就清空，
 *  插件侧拿不到对齐先验会直接返回空 —— 结构性避免误纠。
 *
 * 日志一律走 [FileLogger]（写 filesDir/logs）：部分 ROM（实测 realme/vivo）会把 logcat
 * 的应用日志静音，android.util.Log 在真机上取不到，纠错链路的可观测性只能靠文件日志。
 */
object CorrectionPriors {
    private const val TAG = "CorrectionPriors"
    private const val MAX_TAPS = 12
    /** 配置缺失时的兜底（xime.yaml correction.schemas 正常都有，防旧 APK/解析失败）。 */
    private val SCHEMAS_FALLBACK = setOf("wubi86", "wubi86_pinyin", "pinyin_simp")

    /** 端上自校准：从本机击键行为在线估计每键偏移（滑窗中位数），持久化到
     *  filesDir（应用私有目录，随用户数据存留/卸载清除）。APK 不携带任何人的偏移数据。 */
    private const val STATE_FILE = "corrector/personal_offset.json"
    private const val RING_CAP = 256          // 每键滑动窗口（最近 N 次落点）
    private const val ESTIMATE_EVERY = 128    // 每积累多少次击键重估一次
    private const val MIN_N_PER_KEY = 30      // 单键样本不足 → 回退全局中位数
    private const val MIN_N_GLOBAL = 300      // 全局也不足 → 不校准（冷启动直通）
    private const val OFF_GATE = 0.55f        // 越界疑似误触，不进窗口（中位数本身也稳健，双保险）
    private const val MIN_N_SCALE = 400       // 估信道宽度（σ）所需的最小击键数
    private const val PERSIST_MIN_MS = 60_000L

    private var appContext: Context? = null
    private val letters = ArrayDeque<Char>(MAX_TAPS)
    private val offX = ArrayDeque<Float>(MAX_TAPS)
    private val offY = ArrayDeque<Float>(MAX_TAPS)

    /** 每键落点滑动窗口（原始 off，校准前）。 */
    private val ringX = Array(26) { ArrayDeque<Float>(RING_CAP) }
    private val ringY = Array(26) { ArrayDeque<Float>(RING_CAP) }
    private var ringTotal = 0
    private var sinceEstimate = 0
    private var lastPersistAt = 0L

    /** 当前生效的每键校准值；NaN = 该键未激活（冷启动/样本不足且无全局兜底）。 */
    private val actX = FloatArray(26) { Float.NaN }
    private val actY = FloatArray(26) { Float.NaN }
    private var globalX = Float.NaN
    private var globalY = Float.NaN
    /** 端上自校准的信道宽度（MAD 稳健估计）；NaN = 未校准，插件用 TSI 实测默认值。 */
    private var scaleX = Float.NaN
    private var scaleY = Float.NaN
    private var stateActive = false
    // 只保存独立估计的键；全局回退不能固化成每键历史。
    private var personalKeyOffsets: Map<Char, Pair<Float, Float>> = emptyMap()
    private var personalStateLoaded = false
    private val persistenceQueue = Executors.newSingleThreadExecutor { task ->
        Thread(task, "personal-touch-persistence").apply { isDaemon = true }
    }

    /** native 侧是否曾被成功启用。关闭态下所有 JNI 调用必须短路：
     *  CorrectionNative 的 loaded 是 lazy 的，任何访问都会触发 rime_jni 的
     *  dlopen——开关关闭的用户不该在冷启动/每次退格时代价这笔加载。 */
    @Volatile
    private var nativeActive = false

    /** 最近一次推送状态（供设置页/日志诊断）。 */
    @Volatile
    var lastPush: String = tr(R.string.s_weichushihua)

    @Volatile
    var enabled: Boolean = false
        set(value) {
            field = value
            if (value) {
                val ok = ensureLoaded()
                lastPush = if (ok) tr(R.string.s_yiqiyong_dengdaianjian) else tr(R.string.s_qiyongshibai_moxing_mabiaobukeyong)
                FileLogger.i(TAG, "enabled=$ok ctx=${appContext != null}")
            } else {
                if (nativeActive) {
                    CorrectionNative.setEnabled(false)
                    CorrectionNative.clearTaps()
                    nativeActive = false
                }
                letters.clear(); offX.clear(); offY.clear()
                lastPush = tr(R.string.s_yiguanbi)
                FileLogger.i(TAG, "disabled")
            }
        }

    fun init(context: Context) {
        appContext = context.applicationContext
        FileLogger.i(TAG, "init")
    }

    /**
     * 该方案是否启用纠错（xime.yaml / xime.custom.yaml 的 correction.schemas 声明）。
     * 供按键先验门与 schema 补丁注入（RimeEngine）共用，保证两路口径一致。
     */
    fun isCorrectionSchema(schemaId: String): Boolean {
        val ctx = appContext ?: return false
        val schemas = KeysConfigHelper.correctionSchemas(ctx)
        return schemaId.trim() in schemas.ifEmpty { SCHEMAS_FALLBACK }
    }

    @Synchronized
    fun ensureLoaded(): Boolean {
        val ctx = appContext ?: run {
            FileLogger.e(TAG, "no context")
            return false
        }
        loadPersonalState()
        val modelPath = CorrectionNative.ensureChannelModel(ctx)
        // 插件内部日志写进应用日志目录（文件名前缀 kime_ 便于 FileLogger 轮转管理）
        CorrectionNative.setLogFile(FileLogger.correctionSinkPath())
        if (modelPath == null) {
            FileLogger.e(TAG, "channel model unavailable")
            return false
        }
        // 语言分与出词均来自各方案自己的 rime 词典（wubi86 词典已补 weight 列），
        // 无独立码表资产。
        val freqPath = CorrectionNative.ensureFreqTable(ctx)
        if (freqPath == null) {
            FileLogger.e(TAG, "freq table unavailable -> language score would be flat")
        }
        FileLogger.i(TAG, "channel=$modelPath freq=$freqPath")
        CorrectionNative.setModelPaths(modelPath, freqPath ?: "")
        CorrectionNative.setEnabled(true)
        nativeActive = true
        pushChannelParams()
        return true
    }

    /** 启动时读取上次运行估计的个人偏移（filesDir；APK/assets 不携带任何人的数据）。 */
    @Synchronized
    fun loadPersonalState() {
        if (personalStateLoaded) return
        val ctx = appContext ?: return
        val text = try {
            val base = File(ctx.filesDir, STATE_FILE)
            if (base.exists() || File(base.path + ".bak").exists()) {
                android.util.AtomicFile(base).openRead().bufferedReader().use { it.readText() }
            } else null
        } catch (e: Exception) {
            FileLogger.i(TAG, "offset state read failed: ${e.javaClass.simpleName}")
            null
        }
        val state = parsePersonalOffsetState(text) { reason -> FileLogger.i(TAG, "offset state: $reason") }
        applyPersonalState(state)
        personalStateLoaded = true
    }

    private fun applyPersonalState(state: PersonalOffsetState) {
        personalKeyOffsets = state.keys
        globalX = state.global?.first ?: Float.NaN
        globalY = state.global?.second ?: Float.NaN
        for (i in 0..25) {
            val offset = state.keys['a' + i] ?: state.global
            actX[i] = offset?.first ?: Float.NaN
            actY[i] = offset?.second ?: Float.NaN
        }
        scaleX = state.sigmaX ?: Float.NaN
        scaleY = state.sigmaY ?: Float.NaN
        stateActive = state.keys.isNotEmpty() || state.global != null
    }

    @Synchronized
    fun personalTouchPriors(): Map<Char, TouchCalibration> {
        val snapshot = mutableMapOf<Char, TouchCalibration>()
        for (i in 0..25) {
            val hasOffset = actX[i].isFinite() && actY[i].isFinite()
            if (!hasOffset && !scaleX.isFinite() && !scaleY.isFinite()) continue
            snapshot['a' + i] = TouchCalibration(
                offsetX = if (hasOffset) actX[i] else 0f,
                offsetY = if (hasOffset) actY[i] else 0f,
                sigmaX = scaleX.takeIf { it.isFinite() } ?: 0.25f,
                sigmaY = scaleY.takeIf { it.isFinite() } ?: 0.25f,
            )
        }
        return Collections.unmodifiableMap(snapshot)
    }

    /** 击键观察：入滑动窗口 + 达到阈值就重估（重估为 26×256 排序，亚毫秒级）。 */
    private fun observe(idx: Int, ox: Float, oy: Float) {
        if (!ox.isFinite() || !oy.isFinite() || abs(ox) > OFF_GATE || abs(oy) > OFF_GATE) return
        val rx = ringX[idx]
        val ry = ringY[idx]
        rx.addLast(ox)
        ry.addLast(oy)
        if (rx.size > RING_CAP) {
            rx.removeFirst()
            ry.removeFirst()
        }
        ringTotal++
        if (++sinceEstimate >= ESTIMATE_EVERY) {
            sinceEstimate = 0
            reestimate()
        }
    }

    private fun reestimate() {
        applyPersonalState(updatePersonalOffsetState(
            personalStateSnapshot(), ringX, ringY, MIN_N_PER_KEY, MIN_N_GLOBAL, MIN_N_SCALE,
        ))
        pushChannelParams()
        appContext?.let { persist(it) }
    }

    private fun personalStateSnapshot(): PersonalOffsetState = PersonalOffsetState(
        global = if (globalX.isFinite() && globalY.isFinite()) globalX to globalY else null,
        keys = personalKeyOffsets,
        sigmaX = scaleX.takeIf { it.isFinite() },
        sigmaY = scaleY.takeIf { it.isFinite() },
    )

    private fun persist(ctx: Context) {
        val now = System.currentTimeMillis()
        if (now - lastPersistAt < PERSIST_MIN_MS) return
        lastPersistAt = now
        val destination = File(ctx.filesDir, STATE_FILE)
        val json = encodePersonalOffsetState(
            personalStateSnapshot(), ringTotal, tr(R.string.s_off_x_lx_bw_2_bw_off_y_ly_bh_2_9edec),
        )
        persistenceQueue.execute {
            val file = android.util.AtomicFile(destination)
            var stream: java.io.FileOutputStream? = null
            try {
                destination.parentFile?.mkdirs()
                stream = file.startWrite()
                stream.write(json.toByteArray(Charsets.UTF_8))
                file.finishWrite(stream)
            } catch (e: Exception) {
                file.failWrite(stream)
                FileLogger.i(TAG, "persist offset state failed: ${e.javaClass.simpleName}")
            }
        }
    }

    internal fun awaitPersistence() {
        persistenceQueue.submit {}.get(10, TimeUnit.SECONDS)
    }

    private fun pushChannelParams() {
        if (!nativeActive) return
        if (scaleX.isNaN() || scaleY.isNaN()) return
        CorrectionNative.setChannelParams(scaleX, scaleY)
    }

    /**
     * 启动自检：确认生效的 schema 里确实挂上了 correction_translator。
     * 这是"插件是否真的参与合成"的硬证据（读的是合并 custom.yaml 后的最终配置），
     * 因为 librime 内部日志在部分 ROM 上不可观测。
     */
    fun selfCheck(schemaId: String) {
        try {
            val translators = RimeEngine.getInstance().getSchemaTranslators(schemaId)
            val has = translators.any { it.startsWith("correction_translator") }
            FileLogger.i(TAG, "selfCheck schema=$schemaId translators=$translators => correction=$has")
        } catch (e: Throwable) {
            FileLogger.e(TAG, "selfCheck failed: ${e.message}")
        }
    }

    /** 幂等注入 schema 补丁；返回 true 表示刚写入（需要重新部署）。 */
    fun ensureSchemaPatch(schema: String, userDataDir: String): Boolean {
        val written = CorrectionNative.ensureSchemaPatch(schema, userDataDir)
        if (written) FileLogger.i(TAG, "injected patch into $schema.custom.yaml")
        return written
    }

    /**
     * 记录一次字母按键（几何来自 KeyButton：off 已在键宽/键高单位下）。
     * 送入侧信道前做端上自校准：先 observe 入滑窗，再减该键当前生效的偏移估计
     * （滑窗中位数，行为见 [observe]/[reestimate]）。信道以「居中 = 干净」训练，
     * 不校准会把系统性个人偏移误读成误触证据。缓冲区里存的是**校准后残差**，
     * 与 C++ 侧 min_off 门的口径一致。
     */
    @Synchronized
    fun onTapLetter(
        pressedIdx: Int, offXValue: Float?, offYValue: Float?, schema: String,
        learnPersonal: Boolean = true,
    ) {
        if (!enabled) return
        if (!isCorrectionSchema(schema)) return
        if (pressedIdx !in 0..25) return
        var ox = offXValue ?: Float.NaN
        var oy = offYValue ?: Float.NaN
        if (!ox.isNaN() && !oy.isNaN()) {
            if (learnPersonal) observe(pressedIdx, ox, oy)
            if (!actX[pressedIdx].isNaN()) {
                ox -= actX[pressedIdx]
                oy -= actY[pressedIdx]
            }
        }
        letters.addLast('a' + pressedIdx)
        offX.addLast(ox)
        offY.addLast(oy)
        while (letters.size > MAX_TAPS) {
            letters.removeFirst(); offX.removeFirst(); offY.removeFirst()
        }
        // 必须在 Rime 处理本键**之前**送达：插件的 Query 发生在 ProcessKey 内，
        // 若等 syncWithComposition（查询之后）才推送，插件永远比编码慢一拍，
        // 尾部对齐必然失败 → 纠错永不触发。此处先推全量，sync 再做对齐校验兜底。
        CorrectionNative.setTaps(
            letters.toCharArray().map { it.code.toByte() }.toByteArray(),
            offX.toFloatArray(),
            offY.toFloatArray()
        )
    }

    /** 清空（退格/上屏/清空组合）。 */
    @Synchronized
    fun clear() {
        letters.clear(); offX.clear(); offY.clear()
        // 退格/上屏高频路径：未启用过 native 时绝不去碰（避免 lazy dlopen + 无谓 JNI）
        if (nativeActive) CorrectionNative.clearTaps()
    }

    /**
     * 与当前 Rime 组合编码对齐后推送先验。
     * 在每次按键处理完、拿到 result.inputText 后调用。
     */
    @Synchronized
    fun syncWithComposition(inputText: String) {
        if (!enabled) return
        val code = inputText.lowercase()
        if (code.isEmpty()) {
            CorrectionNative.clearTaps()
            lastPush = tr(R.string.s_bianmaweikong_qingkongxianyan)
            return
        }
        if (letters.size < code.length) {
            CorrectionNative.clearTaps()
            lastPush = tr(R.string.s_anjianshu_bianma_qingkong, letters.size, code.length)
            FileLogger.d(TAG, lastPush!!)
            return
        }
        val n = code.length
        // 只保留与当前编码等长的尾部：缓冲区必须随组合编码收敛，否则上屏/反查留下的
        // 陈旧按键会一直堆在前面，之后每次 sync 都"尾部对不上"，纠错在整段输入里哑火
        // （真机日志里一次错位后 taps-unaligned 成片出现，就是这个原因）。
        while (letters.size > n) {
            letters.removeFirst(); offX.removeFirst(); offY.removeFirst()
        }
        val arr = letters.toCharArray()
        val oxa = offX.toFloatArray()
        val oya = offY.toFloatArray()
        val l = ByteArray(n)
        val ox = FloatArray(n)
        val oy = FloatArray(n)
        val sb = StringBuilder()
        for (i in 0 until n) {
            l[i] = code[i].code.toByte()
            // 字母对不上 = 这个落点不属于当前编码的这一位，按"无几何证据"送（NaN）
            val aligned = i < arr.size && arr[i] == code[i]
            ox[i] = if (aligned) oxa[i] else Float.NaN
            oy[i] = if (aligned) oya[i] else Float.NaN
            sb.append(if (aligned) String.format("%.2f/%.2f ", ox[i], oy[i]) else "? ")
        }
        CorrectionNative.setTaps(l, ox, oy)
        lastPush = tr(R.string.s_yituisong_code_off, code, sb)
        FileLogger.d(TAG, lastPush!!)
    }
}
