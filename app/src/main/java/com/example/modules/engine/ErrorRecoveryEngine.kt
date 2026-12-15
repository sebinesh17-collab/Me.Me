package com.example.modules.engine

enum class FailureCategory {
    RATE_LIMIT,
    TIMEOUT,
    TRUNCATED_JSON,
    NO_TOOL_CALL_PREMATURE,
    TOOL_ERROR,
    STATIC_DIAGNOSTIC_ERROR,
    AUTH_ERROR,
    EMPTY_RESPONSE,
    UNKNOWN
}

data class RecoveryActionPlan(
    val category: FailureCategory,
    val shouldRetry: Boolean,
    val backoffMs: Long,
    val switchModelOrFallback: Boolean,
    val assignDebuggingAgent: Boolean,
    val correctiveDirective: String
)

class ErrorRecoveryEngine {
    fun classifyFailure(
        errorMessage: String?,
        parseWarning: String? = null,
        finishReason: String? = null,
        prematureDoneDetected: Boolean = false
    ): FailureCategory {
        if (prematureDoneDetected) return FailureCategory.NO_TOOL_CALL_PREMATURE
        if (!parseWarning.isNullOrBlank()) return FailureCategory.TRUNCATED_JSON
        if (finishReason.equals("length", ignoreCase = true) || finishReason.equals("MAX_TOKENS", ignoreCase = true)) {
            return FailureCategory.TRUNCATED_JSON
        }
        val msg = errorMessage?.lowercase().orEmpty()
        return when {
            msg.contains("429") || msg.contains("rate limit") || msg.contains("quota") -> FailureCategory.RATE_LIMIT
            msg.contains("timeout") || msg.contains("timed out") || msg.contains("socket") -> FailureCategory.TIMEOUT
            msg.contains("401") || msg.contains("403") || msg.contains("unauthorized") || msg.contains("invalid api key") -> FailureCategory.AUTH_ERROR
            msg.contains("static") || msg.contains("syntax") || msg.contains("diagnostic") || msg.contains("error(s)") -> FailureCategory.STATIC_DIAGNOSTIC_ERROR
            msg.contains("empty") -> FailureCategory.EMPTY_RESPONSE
            msg.isNotBlank() -> FailureCategory.TOOL_ERROR
            else -> FailureCategory.UNKNOWN
        }
    }

    fun planRecovery(
        category: FailureCategory,
        attemptNumber: Int,
        maxRetries: Int,
        detail: String
    ): RecoveryActionPlan {
        val backoff = when (category) {
            FailureCategory.RATE_LIMIT -> (1_500L * (1 shl attemptNumber.coerceAtMost(3))).coerceAtMost(8_000L)
            FailureCategory.TIMEOUT -> (800L * (attemptNumber + 1)).coerceAtMost(4_000L)
            FailureCategory.EMPTY_RESPONSE -> 400L
            else -> 0L
        }
        val retriesLeft = attemptNumber < maxRetries
        return when (category) {
            FailureCategory.RATE_LIMIT -> RecoveryActionPlan(
                category = category,
                shouldRetry = retriesLeft,
                backoffMs = backoff,
                switchModelOrFallback = true,
                assignDebuggingAgent = false,
                correctiveDirective = "Provider rate limit hit ($detail). Switching to fallback provider/model after backoff and continuing task."
            )
            FailureCategory.TIMEOUT -> RecoveryActionPlan(
                category = category,
                shouldRetry = retriesLeft,
                backoffMs = backoff,
                switchModelOrFallback = true,
                assignDebuggingAgent = false,
                correctiveDirective = "Network timeout occurred ($detail). Break large file edits into smaller write_file/patch_file calls and continue."
            )
            FailureCategory.TRUNCATED_JSON -> RecoveryActionPlan(
                category = category,
                shouldRetry = true,
                backoffMs = 0L,
                switchModelOrFallback = false,
                assignDebuggingAgent = false,
                correctiveDirective = "Previous response JSON or tool_call block was truncated ($detail). Re-emit concise, complete tool_call JSON one file or small batch at a time."
            )
            FailureCategory.NO_TOOL_CALL_PREMATURE -> RecoveryActionPlan(
                category = category,
                shouldRetry = true,
                backoffMs = 0L,
                switchModelOrFallback = false,
                assignDebuggingAgent = false,
                correctiveDirective = "Completion rejected: tasks or verification checks remain incomplete ($detail). Emit the next concrete tool_call(s) immediately."
            )
            FailureCategory.STATIC_DIAGNOSTIC_ERROR -> RecoveryActionPlan(
                category = category,
                shouldRetry = true,
                backoffMs = 0L,
                switchModelOrFallback = false,
                assignDebuggingAgent = true,
                correctiveDirective = "Static diagnostics reported code errors ($detail). Debugging Agent must read the affected files, patch all syntax/brace/JSON issues, and re-run run_diagnostics."
            )
            FailureCategory.AUTH_ERROR -> RecoveryActionPlan(
                category = category,
                shouldRetry = retriesLeft,
                backoffMs = 0L,
                switchModelOrFallback = true,
                assignDebuggingAgent = false,
                correctiveDirective = "Authentication failed on provider ($detail). Trying next configured fallback provider."
            )
            FailureCategory.EMPTY_RESPONSE -> RecoveryActionPlan(
                category = category,
                shouldRetry = retriesLeft,
                backoffMs = backoff,
                switchModelOrFallback = true,
                assignDebuggingAgent = false,
                correctiveDirective = "Provider returned an empty response ($detail). Switching/retrying with explicit tool directive."
            )
            else -> RecoveryActionPlan(
                category = category,
                shouldRetry = retriesLeft,
                backoffMs = 250L,
                switchModelOrFallback = false,
                assignDebuggingAgent = true,
                correctiveDirective = "Tool/execution error occurred ($detail). Inspect error output, adjust strategy, and repair cleanly."
            )
        }
    }
}
