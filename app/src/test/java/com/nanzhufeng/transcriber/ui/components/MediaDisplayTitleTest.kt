package com.nanzhufeng.transcriber.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaDisplayTitleTest {
    @Test
    fun hidesStandaloneUnknownDatePrefixFromDownloadedTitles() {
        assertEquals("买房最隐蔽的坑.mp4", mediaDisplayTitle("未知日期 买房最隐蔽的坑.mp4"))
        assertEquals("高盛研报补丁一.mp4", mediaDisplayTitle("未知日期　 高盛研报补丁一.mp4"))
    }

    @Test
    fun preservesRealDatesAndWordsThatBelongToTheFileName() {
        for (name in listOf("2026-11-09 买房.mp4", "微信-联系人-20261106221738.aac",
            "访谈：未知日期.mp4", "未知日期研究.mp4", "未知日期 .mp4", "未知日期")) {
            assertEquals(name, mediaDisplayTitle(name))
        }
    }
}
