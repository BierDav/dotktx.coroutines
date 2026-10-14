/*
 * CLR actuals for `kotlinx.coroutines.internal`: locks, atomics, thread-locals, system props,
 * probes, stack-trace recovery (no-op) and the exception-handler registry. Templated on
 * upstream `native/src/internal`, with Kotlin/Native primitives mapped to .NET:
 *   SynchronizedObject/withLock -> System.Threading.Monitor
 *   kotlin.concurrent.AtomicReference -> the atomicfu shim's atomic()
 *   @ThreadLocal Worker storage -> System.Threading.ThreadLocal<T>
 */
@file:Suppress("ACTUAL_WITHOUT_EXPECT", "NO_ACTUAL_FOR_EXPECT", "NOTHING_TO_INLINE", "UNCHECKED_CAST")

package kotlinx.coroutines.internal

import kotlinx.coroutines.*
import kotlinx.atomicfu.*
import kotlin.coroutines.*
import System.Threading.Monitor
import System.Threading.Thread
import System.Console
import System.Environment

// ---- Synchronized --------------------------------------------------------------------------------
// Marker type used as a .NET Monitor lock object.
@InternalCoroutinesApi
public actual open class SynchronizedObject actual constructor()

@PublishedApi
internal actual inline fun <T> synchronizedImpl(lock: SynchronizedObject, block: () -> T): T {
    Monitor.Enter(lock)
    try {
        return block()
    } finally {
        Monitor.Exit(lock)
    }
}

// ---- Concurrent ----------------------------------------------------------------------------------
internal actual typealias ReentrantLock = SynchronizedObject

// Invoke `action` directly (rather than delegating to synchronizedImpl) so the lambda stays in an
// invoke position — an inline fn forwarding its lambda to another inline in a non-invoke position
// currently trips bir2cir's §4.4ii carrier materialization.
internal actual inline fun <T> ReentrantLock.withLock(action: () -> T): T {
    Monitor.Enter(this)
    try {
        return action()
    } finally {
        Monitor.Exit(this)
    }
}

// Native uses a plain HashSet here too (identity is not load-bearing for the callers).
internal actual fun <E> identitySet(expectedSize: Int): MutableSet<E> = HashSet()

// On the CLR, @Volatile is a real volatile field, matching the "benign data race" intent.
internal actual typealias BenignDataRace = kotlin.concurrent.Volatile

internal actual class WorkaroundAtomicReference<V> actual constructor(value: V) {
    private val ref = atomic(value)
    public actual fun get(): V = ref.value
    public actual fun set(value: V) { ref.value = value }
    public actual fun getAndSet(value: V): V = ref.getAndSet(value)
    public actual fun compareAndSet(expected: V, value: V): Boolean = ref.compareAndSet(expected, value)
}

// ---- LocalAtomics --------------------------------------------------------------------------------
internal actual class LocalAtomicInt actual constructor(value: Int) {
    private val iRef = atomic(value)
    actual fun set(value: Int) { iRef.value = value }
    actual fun get(): Int = iRef.value
    actual fun decrementAndGet(): Int = iRef.decrementAndGet()
}

// ---- ThreadLocal ---------------------------------------------------------------------------------
// facadegen does not inject the generic System.Threading.ThreadLocal<T>, so we use the legacy
// per-thread data-slot API (Thread.AllocateDataSlot/GetData/SetData). `slot`'s type
// (LocalDataStoreSlot) can't be named, so it is left to inference.
internal actual class CommonThreadLocal<T> {
    private val slot = Thread.AllocateDataSlot()
    actual fun get(): T = Thread.GetData(slot) as T
    actual fun set(value: T) { Thread.SetData(slot, value) }
}

internal actual fun <T> commonThreadLocal(name: Symbol): CommonThreadLocal<T> = CommonThreadLocal()

// ---- ThreadContext -------------------------------------------------------------------------------
// ThreadContextElement support is not wired on the CLR yet (as on Native): report "no elements".
internal actual fun threadContextElements(context: CoroutineContext): Any = 0

// ---- SystemProps ---------------------------------------------------------------------------------
internal actual fun systemProp(propertyName: String): String? =
    try { System.Environment.GetEnvironmentVariable(propertyName) } catch (e: Throwable) { null }

// ---- ProbesSupport -------------------------------------------------------------------------------
internal actual inline fun <T> probeCoroutineCreated(completion: Continuation<T>): Continuation<T> = completion
internal actual inline fun <T> probeCoroutineResumed(completion: Continuation<T>) { }

// ---- StackTraceRecovery (no-op on non-JVM) -------------------------------------------------------
internal actual fun <E : Throwable> recoverStackTrace(exception: E, continuation: Continuation<*>): E = exception
internal actual fun <E : Throwable> recoverStackTrace(exception: E): E = exception

@PublishedApi
internal actual fun <E : Throwable> unwrap(exception: E): E = exception
internal actual suspend inline fun recoverAndThrow(exception: Throwable): Nothing = throw exception

internal actual interface CoroutineStackFrame {
    public actual val callerFrame: CoroutineStackFrame?
    public actual fun getStackTraceElement(): StackTraceElement?
}

internal actual typealias StackTraceElement = Any

internal actual fun Throwable.initCause(cause: Throwable) {}

// ---- CoroutineExceptionHandlerImpl ---------------------------------------------------------------
private val handlersLock = SynchronizedObject()

internal actual val platformExceptionHandlers: Collection<CoroutineExceptionHandler>
    get() = synchronized(handlersLock) { platformExceptionHandlers_.toList() }

private val platformExceptionHandlers_ = mutableSetOf<CoroutineExceptionHandler>()

internal actual fun ensurePlatformExceptionHandlerLoaded(callback: CoroutineExceptionHandler) {
    synchronized(handlersLock) { platformExceptionHandlers_ += callback }
}

internal actual fun propagateExceptionFinalResort(exception: Throwable) {
    // Last-resort logging: the CLR has no per-thread uncaught-exception handler analog we rely on.
    System.Console.Error.WriteLine(exception.stackTraceToString())
}

internal actual class DiagnosticCoroutineContextException actual constructor(context: CoroutineContext) :
    RuntimeException(context.toString())
