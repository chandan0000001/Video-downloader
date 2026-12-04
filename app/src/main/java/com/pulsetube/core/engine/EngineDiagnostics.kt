package com.pulsetube.core.engine

import android.content.Context
import android.os.Build
import android.system.Os
import android.system.OsConstants
import android.util.Log

enum class MediaEngineId { NEW_PIPE, YT_DLP, QUICK_JS, DIRECT_HTTP, ANDROID_MEDIA, NATIVE_MEDIA, LEGACY_FFMPEG }
enum class EngineState { NOT_REQUESTED, INITIALIZING, READY, UNAVAILABLE, FAILED }
enum class EngineErrorCategory { UNSUPPORTED_FORMAT, INVALID_INPUT, STORAGE, CANCELLED, NATIVE_LOAD, INITIALIZATION, IO, INTERNAL }

class EngineFailure(
    val engine: MediaEngineId,
    val stage: String,
    val category: EngineErrorCategory,
    cause: Throwable
) : Exception("${engine.name} failed at $stage (${category.name})", cause)

/** Logs only runtime/build diagnostics. It deliberately excludes URLs, titles, paths and cookies. */
object EngineDiagnostics {
    private const val TAG = "PulseEngine"

    fun begin(context: Context, engine: MediaEngineId, stage: String) =
        log(context, engine, stage, EngineState.INITIALIZING, null)

    fun success(context: Context, engine: MediaEngineId, stage: String) =
        log(context, engine, stage, EngineState.READY, null)

    fun report(context: Context, engine: MediaEngineId, stage: String, state: EngineState, category: EngineErrorCategory?) =
        log(context, engine, stage, state, category)

    fun failure(context: Context, engine: MediaEngineId, stage: String, error: Throwable) =
        log(context, engine, stage, EngineState.FAILED, classify(error), error)

    fun classify(error: Throwable): EngineErrorCategory = when (error) {
        is kotlinx.coroutines.CancellationException -> EngineErrorCategory.CANCELLED
        is EngineFailure -> error.category
        is SecurityException, is java.io.IOException -> EngineErrorCategory.IO
        is IllegalArgumentException -> EngineErrorCategory.INVALID_INPUT
        is UnsupportedOperationException -> EngineErrorCategory.UNSUPPORTED_FORMAT
        else -> EngineErrorCategory.INTERNAL
    }

    private fun log(
        context: Context,
        engine: MediaEngineId,
        stage: String,
        state: EngineState,
        category: EngineErrorCategory?,
        error: Throwable? = null
    ) {
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"
        val pageSize = runCatching { Os.sysconf(OsConstants._SC_PAGESIZE).toString() }.getOrDefault("unknown")
        val record = "engine=${engine.name} stage=$stage state=${state.name} category=${category?.name ?: "none"} " +
            "abi=$abi sdk=${Build.VERSION.SDK_INT} page_size=$pageSize"
        if (error == null) Log.i(TAG, record) else Log.e(TAG, "$record exception=${error.javaClass.simpleName}")
    }
}
