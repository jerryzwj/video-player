package com.jerryzwj.videoplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 测速结果的显示与配色：纯计算，不碰网络，便于回归 */
class SpeedTestTest {

    @Test
    fun labelReadsRightForEachState() {
        assertEquals("—", SpeedTest.label(SpeedTest.UNKNOWN))
        assertEquals("失败", SpeedTest.label(SpeedTest.FAILED))
        assertEquals("无分类", SpeedTest.label(SpeedTest.NO_CATS))
        assertEquals("128 ms", SpeedTest.label(128))
        assertEquals("1 ms", SpeedTest.label(1))
    }

    /** 光能连上不算通过：必须真的回了一份分类表 */
    @Test
    fun catsCountAsUsableOnlyWhenActuallyReturned() {
        assertTrue(
            SpeedTest.hasCats("""{"code":1,"msg":"数据列表","class":[{"type_id":1,"type_name":"电影"}]}""")
        )
        // 少数源在 ac=list 下直接给影片列表，也认
        assertTrue(SpeedTest.hasCats("""{"code":1,"list":[{"vod_id":1,"vod_name":"测试"}]}"""))
        // 空分类表、报错码、HTML 错误页都不算
        assertFalse(SpeedTest.hasCats("""{"code":1,"class":[]}"""))
        assertFalse(SpeedTest.hasCats("""{"code":1002,"msg":"Current API forbids keyword search."}"""))
        assertFalse(SpeedTest.hasCats("<html><body>502 Bad Gateway</body></html>"))
        assertFalse(SpeedTest.hasCats(""))
    }

    /** 「能连上但用不了」和「彻底连不上」要分开显示，别混成一句失败 */
    @Test
    fun noCatsIsDifferentFromUnreachable() {
        assertEquals(0xFFFFB020, SpeedTest.colorOf(SpeedTest.NO_CATS))
        assertEquals(0xFFFF5A5F, SpeedTest.colorOf(SpeedTest.FAILED))
        assertNotEquals(SpeedTest.label(SpeedTest.NO_CATS), SpeedTest.label(SpeedTest.FAILED))
    }

    @Test
    fun colorGoesGreenOrangeRed() {
         // 300ms 以内算快，绿
        assertEquals(0xFF34C759, SpeedTest.colorOf(120))
        assertEquals(0xFF34C759, SpeedTest.colorOf(300))
        // 300~800ms 转橙，提醒一下
        assertEquals(0xFFFFB020, SpeedTest.colorOf(301))
        assertEquals(0xFFFFB020, SpeedTest.colorOf(800))
        // 再慢或者失败就是红，别让人误选
        assertEquals(0xFFFF5A5F, SpeedTest.colorOf(801))
        assertEquals(0xFFFF5A5F, SpeedTest.colorOf(SpeedTest.FAILED))
    }

    @Test
    fun unknownIsNotAFailure() {
        assertEquals(0xFFE8EDF2, SpeedTest.colorOf(SpeedTest.UNKNOWN))
        assertNotEquals(SpeedTest.colorOf(SpeedTest.UNKNOWN), SpeedTest.colorOf(SpeedTest.FAILED))
        assertEquals("—", SpeedTest.label(SpeedTest.UNKNOWN))
    }

    /** 测完排序：快的在前，无分类/失败/没测过的依次垫底，不会把不可用的排到前面 */
    @Test
    fun orderPutsFastFirstAndUnusableLast() {
        val rows = listOf(
            "slow" to 900,
            "unknown" to SpeedTest.UNKNOWN,
            "fast" to 90,
            "failed" to SpeedTest.FAILED,
            "noCats" to SpeedTest.NO_CATS,
            "mid" to 300
        )
        val order = rows.sortedBy { SpeedTest.orderKey(it.second) }.map { it.first }
        assertEquals(listOf("fast", "mid", "slow", "noCats", "failed", "unknown"), order)
    }
}
