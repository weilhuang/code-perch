package org.codeperch.analysis.idea

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.codeperch.analysis.core.SharedReviews
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.TimeUnit

/** 每项目独立。先记变更序号再读队列，读取和挂起之间的授权也能唤醒等待。 */
class RequestWaits {
    private val changes = MutableStateFlow(0L)
    internal data class Key(val session: String, val waitId: String)
    private val named = ConcurrentHashMap<Key, AtomicBoolean>()
    private val slots = Semaphore(4)

    fun changed() = changes.update { if (it < 0) it else it + 1 }
    fun close() { changes.value = -1 }

    internal fun cancel(key: Key): Boolean {
        val active = named[key] ?: return false
        active.set(true)
        changed()
        return true
    }

    internal suspend fun await(session: AnalysisSession, analysisId: String, cursor: String, timeoutMs: Int, key: Key?): SharedReviews.Requests {
        if (timeoutMs !in 0..30_000) throw IOException("INVALID_REQUEST")
        if (!slots.tryAcquire()) throw IOException("BUSY")
        val cancelled = AtomicBoolean(false)
        try {
            if (key != null && named.putIfAbsent(key, cancelled) != null) throw IOException("REQUEST_CONFLICT")
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong())
            while (true) {
                val observed = changes.value
                if (cancelled.get()) throw IOException("WAIT_CANCELLED")
                if (observed < 0) throw IOException("WRONG_PROJECT")
                val page = withContext(Dispatchers.IO) { session.shared.requests(session.store(), analysisId, cursor) }
                if (cancelled.get()) throw IOException("WAIT_CANCELLED")
                if (changes.value < 0) throw IOException("WRONG_PROJECT")
                val remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                if (page.items().isNotEmpty() || remaining <= 0) return page
                // 存在授权时也核对其他进程的提交和租约到期。无授权时仅靠本项目事件唤醒。
                val pause = if (session.shared.hasGrants()) minOf(remaining, 2000L) else remaining
                withTimeoutOrNull(pause) { changes.first { it != observed } }
            }
        } finally {
            if (key != null) named.remove(key, cancelled)
            slots.release()
        }
    }
}
