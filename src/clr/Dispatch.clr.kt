/*
 * CLR dispatch core for kotlinx.coroutines: dispatchers, the delay/event-loop machinery, coroutine
 * context assembly, and runBlocking. Templated on upstream `native/src` (Dispatchers/EventLoop/
 * CoroutineContext/Builders/MultithreadedDispatchers), with Kotlin/Native `Worker` replaced by .NET:
 *   dispatch      -> System.Threading.ThreadPool.QueueUserWorkItem
 *   delay/timeout -> System.Threading.Timer
 *   runBlocking   -> park the calling thread on a ManualResetEventSlim ("Parker")
 *   nanoTime      -> System.Diagnostics.Stopwatch
 * Dispatchers.Default/IO delegate to the .NET thread pool (per the port's dispatcher decision).
 */
@file:Suppress("ACTUAL_WITHOUT_EXPECT", "NO_ACTUAL_FOR_EXPECT", "NOTHING_TO_INLINE", "UNCHECKED_CAST")

package kotlinx.coroutines

import kotlinx.coroutines.internal.*
import kotlin.coroutines.*
import System.Threading.ThreadPool
import System.Threading.Timer
import System.Threading.ManualResetEventSlim
import System.Threading.Thread
import System.Diagnostics.Stopwatch
import System.Collections.Concurrent.BlockingCollection

// ==================================================================================================
// Thread parking (LockSupport.park/unpark analog) — one Parker per thread.
// ==================================================================================================
internal class Parker {
    private val ev = ManualResetEventSlim(false)
    fun park(nanos: Long) {
        val ms: Int = when {
            nanos <= 0L -> return
            nanos == Long.MAX_VALUE -> -1
            else -> (nanos / 1_000_000L).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
        }
        ev.Wait(ms)
        ev.Reset()
    }
    fun unpark() { ev.Set() }
}

// Per-thread Parker via the legacy data-slot API (generic ThreadLocal<T> isn't facadegen-injectable).
private val parkerSlot = Thread.AllocateDataSlot()
internal fun currentThreadParker(): Parker {
    val existing = Thread.GetData(parkerSlot)
    if (existing != null) return existing as Parker
    val p = Parker()
    Thread.SetData(parkerSlot, p)
    return p
}

// ==================================================================================================
// nanoTime (monotonic) via Stopwatch.
// ==================================================================================================
private val stopwatchFrequency: Long = Stopwatch.Frequency
internal actual fun nanoTime(): Long =
    (Stopwatch.GetTimestamp().toDouble() / stopwatchFrequency.toDouble() * 1_000_000_000.0).toLong()

// ==================================================================================================
// Dispatchers — Default/IO delegate to the .NET ThreadPool; Main is absent until installed.
// ==================================================================================================
// The installed Main dispatcher, or null for "no Main on this host" (-> MissingMainDispatcher). A UI
// host installs one at startup (WinUI: DispatcherQueue); tests may swap it and reset it with null.
// Written once at startup / between tests and read on every Dispatchers.Main, so a plain var is enough.
private var mainDispatcherOverride: MainCoroutineDispatcher? = null

public actual object Dispatchers {
    public actual val Default: CoroutineDispatcher = ClrDefaultDispatcher
    public actual val Main: MainCoroutineDispatcher get() = mainDispatcherOverride ?: MissingMainDispatcher
    public actual val Unconfined: CoroutineDispatcher get() = kotlinx.coroutines.Unconfined
    internal val IO: CoroutineDispatcher = ClrIoDispatcher
}

// An extension, not a member: `actual object Dispatchers` must keep matching its expect declaration.
public fun Dispatchers.setMain(dispatcher: MainCoroutineDispatcher?) {
    mainDispatcherOverride = dispatcher
}

@Suppress("EXTENSION_SHADOWED_BY_MEMBER")
public actual val Dispatchers.IO: CoroutineDispatcher get() = IO

internal object ClrDefaultDispatcher : CoroutineDispatcher() {
    override fun dispatch(context: CoroutineContext, block: Runnable) {
        ThreadPool.QueueUserWorkItem({ _: Any? -> block.run() })
    }
    override fun toString(): String = "Dispatchers.Default"
}

internal object ClrIoDispatcher : CoroutineDispatcher() {
    override fun dispatch(context: CoroutineContext, block: Runnable) {
        ThreadPool.QueueUserWorkItem({ _: Any? -> block.run() })
    }
    override fun toString(): String = "Dispatchers.IO"
}

private object MissingMainDispatcher : MainCoroutineDispatcher() {
    override val immediate: MainCoroutineDispatcher get() = notImplemented()
    override fun dispatch(context: CoroutineContext, block: Runnable) = notImplemented()
    override fun isDispatchNeeded(context: CoroutineContext): Boolean = notImplemented()
    override fun dispatchYield(context: CoroutineContext, block: Runnable) = notImplemented()
    private fun notImplemented(): Nothing =
        throw NotImplementedError("Dispatchers.Main is missing on the CLR target")
    override fun toString(): String = "Dispatchers.Main[missing]"
}

// ==================================================================================================
// DefaultExecutor / DefaultDelay — the shared timer that powers `delay` for non-Delay dispatchers.
// ==================================================================================================
internal actual object DefaultExecutor : CoroutineDispatcher(), Delay {
    override fun dispatch(context: CoroutineContext, block: Runnable) {
        ThreadPool.QueueUserWorkItem({ _: Any? -> block.run() })
    }

    override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
        val timer = Timer({ _: Any? -> continuation.resume(Unit) }, null, timeMillis.coerceAtLeast(0L), -1L)
        continuation.invokeOnCancellation { timer.Dispose() }
    }

    override fun invokeOnTimeout(timeMillis: Long, block: Runnable, context: CoroutineContext): DisposableHandle {
        val timer = Timer({ _: Any? -> block.run() }, null, timeMillis.coerceAtLeast(0L), -1L)
        return DisposableHandle { timer.Dispose() }
    }

    actual fun enqueue(task: Runnable) {
        dispatch(EmptyCoroutineContext, task)
    }

    override fun toString(): String = "DefaultExecutor"
}

@PublishedApi
internal actual val DefaultDelay: Delay = DefaultExecutor

// ==================================================================================================
// Event loop (runBlocking's in-thread interceptor). EventLoopImplBase is common; we supply the
// platform hooks (unpark/reschedule) and the concrete blocking loop.
// ==================================================================================================
internal actual abstract class EventLoopImplPlatform : EventLoop() {
    protected abstract val parker: Parker

    protected actual fun unpark() {
        parker.unpark()
    }

    protected actual fun reschedule(now: Long, delayedTask: EventLoopImplBase.DelayedTask) {
        DefaultExecutor.invokeOnTimeout(delayNanosToMillis(delayedTask.nanoTime - now), delayedTask, EmptyCoroutineContext)
    }
}

internal class BlockingEventLoop(val parkerField: Parker) : EventLoopImplBase() {
    override val parker: Parker get() = parkerField
}

internal actual fun createEventLoop(): EventLoop = BlockingEventLoop(currentThreadParker())

// ==================================================================================================
// Coroutine context assembly (no debug facilities / thread-context restoration on the CLR yet).
// ==================================================================================================
public actual fun CoroutineScope.newCoroutineContext(context: CoroutineContext): CoroutineContext {
    val combined = coroutineContext + context
    return if (combined !== Dispatchers.Default && combined[ContinuationInterceptor] == null)
        combined + Dispatchers.Default else combined
}

public actual fun CoroutineContext.newCoroutineContext(addedContext: CoroutineContext): CoroutineContext =
    this + addedContext

internal actual inline fun <T> withCoroutineContext(context: CoroutineContext, countOrElement: Any?, block: () -> T): T = block()
internal actual inline fun <T> withContinuationContext(continuation: Continuation<*>, countOrElement: Any?, block: () -> T): T = block()
internal actual fun Continuation<*>.toDebugString(): String = toString()
internal actual val CoroutineContext.coroutineName: String? get() = null

internal actual class UndispatchedCoroutine<in T> actual constructor(
    context: CoroutineContext,
    uCont: Continuation<T>
) : ScopeCoroutine<T>(context, uCont) {
    override fun afterResume(state: Any?) = uCont.resumeWith(recoverResult(state, uCont))
}

// ==================================================================================================
// runBlocking — start the coroutine and park the calling thread, pumping the event loop.
// ==================================================================================================
internal actual fun <T> runBlockingImpl(
    newContext: CoroutineContext, eventLoop: EventLoop?, block: suspend CoroutineScope.() -> T
): T {
    val parker = (eventLoop as? BlockingEventLoop)?.parkerField ?: currentThreadParker()
    val coroutine = BlockingCoroutine<T>(newContext, parker, eventLoop)
    coroutine.start(CoroutineStart.DEFAULT, coroutine, block)
    return coroutine.joinBlocking()
}

private class BlockingCoroutine<T>(
    parentContext: CoroutineContext,
    private val parker: Parker,
    private val eventLoop: EventLoop?
) : AbstractCoroutine<T>(parentContext, true, true) {

    override val isScopedCoroutine: Boolean get() = true

    override fun afterCompletion(state: Any?) {
        // wake up the blocked thread
        parker.unpark()
    }

    fun joinBlocking(): T {
        try {
            eventLoop?.incrementUseCount()
            while (true) {
                val parkNanos = eventLoop?.processNextEvent() ?: Long.MAX_VALUE
                // processNextEvent may lose the unpark flag, so check completion before parking
                if (isCompleted) break
                parker.park(parkNanos)
            }
        } finally {
            eventLoop?.decrementUseCount()
        }
        val state = state.unboxState()
        (state as? CompletedExceptionally)?.let { throw it.cause }
        return state as T
    }
}

// ==================================================================================================
// newFixedThreadPoolContext — a closeable dispatcher backed by N dedicated threads + a blocking queue.
// ==================================================================================================
@DelicateCoroutinesApi
public actual fun newFixedThreadPoolContext(nThreads: Int, name: String): CloseableCoroutineDispatcher {
    require(nThreads >= 1) { "Expected at least one thread, but got: $nThreads" }
    return FixedThreadPoolDispatcher(nThreads, name)
}

private class FixedThreadPoolDispatcher(nThreads: Int, private val name: String) : CloseableCoroutineDispatcher() {
    private val queue = BlockingCollection<Runnable>()

    init {
        var i = 0
        while (i < nThreads) {
            val worker = Thread({ -> runLoop() })
            worker.IsBackground = true
            worker.Name = "$name-$i"
            worker.Start()
            i++
        }
    }

    private fun runLoop() {
        while (true) {
            val task: Runnable = try {
                queue.Take()
            } catch (e: Throwable) {
                return // CompleteAdding was called and the queue is drained
            }
            try {
                task.run()
            } catch (e: Throwable) {
                handleCoroutineException(EmptyCoroutineContext, e)
            }
        }
    }

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        queue.Add(block)
    }

    override fun close() {
        queue.CompleteAdding()
    }

    override fun toString(): String = "FixedThreadPoolDispatcher[$name]"
}
