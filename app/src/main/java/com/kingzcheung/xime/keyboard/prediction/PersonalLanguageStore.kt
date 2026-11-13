package com.kingzcheung.xime.keyboard.prediction

import android.content.Context
import android.util.AtomicFile
import com.kingzcheung.xime.util.FileLogger
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.ArrayDeque
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Memory-only prediction reads; one private worker owns all disk operations. */
object PersonalLanguageStore {
    private const val TAG = "PersonalLanguageStore"
    private const val MAX_PENDING = 256
    private const val BATCH_SIZE = 64
    private val dispatcher = Executors.newSingleThreadExecutor { task ->
        Thread(task, "personal-language-store").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val modelLock = Any()
    private val queueLock = Any()
    private val model = PersonalNextKeyModel()
    private val pending = ArrayDeque<Observation>()
    private val mutableRevision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = mutableRevision.asStateFlow()

    @Volatile private var loaded = false
    private var file: AtomicFile? = null // Worker only.
    @Volatile private var currentGeneration = 0L
    val generation: Long get() = currentGeneration
    private var drainScheduled = false // Guarded by queueLock.
    private var overflowReported = false // Guarded by queueLock.

    suspend fun load(context: Context) = withContext(Dispatchers.IO) {
        val destination = File(context.applicationContext.filesDir, "prediction/personal_language.json")
        withContext(dispatcher) worker@{
            if (loaded) return@worker
            loadOnWorker(destination)
        }
    }

    fun blend(schema: String, ascii: Boolean, prefix: String, base: Map<Char, Float>): Map<Char, Float> {
        if (!loaded) return base
        return synchronized(modelLock) { model.blend(schema, ascii, prefix, base) }
    }

    /** Before initial load, bounded observations wait without ever creating an empty disk state. */
    fun observeConfirmed(schema: String, ascii: Boolean, code: String, expectedGeneration: Long = generation) {
        // Bound retained input as well as queue length; semantic normalization belongs to the model.
        if (!PersonalLanguageState.validMode(schema, ascii) || code.length !in 1..128) return
        synchronized(queueLock) {
            if (expectedGeneration != currentGeneration) return
            if (pending.size == MAX_PENDING) {
                if (!overflowReported) {
                    FileLogger.w(TAG, "Observation queue full; dropping excess observations")
                    overflowReported = true
                }
                return
            }
            pending.addLast(Observation(schema, ascii, code, expectedGeneration))
            scheduleDrainLocked()
        }
    }

    suspend fun clear(context: Context) = withContext(Dispatchers.IO) {
        val destination = File(context.applicationContext.filesDir, "prediction/personal_language.json")
        withContext(dispatcher) {
            // No previous write can run after this block: writes and clears share this worker.
            synchronized(queueLock) {
                currentGeneration++
                pending.clear()
                overflowReported = false
            }
            synchronized(modelLock) { model.clear() }
            val target = file ?: AtomicFile(destination).also { file = it }
            loaded = true
            mutableRevision.value++
            try {
                target.delete()
                if (listOf(destination, File(destination.path + ".bak"), File(destination.path + ".new")).any { it.exists() }) {
                    throw IOException("Personal language deletion incomplete")
                }
            } catch (failure: Exception) {
                report("clear", failure)
                throw failure
            }
        }
    }

    /** Barrier includes every pending batch and its save; pre-load observations remain deferred. */
    internal suspend fun awaitIdle() = withContext(dispatcher) {
        if (loaded) while (hasPending()) drainBatch()
    }

    private fun loadOnWorker(destination: File) {
        val target = AtomicFile(destination)
        file = target
        val entries = try {
            target.openRead().use(PersonalLanguageState::read)
        } catch (missing: FileNotFoundException) {
            if (destination.exists() || File(destination.path + ".bak").exists()) report("load", missing)
            else FileLogger.i(TAG, "No personal language state; starting empty")
            emptyList()
        } catch (failure: Exception) {
            report("load", failure)
            emptyList()
        }
        synchronized(modelLock) { model.restore(entries) }
        loaded = true
        mutableRevision.value++
        synchronized(queueLock) { scheduleDrainLocked() }
    }

    private fun scheduleDrainLocked() {
        if (!loaded || drainScheduled || pending.isEmpty()) return
        drainScheduled = true
        scope.launch {
            try {
                drainBatch()
            } catch (failure: Exception) {
                report("observe", failure)
            } finally {
                synchronized(queueLock) {
                    drainScheduled = false
                    scheduleDrainLocked()
                }
            }
        }
    }

    private fun hasPending(): Boolean = synchronized(queueLock) { pending.isNotEmpty() }

    private fun drainBatch() {
        val batch = synchronized(queueLock) {
            List(minOf(BATCH_SIZE, pending.size)) { pending.removeFirst() }.also {
                overflowReported = false
            }
        }
        var changed = false
        for (observation in batch) {
            if (observation.generation != currentGeneration) continue
            val observed = synchronized(modelLock) {
                model.observe(observation.schema, observation.ascii, observation.code)
            }
            if (observed) {
                changed = true
                mutableRevision.value++
            }
        }
        if (!changed) return
        val snapshot = synchronized(modelLock) { model.entries().toList() }
        save(snapshot)
    }

    private fun save(entries: List<PersonalNextKeyModel.Entry>) {
        val target = file ?: return
        try {
            val bytes = PersonalLanguageState.encode(entries)
            val parent = target.baseFile.parentFile ?: throw IOException("Missing personal language directory")
            if (!parent.isDirectory && !parent.mkdirs()) throw IOException("Cannot create personal language directory")
            val output = target.startWrite()
            try {
                output.write(bytes)
                target.finishWrite(output)
            } catch (failure: Exception) {
                target.failWrite(output)
                throw failure
            }
        } catch (failure: Exception) {
            report("save", failure)
        }
    }

    // Parser exceptions can embed user input; report only operation and exception type.
    private fun report(operation: String, failure: Exception) {
        FileLogger.e(TAG, "$operation failed (${failure.javaClass.simpleName}); personal language state unavailable")
    }

    private data class Observation(val schema: String, val ascii: Boolean, val code: String, val generation: Long)
}
