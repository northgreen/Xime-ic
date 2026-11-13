package com.kingzcheung.xime.settings

import com.kingzcheung.xime.R
import com.kingzcheung.xime.i18n.tr
import java.io.IOException
import java.io.Reader

/** 只约束单条异常记录，不限制词库总大小，避免无换行数据撑爆readLine。 */
internal const val MAX_USER_DICT_LINE_CHARS = 64 * 1024

internal inline fun Reader.forEachUserDictLine(action: (String) -> Unit) {
    val chunk = CharArray(8192)
    val line = StringBuilder()
    while (true) {
        val count = read(chunk)
        if (count < 0) break
        for (i in 0 until count) {
            val ch = chunk[i]
            if (ch == '\n' || ch == '\r') {
                action(line.toString())
                line.setLength(0)
            } else {
                if (line.length >= MAX_USER_DICT_LINE_CHARS) throw IOException(tr(R.string.s_user_dict_line_too_long))
                line.append(ch)
            }
        }
    }
    if (line.isNotEmpty()) action(line.toString())
}
