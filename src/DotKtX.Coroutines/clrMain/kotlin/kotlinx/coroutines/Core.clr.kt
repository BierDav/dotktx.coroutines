/*
 * CLR actuals for the root `kotlinx.coroutines` package: the small, mostly platform-independent
 * declarations. Templated on the upstream `native/src` source set (single-runtime, no reflection),
 * with Kotlin/Native primitives swapped for .NET (System.*) equivalents.
 */
@file:Suppress("ACTUAL_WITHOUT_EXPECT", "NO_ACTUAL_FOR_EXPECT")

package kotlinx.coroutines

import kotlinx.coroutines.internal.*
import kotlin.coroutines.*

// ---- Runnable / SchedulerTask / CloseableCoroutineDispatcher -------------------------------------
public actual fun interface Runnable {
    public actual fun run()
}

internal actual abstract class SchedulerTask : Runnable

@ExperimentalCoroutinesApi
public actual abstract class CloseableCoroutineDispatcher actual constructor() : CoroutineDispatcher(), AutoCloseable {
    public actual abstract override fun close()
}

// ---- Debug ---------------------------------------------------------------------------------------
internal actual val DEBUG: Boolean = false

// Debug-only (DEBUG is always false here), so a plain hashCode is sufficient.
internal actual val Any.hexAddress: String
    get() = hashCode().toUInt().toString(16)

internal actual val Any.classSimpleName: String
    get() = this::class.simpleName ?: "Unknown"

internal actual inline fun assert(value: () -> Boolean) {}

// ---- Exceptions ----------------------------------------------------------------------------------
public actual typealias CancellationException = kotlin.coroutines.cancellation.CancellationException

@Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
@kotlin.internal.LowPriorityInOverloadResolution
public actual fun CancellationException(message: String?, cause: Throwable?): CancellationException =
    CancellationException(message, cause)

internal actual class JobCancellationException public actual constructor(
    message: String,
    cause: Throwable?,
    internal actual val job: Job
) : CancellationException(message, cause) {
    override fun toString(): String = "${super.toString()}; job=$job"
    override fun equals(other: Any?): Boolean =
        other === this ||
            other is JobCancellationException && other.message == message && other.job == job && other.cause == cause
    override fun hashCode(): Int =
        (message!!.hashCode() * 31 + job.hashCode()) * 31 + (cause?.hashCode() ?: 0)
}

// For use in tests; stack-trace recovery is a JVM-only debug feature.
internal actual val RECOVER_STACK_TRACES: Boolean = false

// Darwin-only autorelease-pool hook; a plain pass-through everywhere else.
internal actual inline fun platformAutoreleasePool(crossinline block: () -> Unit) = block()
