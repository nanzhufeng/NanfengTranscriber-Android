package com.nanzhufeng.transcriber.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nanzhufeng.transcriber.domain.invocation.AsrInvocationRecord
import com.nanzhufeng.transcriber.domain.invocation.AsrInvocationStatus
import com.nanzhufeng.transcriber.ui.components.SectionHeading
import com.nanzhufeng.transcriber.ui.components.SettingsPageHeader
import com.nanzhufeng.transcriber.ui.components.SubtleActionButton
import com.nanzhufeng.transcriber.ui.components.WorkbenchCard
import com.nanzhufeng.transcriber.ui.theme.SettingsPageBackground
import java.text.SimpleDateFormat
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Date
import java.util.Locale

/** Mirrors 南枫 AI's content-free invocation ledger, grouped by complete source file. */
@Composable
fun AsrInvocationLedgerEntry(records: List<AsrInvocationRecord>, onOpen: () -> Unit) {
    val fileCount = records.distinctBy(AsrInvocationRecord::fileGroupKey).size
    WorkbenchCard(modifier = Modifier.fillMaxWidth()) {
        SectionHeading(title = "调用记录")
        Spacer(Modifier.height(6.dp))
        Text(
            "按完整文件记录云端转写；后台分段不会单独显示。不会保存 API Key、音频或转写内容。",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
        SubtleActionButton(
            onClick = onOpen,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        ) {
            Icon(Icons.AutoMirrored.Outlined.ReceiptLong, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(8.dp))
            Text(if (fileCount == 0) "查看调用记录" else "查看调用记录（$fileCount）")
        }
    }
}

@Composable
fun AsrInvocationHistoryScreen(records: List<AsrInvocationRecord>, onBack: () -> Unit) {
    val fileRecords = records.toFileInvocationGroups()
    BackHandler(onBack = onBack)
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = SettingsPageBackground,
        tonalElevation = 0.dp,
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(top = 14.dp)) {
            SettingsPageHeader(title = "调用记录", onBack = onBack)
            Text(
                "仅显示本机安全运行元数据。",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            when {
                fileRecords.isEmpty() -> WorkbenchCard(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    contentPadding = PaddingValues(0.dp),
                ) { EmptyAsrInvocationLedger() }
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(fileRecords, key = FileInvocationGroup::key) { record ->
                        WorkbenchCard(modifier = Modifier.fillMaxWidth()) {
                            AsrInvocationLedgerRow(record)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyAsrInvocationLedger() {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 56.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            Icons.AutoMirrored.Outlined.ReceiptLong,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(36.dp),
        )
        Text("尚无本地调用记录", fontWeight = FontWeight.Medium)
        Text(
            "当前未发出任何真实云端转写请求。",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun AsrInvocationLedgerRow(record: FileInvocationGroup) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (record.latest.status == AsrInvocationStatus.SUCCEEDED) "成功" else "失败",
                color = if (record.latest.status == AsrInvocationStatus.SUCCEEDED) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.weight(1f))
            Text(
                formatInvocationTime(record.latest.completedAtMillis),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall,
            )
        }
        Text(record.sourceDisplayName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        Text("百炼官方 · ${record.latest.modelId}", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        Text(
            if (record.requestCount == 0) "音频上传失败 · 尚未提交识别 · 耗时 ${formatInvocationDuration(record.durationMillis)}"
            else "完整文件 · 已记录分段 ${record.requestCount} 个 · 耗时 ${formatInvocationDuration(record.durationMillis)} · ${record.usageLabel()}",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            record.estimatedCostLabel(),
            color = if (record.estimatedCostMicros == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.tertiary,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
        )
        record.latest.errorCode?.let { code ->
            Text(
                "原因：${code.safeErrorLabel()}",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

private fun FileInvocationGroup.usageLabel(): String = when {
    totalTokens != null -> "Token：$totalTokens"
    inputTokens != null || outputTokens != null -> "输入 Token：${inputTokens ?: "未提供"} · 输出 Token：${outputTokens ?: "未提供"}"
    else -> "Token：暂无完整用量"
}

private fun FileInvocationGroup.estimatedCostLabel(): String {
    val micros = estimatedCostMicros ?: return "费用估算：暂无完整费用数据"
    if (costCurrencyCode != "CNY") return "费用估算：暂无完整费用数据"
    val yuan = BigDecimal.valueOf(micros)
        .divide(BigDecimal("1000000"))
        .setScale(6, RoundingMode.HALF_UP)
        .stripTrailingZeros()
        .toPlainString()
    return "已记录用量估算：≈ ¥$yuan（估算）"
}

private data class FileInvocationGroup(
    val key: String,
    val sourceDisplayName: String,
    val latest: AsrInvocationRecord,
    val requestCount: Int,
    val durationMillis: Long,
    val inputTokens: Long?,
    val outputTokens: Long?,
    val totalTokens: Long?,
    val costCurrencyCode: String?,
    val estimatedCostMicros: Long?,
)

private fun AsrInvocationRecord.fileGroupKey(): String = taskId.ifBlank { id }

private fun List<AsrInvocationRecord>.toFileInvocationGroups(): List<FileInvocationGroup> =
    groupBy(AsrInvocationRecord::fileGroupKey)
        .map { (key, attempts) ->
            val latest = attempts.maxBy(AsrInvocationRecord::completedAtMillis)
            FileInvocationGroup(
                key = key,
                sourceDisplayName = latest.sourceDisplayName.ifBlank { "迁移前调用记录" },
                latest = latest,
                requestCount = attempts.sumOf(AsrInvocationRecord::requestCount),
                durationMillis = attempts.sumOf(AsrInvocationRecord::durationMillis),
                inputTokens = attempts.map(AsrInvocationRecord::inputTokens).completeSumOrNull(),
                outputTokens = attempts.map(AsrInvocationRecord::outputTokens).completeSumOrNull(),
                totalTokens = attempts.map(AsrInvocationRecord::totalTokens).completeSumOrNull(),
                costCurrencyCode = attempts.mapNotNull(AsrInvocationRecord::costCurrencyCode)
                    .distinct().singleOrNull(),
                estimatedCostMicros = attempts.map(AsrInvocationRecord::estimatedCostMicros).completeSumOrNull(),
            )
        }
        .sortedByDescending { it.latest.completedAtMillis }

private fun List<Long?>.completeSumOrNull(): Long? =
    if (isEmpty() || any { it == null }) null else sumOf { requireNotNull(it) }

private fun formatInvocationTime(value: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.SIMPLIFIED_CHINESE).format(Date(value))

private fun formatInvocationDuration(value: Long): String = when {
    value < 1_000L -> "${value} ms"
    else -> "%.2f 秒".format(Locale.ROOT, value / 1_000.0)
}

private fun String.safeErrorLabel(): String = when {
    this == "FILETRANS_UPLOAD_POLICY_TIMEOUT" -> "获取上传凭证超时（已自动重试一次）"
    this == "FILETRANS_UPLOAD_POLICY_NETWORK" -> "获取上传凭证时连接中断（已自动重试一次）"
    this == "FILETRANS_UPLOAD_POLICY_DNS" -> "上传凭证地址无法解析"
    this == "FILETRANS_UPLOAD_POLICY_TLS" -> "上传凭证安全连接失败"
    this.startsWith("FILETRANS_UPLOAD_POLICY_HTTP_") -> "获取上传凭证失败（HTTP ${removePrefix("FILETRANS_UPLOAD_POLICY_HTTP_")}）"
    this == "FILETRANS_UPLOAD_TIMEOUT" -> "音频上传超时（已自动补传一次）"
    this == "FILETRANS_UPLOAD_DNS" -> "无法解析上传地址，请检查网络或代理DNS"
    this == "FILETRANS_UPLOAD_TLS" -> "上传安全连接失败，请检查系统时间或网络代理"
    this == "FILETRANS_UPLOAD_NETWORK" -> "音频上传连接中断（已自动补传一次）"
    this.startsWith("FILETRANS_UPLOAD_HTTP_") -> "上传服务器返回HTTP ${removePrefix("FILETRANS_UPLOAD_HTTP_")}；详情见历史中的转写信息"
    this == "QWEN_NETWORK_ERROR" -> "网络不可用"
    this == "QWEN_RESPONSE_INVALID" -> "响应格式异常"
    this == "QWEN_EMPTY_TRANSCRIPT" -> "未返回转写文字"
    this.endsWith("HTTP_401") || this.endsWith("HTTP_403") -> "鉴权、权限或地域不匹配"
    this.endsWith("HTTP_429") -> "服务限流或额度不足"
    this.startsWith("QWEN_HTTP_5") || this.startsWith("FILETRANS_HTTP_5") -> "服务暂不可用"
    this == "FILETRANS_POLL_TIMEOUT" -> "云端仍在处理，可继续读取"
    this == "FILETRANS_SUBMISSION_UNCERTAIN" -> "提交状态待核对，已阻止重复提交"
    this == "FILETRANS_TASK_EXPIRED" -> "结果已过期，需重新转写"
    else -> "云端转写请求失败"
}
