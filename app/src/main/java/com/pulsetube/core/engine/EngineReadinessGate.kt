package com.pulsetube.core.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Independent, concurrency-safe lazy initializer for an optional engine. */
class EngineReadinessGate(
    private val engine: MediaEngineId,
    private val report: (EngineState, EngineErrorCategory?) -> Unit = { _, _ -> }
) {
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(EngineState.NOT_REQUESTED)
    val state: StateFlow<EngineState> = mutableState.asStateFlow()

    suspend fun await(initialize: suspend () -> Unit) {
        if (mutableState.value == EngineState.READY) return
        mutex.withLock {
            if (mutableState.value == EngineState.READY) return
            mutableState.value = EngineState.INITIALIZING
            report(EngineState.INITIALIZING, null)
            try {
                initialize()
                mutableState.value = EngineState.READY
                report(EngineState.READY, null)
            } catch (cancelled: CancellationException) {
                mutableState.value = EngineState.NOT_REQUESTED
                report(EngineState.NOT_REQUESTED, EngineErrorCategory.CANCELLED)
                throw cancelled
            } catch (failure: LinkageError) {
                mutableState.value = EngineState.FAILED
                report(EngineState.FAILED, EngineErrorCategory.NATIVE_LOAD)
                throw EngineFailure(engine, "initialize", EngineErrorCategory.NATIVE_LOAD, failure)
            } catch (failure: Exception) {
                mutableState.value = EngineState.FAILED
                report(EngineState.FAILED, EngineErrorCategory.INITIALIZATION)
                throw EngineFailure(engine, "initialize", EngineErrorCategory.INITIALIZATION, failure)
            }
        }
    }
}
