import System.Threading.ThreadPool
import System.Threading.Thread
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.atomicArrayOfNulls
import kotlinx.atomicfu.update
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.setMain
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.newFixedThreadPoolContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext

private fun assertTrue(value: Boolean, message: String) {
    if (!value) throw IllegalStateException(message)
}

private fun <T> assertEquals(expected: T, actual: T, message: String) {
    if (expected != actual) {
        throw IllegalStateException("$message: expected=$expected actual=$actual")
    }
}

private fun <T> assertListEquals(expected: List<T>, actual: List<T>, message: String) {
    assertEquals(expected.size, actual.size, "$message size")
    var index = 0
    while (index < expected.size) {
        assertEquals(expected[index], actual[index], "$message[$index]")
        index++
    }
}

private fun passed(name: String) {
    println("PASS $name")
}

private class RecordingDispatcher : CoroutineDispatcher() {
    val dispatchCount = atomic(0)

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        dispatchCount.incrementAndGet()
        ThreadPool.QueueUserWorkItem { _: Any? -> block.run() }
    }
}

// Stand-in for a real UI-thread dispatcher (WinUI DispatcherQueue): a Main dispatcher that only has
// to be installable via Dispatchers.setMain and to record that the dispatch went through it.
private class StubMainDispatcher : MainCoroutineDispatcher() {
    val dispatchCount = atomic(0)

    override val immediate: MainCoroutineDispatcher get() = this

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        dispatchCount.incrementAndGet()
        ThreadPool.QueueUserWorkItem { _: Any? -> block.run() }
    }
}

fun main() {
    runBlocking {
        passed("runBlocking")

        var launched = 0
        val job = launch {
            delay(5)
            launched = 1
        }
        job.join()
        assertEquals(1, launched, "launch body did not complete before join")
        passed("launch/join")

        val answer = async {
            delay(5)
            42
        }.await()
        assertEquals(42, answer, "async result")
        passed("async/await")

        supervisorScope {
            val pending = CompletableDeferred<Int>()
            val failing = CompletableDeferred<Int>()
            val waiting = async(start = CoroutineStart.UNDISPATCHED) {
                awaitAll(pending, failing)
            }
            failing.completeExceptionally(IllegalArgumentException("awaitAll-boom"))
            val failure = try {
                waiting.await()
                "missing"
            } catch (e: IllegalArgumentException) {
                e.message ?: "null"
            }
            assertEquals("awaitAll-boom", failure, "awaitAll did not propagate the later failure")

            val cancelledWait = launch(start = CoroutineStart.UNDISPATCHED) { awaitAll(pending) }
            cancelledWait.cancelAndJoin()
            assertTrue(cancelledWait.isCancelled && pending.isActive, "awaitAll cancellation leaked to a deferred")
            pending.complete(42)
        }
        passed("awaitAll/failure-and-cancellation")

        val delayOrder = mutableListOf("entered")
        val delayed = async(start = CoroutineStart.UNDISPATCHED) {
            delay(25)
            delayOrder.add("resumed")
        }
        delayOrder.add("returned")
        assertListEquals(listOf("entered", "returned"), delayOrder, "delay resumed synchronously")
        delayed.await()
        assertListEquals(listOf("entered", "returned", "resumed"), delayOrder, "delay did not resume")
        passed("delay/asynchronous-resume")

        var cancellationFinally = false
        val cancelled = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                delay(60_000)
            } finally {
                cancellationFinally = true
            }
        }
        cancelled.cancel()
        cancelled.join()
        assertTrue(cancelled.isCancelled, "cancelled job is not marked cancelled")
        assertTrue(cancellationFinally, "cancellation did not execute finally")

        val failure = supervisorScope {
            val failing = async {
                delay(5)
                throw IllegalArgumentException("async-boom")
            }
            try {
                failing.await()
                "missing"
            } catch (e: IllegalArgumentException) {
                e.message ?: "null"
            }
        }
        assertEquals("async-boom", failure, "async exception propagation")

        var launchFailure = ""
        try {
            coroutineScope {
                launch {
                    delay(5)
                    throw IllegalStateException("launch-boom")
                }
            }
        } catch (e: IllegalStateException) {
            launchFailure = e.message ?: "null"
        }
        assertEquals("launch-boom", launchFailure, "launch exception propagation")
        passed("cancellation/exception-propagation")

        val dispatcher = RecordingDispatcher()
        val contextResult = withContext(dispatcher) {
            val current = coroutineContext[ContinuationInterceptor]
            assertTrue(current === dispatcher, "withContext lost its continuation interceptor")
            "intercepted"
        }
        assertEquals("intercepted", contextResult, "withContext result")
        assertTrue(dispatcher.dispatchCount.value > 0, "custom dispatcher did not intercept continuation")

        val defaultContext = withContext(Dispatchers.Default) {
            coroutineContext[ContinuationInterceptor] === Dispatchers.Default
        }
        assertTrue(defaultContext, "Dispatchers.Default not installed by withContext")
        passed("withContext/continuation-interception")

        val fixedPool = newFixedThreadPoolContext(2, "smoke-pool")
        try {
            val fixedResult = withContext(fixedPool) {
                assertTrue(Thread.CurrentThread.IsBackground, "fixed pool worker is not a background thread")
                assertTrue(Thread.CurrentThread.Name?.startsWith("smoke-pool-") == true, "fixed pool worker name")
                delay(5)
                assertTrue(Thread.CurrentThread.Name?.startsWith("smoke-pool-") == true, "fixed pool lost its worker after delay")
                42
            }
            assertEquals(42, fixedResult, "fixed pool result")
        } finally {
            fixedPool.close()
        }
        passed("dispatchers/fixed-thread-pool")

        val stubMain = StubMainDispatcher()
        Dispatchers.setMain(stubMain)
        assertTrue(Dispatchers.Main === stubMain, "setMain did not install the Main dispatcher")
        val mainResult = withContext(Dispatchers.Main) {
            val current = coroutineContext[ContinuationInterceptor]
            assertTrue(current === stubMain, "withContext(Dispatchers.Main) lost the installed dispatcher")
            "main-dispatched"
        }
        assertEquals("main-dispatched", mainResult, "withContext(Dispatchers.Main) result")
        assertTrue(stubMain.dispatchCount.value > 0, "installed Main dispatcher never saw a dispatch")
        Dispatchers.setMain(null)
        assertEquals(
            "Dispatchers.Main[missing]",
            Dispatchers.Main.toString(),
            "setMain(null) did not restore the missing Main dispatcher"
        )
        passed("dispatchers/setMain-round-trip")

        val channel = Channel<Int>(1)
        val sender = launch {
            channel.send(10)
            channel.send(20)
            channel.close()
        }
        assertEquals(10, channel.receive(), "first channel receive")
        assertEquals(20, channel.receive(), "second channel receive")
        sender.join()
        assertTrue(channel.receiveCatching().isClosed, "closed channel did not report closure")

        val waitingChannel = Channel<Int>()
        val waitingReceiver = launch(start = CoroutineStart.UNDISPATCHED) {
            waitingChannel.receive()
        }
        waitingReceiver.cancelAndJoin()
        assertTrue(waitingReceiver.isCancelled, "blocked channel receiver was not cancelled")
        waitingChannel.cancel()
        passed("channel/send-receive-close-cancellation")

        val flowResult = flow {
            emit(1)
            emit(2)
            emit(3)
            emit(4)
        }.map { it * 3 }.take(3).toList(mutableListOf())
        assertListEquals(listOf(3, 6, 9), flowResult, "flow/map/take/toList")
        val source: () -> Int = { 7 }
        val suspendingSource: suspend () -> Int = {
            delay(5)
            11
        }
        assertListEquals(listOf(7), source.asFlow().toList(mutableListOf()), "function/asFlow")
        assertListEquals(listOf(11), suspendingSource.asFlow().toList(mutableListOf()), "suspend-function/asFlow")
        passed("flow/operators")

        val suspensionOrder = mutableListOf<String>()
        try {
            suspensionOrder.add("try-before")
            delay(5)
            suspensionOrder.add("try-after")
            throw IllegalStateException("ordered")
        } catch (e: IllegalStateException) {
            suspensionOrder.add("catch-before")
            delay(5)
            suspensionOrder.add("catch-after")
        } finally {
            suspensionOrder.add("finally-before")
            delay(5)
            suspensionOrder.add("finally-after")
        }
        assertListEquals(
            listOf(
                "try-before",
                "try-after",
                "catch-before",
                "catch-after",
                "finally-before",
                "finally-after"
            ),
            suspensionOrder,
            "try/catch/finally suspension order"
        )
        passed("try-catch-finally/across-suspension")

        val scalar = atomic(1)
        assertTrue(scalar.compareAndSet(1, 5), "atomic scalar CAS")
        scalar.update { it + 7 }
        assertEquals(12, scalar.value, "atomic scalar update")

        @Suppress("DEPRECATION")
        val array = atomicArrayOfNulls<String>(2)
        array[1].value = "array-ok"
        assertEquals("array-ok", array[1].value, "atomic array access")
        passed("atomicfu/scalar-and-array")
    }

    println("ALL PASS")
}
