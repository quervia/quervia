package de.quervia.app.planner

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Runs one request at a time: a new one, or [cancel], drops the answer of the one before. */
internal class LatestRequest(private val scope: CoroutineScope) {
    private var job: Job? = null
    private var generation = 0
    val running get() = job?.isActive == true

    fun cancel() {
        generation++
        job?.cancel()
    }

    fun <T> launch(work: suspend () -> T, deliver: (Result<T>) -> Unit) {
        cancel()
        val id = generation
        job = scope.launch {
            val result = try {
                Result.success(work())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (
                // Every failure goes to the caller, which words it for the user.
                @Suppress("TooGenericExceptionCaught")
                error: Exception
            ) {
                Result.failure(error)
            }
            if (id == generation) deliver(result)
        }
    }
}
