/*
 * CLR actuals for `kotlinx.coroutines.flow.internal` — SafeCollector and the flow control-flow
 * exceptions. Identical to the upstream `native/src/flow/internal` actuals (fully portable).
 */
@file:Suppress("ACTUAL_WITHOUT_EXPECT", "NO_ACTUAL_FOR_EXPECT")

package kotlinx.coroutines.flow.internal

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlin.coroutines.*

internal actual class SafeCollector<T> actual constructor(
    internal actual val collector: FlowCollector<T>,
    internal actual val collectContext: CoroutineContext
) : FlowCollector<T> {

    internal actual val collectContextSize = collectContext.fold(0) { count, _ -> count + 1 }
    private var lastEmissionContext: CoroutineContext? = null

    actual override suspend fun emit(value: T) {
        val currentContext = currentCoroutineContext()
        currentContext.ensureActive()
        if (lastEmissionContext !== currentContext) {
            checkContext(currentContext)
            lastEmissionContext = currentContext
        }
        collector.emit(value)
    }

    public actual fun releaseIntercepted() {
    }
}

internal actual class AbortFlowException actual constructor(
    actual val owner: Any
) : CancellationException("Flow was aborted, no more elements needed")

internal actual class ChildCancelledException : CancellationException("Child of the scoped flow was cancelled")
