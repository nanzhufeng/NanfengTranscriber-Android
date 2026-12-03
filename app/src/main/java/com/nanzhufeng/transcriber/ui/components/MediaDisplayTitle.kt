package com.nanzhufeng.transcriber.ui.components

private const val UNKNOWN_DATE_PREFIX = "未知日期"

internal fun mediaDisplayTitle(sourceName: String): String {
    if (!sourceName.startsWith(UNKNOWN_DATE_PREFIX)) return sourceName
    val suffix = sourceName.removePrefix(UNKNOWN_DATE_PREFIX)
    if (suffix.firstOrNull()?.isWhitespace() != true) return sourceName

    val title = suffix.trimStart()
    return if (title.isEmpty() || title.startsWith('.')) sourceName else title
}
