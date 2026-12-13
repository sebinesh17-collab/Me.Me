package com.example.modules.analytics

import com.example.modules.core.database.AIProviderDao
import com.example.modules.core.database.APIUsageEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class UsageSummary(
    val totalRequests: Int,
    val successfulRequests: Int,
    val failedRequests: Int,
    val totalTokens: Long,
    val totalCostUsd: Double,
    val avgLatencyMs: Long
)

class AnalyticsRepository(private val aiProviderDao: AIProviderDao) {
    fun observeUsageHistory(): Flow<List<APIUsageEntity>> = aiProviderDao.observeUsage()

    fun observeSummary(): Flow<UsageSummary> = aiProviderDao.observeUsage().map { rows ->
        if (rows.isEmpty()) {
            UsageSummary(0, 0, 0, 0L, 0.0, 0L)
        } else {
            val ok = rows.count { it.success }
            val tokens = rows.sumOf { (it.promptTokens + it.completionTokens).toLong() }
            val cost = rows.sumOf { it.estimatedCostUsd }
            val avgLatency = rows.map { it.latencyMs }.average().toLong()
            UsageSummary(
                totalRequests = rows.size,
                successfulRequests = ok,
                failedRequests = rows.size - ok,
                totalTokens = tokens,
                totalCostUsd = cost,
                avgLatencyMs = avgLatency
            )
        }
    }
}
