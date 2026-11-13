package com.kingzcheung.xime.settings

import com.kingzcheung.xime.R

import com.kingzcheung.xime.i18n.tr

import android.content.Context
import android.net.Uri
import com.kingzcheung.xime.rime.RimeEngine
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 用户词库访问：输入时自动积累的 `<词典名>.userdb`（librime leveldb 用户词典）。
 *
 * 与「方案词库」（随方案分发的静态 `.dict.yaml`）是两类数据。librime 没有
 * "读词条"的 C 接口，只能经 JNI 用内部 DbSource 遍历并转成文本码表文本
 * （见 `rime_jni.cc::readUserDictText`）；导出 / 导入 / 增 / 删则**共用引擎自带的同一条通道**
 * （`UserDictManager::Export/Import` + `UserDbImporter`）—— 与电脑端 rime
 * 同一实现，生成的 `.txt` 码表可互通。单条增删就是把一行码表交给 Import，不必动 native。
 */
object UserDictIoManager {
    private val browseSnapshotMutex = Mutex()
    private var browseStorageInitialized = false

    /** 一本用户词库。 */
    data class UserDict(
        val name: String,
        /** `<词典名>.userdb` 目录最近修改时间（毫秒；取不到为 0）。 */
        val lastModified: Long
    )

    private const val USERDB_EXTENSION = ".userdb"
    private const val EXPORT_TEMP_NAME = "userdict_export.txt"
    /** 单条增删用的临时码表（与整库导入分开，避免互相覆盖）。 */
    private const val EDIT_TEMP_NAME = "userdict_edit.txt"

    /**
     * 列出本机用户词库，按名称升序。
     *
     * 判定规则与 librime `UserDictManager::GetUserDictList` 一致：扫描用户数据目录下
     * 以 `.userdb` 结尾的条目，去掉扩展名即为词典名。这里走文件系统而非引擎接口，
     * 引擎尚未初始化时也能可靠列出。
     */
    fun list(context: Context): List<UserDict> {
        val rimeDir = SchemaManager.getRimeDir(context)
        val files = rimeDir.listFiles() ?: return emptyList()
        return files
            .filter { it.name.endsWith(USERDB_EXTENSION) }
            .map { UserDict(it.name.removeSuffix(USERDB_EXTENSION), it.lastModified()) }
            .sortedBy { it.name }
    }

    /** native直接流式导出到磁盘，避免JNI整库字符串及全量DictEntry同时占用堆。调用方负责删除。 */
    suspend fun createBrowseSnapshot(context: Context, dictName: String): File = browseSnapshotMutex.withLock {
        currentCoroutineContext().ensureActive()
        // 活跃快照不能放cacheDir：大文件触发系统低空间回收时会在翻页前被删除。
        val directory = File(context.noBackupFilesDir, "userdict_browse")
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException(tr(R.string.s_wufaxierusuoxuanwenjian))
        if (!browseStorageInitialized) {
            directory.listFiles()?.filter { it.name.startsWith("userdict_browse_") }?.forEach { it.delete() }
            context.cacheDir.listFiles()?.filter { it.name.startsWith("userdict_browse_") }?.forEach { it.delete() }
            browseStorageInitialized = true
        }
        val file = File.createTempFile("userdict_browse_", ".txt", directory)
        try {
            val count = RimeEngine.getInstance().exportUserDict(dictName, file.absolutePath)
            if (count < 0) throw IOException(tr(R.string.s_daochushibai_dabukai_yonghuciku, dictName))
            // 原生导出器未报告ofstream写失败；核对完整行数及终止符，拒绝磁盘不足的截断结果。
            val coroutineContext = currentCoroutineContext()
            if (!userDictSnapshotIsComplete(file, count) { coroutineContext.ensureActive() }) {
                throw IOException(tr(R.string.s_user_dict_snapshot_incomplete))
            }
            file
        } catch (error: Exception) {
            file.delete()
            throw error
        }
    }

    fun readPage(file: File, query: String, pageIndex: Int, pageSize: Int = 200, checkpoint: () -> Unit = {}): UserDictPage =
        readUserDictPage(file, query, pageIndex, pageSize, checkpoint)

    /** 导出时的建议文件名：`<词典名>.txt`（Rime 的文本码表就是 `.txt`，如 custom_phrase.txt）。 */
    fun exportFileName(dictName: String): String = "$dictName.txt"

    /**
     * 导出到系统文件选择器选定的位置。
     *
     * librime 的 Export 只接受真实路径，故先写 cacheDir 临时文件，再把字节复制进 uri；
     * 无论成败都删临时文件。已标记删除的条目不会被写出。
     *
     * @return 导出的条目数
     */
    fun exportTo(context: Context, dictName: String, uri: Uri): Result<Int> = runCatching {
        val temp = File(context.cacheDir, EXPORT_TEMP_NAME)
        try {
            val count = RimeEngine.getInstance().exportUserDict(dictName, temp.absolutePath)
            if (count < 0) throw IOException(tr(R.string.s_daochushibai_dabukai_yonghuciku, dictName))
            context.contentResolver.openOutputStream(uri)?.use { output ->
                temp.inputStream().use { it.copyTo(output) }
            } ?: throw IOException(tr(R.string.s_wufaxierusuoxuanwenjian))
            count
        } finally {
            temp.delete()
        }
    }

    /**
     * 从系统文件选择器选定的文件导入进指定用户词库。
     *
     * **合并**语义（librime `UserDictImporter`）：同词条取较大频率、负频率视为删除标记，
     * 不会清空原有条目。导入前先用 [prepareImport] 挡住明显选错的文件 ——
     * 导入会真正改动用户词库，不能把二进制垃圾写进去。
     *
     * @return 成功解析并写入的条目数
     */
    fun importFrom(context: Context, dictName: String, uri: Uri): Result<Int> = runCatching {
        val temp = File.createTempFile("userdict_import_", ".txt", context.cacheDir)
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                prepareImport(input, temp)
            } ?: throw IOException(tr(R.string.s_wufaduqusuoxuanwenjian))
            val count = RimeEngine.getInstance().importUserDict(dictName, temp.absolutePath)
            if (count < 0) throw IOException(tr(R.string.s_daorushibai_yinqingjujuelezheg_d34a6))
            count
        } finally {
            temp.delete()
        }
    }

    /** 新增词条时的默认频率（librime 首次造词即 commits=1）。 */
    internal const val DEFAULT_COMMITS = 1

    /**
     * 删除标记：码表里频率为负，librime 的 `UserDbImporter::Put` 就把该条目标记为已删除。
     * 记录仍留在库里（不是物理删除），用户之后再输入并选中它会被"复活"。
     */
    internal const val DELETED_COMMITS = -1

    /** 新增词条的入库输入（已校验、已规整）。 */
    data class EntryInput(val word: String, val code: String, val commits: Int)

    /** 新增词条输入的校验结果。 */
    internal sealed interface EntryInputCheck {
        /** 通过，可直接写入。 */
        data class Ok(val entry: EntryInput) : EntryInputCheck

        /** 还没填完（词或编码为空）：只用来禁用"确定"，不必弹红字。 */
        data object Incomplete : EntryInputCheck

        /** 填了但格式不对，[message] 是给用户看的说明。 */
        data class Error(val message: String) : EntryInputCheck
    }

    /**
     * 校验"新增词条"的输入。词/码非空且不含制表符与换行（否则会破坏码表行的结构），
     * 频率留空取 [DEFAULT_COMMITS]，填了必须是正整数。纯函数。
     */
    internal fun checkEntryInput(word: String, code: String, weightText: String): EntryInputCheck {
        val w = word.trim()
        val c = code.trim()
        if (w.isEmpty() || c.isEmpty()) return EntryInputCheck.Incomplete
        if (w.any { it == '\t' || it == '\n' || it == '\r' }) {
            return EntryInputCheck.Error(tr(R.string.s_cibunenghanzhibiaofuhuohuanxing))
        }
        if (c.any { it == '\t' || it == '\n' || it == '\r' }) {
            return EntryInputCheck.Error(tr(R.string.s_bianmabunenghanzhibiaofuhuohua_4b44f))
        }
        val text = weightText.trim()
        val commits = if (text.isEmpty()) DEFAULT_COMMITS else (text.toIntOrNull() ?: 0)
        if (commits <= 0) return EntryInputCheck.Error(tr(R.string.s_pinlvyaotianzhengzhengshu_liuk_64c40))
        return EntryInputCheck.Ok(EntryInput(w, c, commits))
    }

    /**
     * 新增一条词条。
     *
     * 复用「导入文本码表」那条通道：写一行 `词<TAB>码<TAB>频率`，交给 librime 的
     * `UserDictManager::Import`。这样造出的键与引擎自己写的完全一致 —— userdb 的键是
     * `码 + 空格 + <TAB> + 词`（见 `TableDb::format` 的 parser：`trim(code) + " \t" + 词`，
     * 与 `UserDictionary::Lookup` 里 `key[len] == ' '` 的判定对应），而且**不需要改 native**。
     *
     * 合并语义（`UserDbImporter::Put`）：同键取较大频率；该条目此前若被标记删除过，
     * 这次写入会把频率改回正数，也就是"复活"。所以频率调不低（要调低得先删再写）。
     */
    fun addEntry(context: Context, dictName: String, input: EntryInput): Result<Int> =
        applyCodeTable(context, dictName, codeTableText(input.word, input.code, input.commits))

    /**
     * 删除一条词条 —— 写一行频率为 [DELETED_COMMITS] 的码表，由 librime 标记为已删除
     * （tombstone，不是物理删除）：列表、导出与候选都不会再出现它，但记录仍在库里。
     *
     * 与 PC 端一致，被标记删除的词之后若再次被输入并选中就会"复活"
     * （`UserDictionary::UpdateEntry` 里 `if (v.commits < 0) v.commits = -v.commits`），
     * 所以给用户的措辞不能写成"永久删除"。
     */
    fun deleteEntry(context: Context, dictName: String, word: String, code: String): Result<Int> =
        applyCodeTable(context, dictName, codeTableText(word, code, DELETED_COMMITS))

    /** 单行文本码表：`词<TAB>码<TAB>频率`。 */
    internal fun codeTableText(word: String, code: String, commits: Int): String =
        "$word\t$code\t$commits\n"

    /**
     * 把单行码表写进指定词库：与整库导入共用 `importUserDict`，只是文件里只有一行。
     *
     * @return 引擎写入的条目数（正常为 1）；<= 0 说明引擎没接受这一行或打不开词库
     */
    private fun applyCodeTable(context: Context, dictName: String, text: String): Result<Int> =
        runCatching {
            val temp = File(context.cacheDir, EDIT_TEMP_NAME)
            try {
                temp.writeText(text, Charsets.UTF_8)
                val count = RimeEngine.getInstance().importUserDict(dictName, temp.absolutePath)
                if (count <= 0) throw IOException(tr(R.string.s_xierushibai_yinqingmeiyoujiesh_be409))
                count
            } finally {
                temp.delete()
            }
        }

    /**
     * 判断文本是否像 Rime 文本码表（`词<TAB>码[<TAB>频率]`）。
     * 返回 null 表示通过，否则返回给用户看的错误说明。
     *
     * 规则刻意宽松（`#` 注释行与无制表符的行都忽略，方案 `.dict.yaml` 的数据段也能导入），
     * 只挡住"空文件 / 二进制文件 / 完全没有码表行"这三种典型误选。
     */
    internal fun validateImportText(text: String): String? {
        return text.reader().buffered().use(::validateImportReader)
    }

    /** 总文件大小不设上限；只暂存到磁盘，避免文件字节与完整文本同时驻留内存。 */
    internal fun prepareImport(input: InputStream, destination: File) {
        destination.outputStream().use { output -> input.copyTo(output) }
        destination.bufferedReader(Charsets.UTF_8).use(::validateImportReader)?.let { throw IOException(it) }
    }

    private fun validateImportReader(reader: BufferedReader): String? {
        // 词库快照（`<词典名>.userdb.txt`）与码表列序不同：快照是「码 \t 词 \t c=.. d=.. t=..」，
        // 用码表导入器读会把码与词写反。快照请走 同步与备份 → 导入快照（由引擎按时间戳合并）。
        var hasContent = false
        var isSnapshot = false
        var hasEntry = false
        reader.forEachUserDictLine { raw ->
            if ('\u0000' in raw) return tr(R.string.s_bushiwenben_wenjian)
            val line = raw.trim()
            if (line.isEmpty()) return@forEachUserDictLine
            if (!hasContent) {
                isSnapshot = line.startsWith("# Rime user dictionary") &&
                    !line.startsWith("# Rime user dictionary export")
                hasContent = true
            }
            if (!line.startsWith('#')) {
                val parts = line.split('\t', limit = 3)
                if (parts.size >= 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) hasEntry = true
            }
        }
        if (!hasContent) return tr(R.string.s_wenjianshikongde)
        if (isSnapshot) return tr(R.string.s_zheshicikukuaizhao_userdb_txt_21427)
        if (!hasEntry) return tr(R.string.s_meizhaodao_ci_zhibiaofu_ma_ges_1e4af)
        return null
    }

    /**
     * 选默认展示的词库：优先当前方案引用的词典（`wubi86` 方案 → `wubi86.userdb`），
     * 该词典没有用户词库时退回列表第一本（[dictNames] 已按名称升序）。纯函数。
     */
    internal fun pickDefaultDict(dictNames: List<String>, preferred: String?): String? {
        if (dictNames.isEmpty()) return null
        return if (preferred != null && preferred in dictNames) preferred else dictNames.first()
    }

}
