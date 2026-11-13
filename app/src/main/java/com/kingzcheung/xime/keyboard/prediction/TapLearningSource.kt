package com.kingzcheung.xime.keyboard.prediction

/** 只在同步按键派发作用域携带来源；异步任务必须在入队前捕获，不能按时间猜测。 */
object TapLearningSource {
    private val source = ThreadLocal<Boolean>()
    val trusted: Boolean get() = source.get() == true

    fun <T> withTap(trusted: Boolean, action: () -> T): T {
        val previous = source.get()
        source.set(trusted)
        return try { action() } finally {
            if (previous == null) source.remove() else source.set(previous)
        }
    }
}
