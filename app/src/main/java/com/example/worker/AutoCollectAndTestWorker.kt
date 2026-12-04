package com.example.worker

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.data.collector.CollectionOrchestrator
import com.example.data.testing.TestingEngine
import com.example.domain.collector.CollectionProgress
import com.example.domain.testing.TestRunAbortReason
import com.example.domain.testing.TestRunOptions
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex

/**
 * Background periodic worker that refreshes enabled config sources and runs the multi-stage
 * testing engine within an ~8-minute WorkManager time budget, prioritizing favorites,
 * never-tested, and oldest-tested configs. Single-flight run mutex lives inside [TestingEngine].
 */
@HiltWorker
class AutoCollectAndTestWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val collectionOrchestrator: CollectionOrchestrator,
    private val testingEngine: TestingEngine
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (!executionMutex.tryLock()) {
            // An identical sync cycle is already in progress; return success for idempotency.
            return Result.success()
        }

        return try {
            if (isStopped) return Result.success()

            collectionOrchestrator.collectAllEnabledFlow().collect { progress ->
                if (progress is CollectionProgress.Completed) {
                    // Completed cleanly
                }
            }

            if (isStopped) return Result.success()

            val testSummary = testingEngine.runTestsOnce(
                TestRunOptions(
                    maxDurationMs = WORKER_TEST_BUDGET_MS,
                    prioritizeForBackground = true
                )
            )
            when (testSummary.abortedReason) {
                TestRunAbortReason.NO_NETWORK -> {
                    if (runAttemptCount < MAX_TRANSIENT_RETRIES) Result.retry() else Result.success()
                }
                TestRunAbortReason.CORE_UNAVAILABLE,
                TestRunAbortReason.NO_CONFIGS_TO_TEST,
                TestRunAbortReason.OUTAGE_GUARD,
                null -> Result.success()
            }
        } catch (_: CancellationException) {
            Result.success()
        } catch (_: Throwable) {
            if (runAttemptCount < MAX_TRANSIENT_RETRIES) Result.retry() else Result.failure()
        } finally {
            if (executionMutex.isLocked) {
                executionMutex.unlock()
            }
        }
    }

    companion object {
        private val executionMutex = Mutex()
        private const val MAX_TRANSIENT_RETRIES = 3
        const val WORKER_TEST_BUDGET_MS = 8L * 60L * 1000L
    }
}
