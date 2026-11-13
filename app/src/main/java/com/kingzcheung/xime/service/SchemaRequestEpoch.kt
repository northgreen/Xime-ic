package com.kingzcheung.xime.service

import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicBoolean

/** 焦点恢复合并，但后续焦点变化不能取消用户明确选择的方案。 */
internal class SchemaRequestEpoch {
    data class Request(val switch: Long, val restore: Long?, val initializeAscii: Boolean = false)
    private val switch = AtomicLong()
    private val restore = AtomicLong()
    private val pendingStart = AtomicBoolean()

    fun newRestore(restarting: Boolean = false): Request {
        if (!restarting) pendingStart.set(true)
        return Request(switch.get(), restore.incrementAndGet(), pendingStart.get())
    }
    fun newSwitch() = Request(switch.incrementAndGet(), null).also { restore.incrementAndGet() }
    fun didRestore(request: Request) {
        if (isCurrent(request)) pendingStart.set(false)
    }
    fun isCurrent(request: Request): Boolean = request.switch == switch.get() &&
        (request.restore == null || request.restore == restore.get())
}
