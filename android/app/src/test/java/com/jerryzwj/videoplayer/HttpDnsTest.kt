package com.jerryzwj.videoplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

/**
 * 网络错误分类、重试判定、手动切 DNS、劫持检测。
 *
 * 自动换 DNS 已经去掉了：判错一次就会把本来能用的系统 DNS 换掉，代价比收益大。
 * 现在只做「失败重试」+「用户手动切换」，所以这里测的是这套逻辑。
 */
class HttpDnsTest {

    @Before
    fun reset() {
        Http.applyDns("system")
    }

    @Test
    fun connectFailureCountsAsDnsProblem() {
        // OkHttp 的真实文案就是这样，cause 里包的是 ConnectException
        val e = IOException("Failed to connect to cj.ffzyapi.com/180.109.0.221:443", ConnectException())
        assertTrue(Http.isDnsLike(e))
        // 但它是「软」网络错误：系统 DNS 解析正常时不该无脑换
        assertTrue(Http.isSoftNet(e))
        assertFalse(Http.isHardDns(e))
    }

    @Test
    fun unknownHostCountsAsDnsProblem() {
        assertTrue(Http.isDnsLike(UnknownHostException("cj.ffzyapi.com")))
        assertTrue(Http.isHardDns(UnknownHostException("cj.ffzyapi.com")))
    }

    @Test
    fun sslAndTimeoutCountAsDnsProblem() {
        assertTrue(Http.isDnsLike(SSLHandshakeException("hostname mismatch")))
        assertTrue(Http.isHardDns(SSLHandshakeException("hostname mismatch")))
        assertTrue(Http.isDnsLike(SocketTimeoutException("connect timed out")))
        assertTrue(Http.isSoftNet(SocketTimeoutException("connect timed out")))
    }

    @Test
    fun http4xxIsNotRetryable() {
        // 源站自己的 4xx：重试也是同样结果，浪费时间和流量
        assertFalse(Http.isRetryable(IOException("HTTP 404")))
        assertFalse(Http.isRetryable(IOException("HTTP 403")))
    }

    @Test
    fun http5xxIsRetryable() {
        // 5xx 是服务端一时抽风，重试有意义
        assertTrue(Http.isRetryable(IOException("HTTP 502")))
        assertTrue(Http.isRetryable(IOException("HTTP 503")))
    }

    @Test
    fun networkErrorsAreRetryable() {
        assertTrue(Http.isRetryable(UnknownHostException("cj.ffzyapi.com")))
        assertTrue(Http.isRetryable(IOException("connect failed", ConnectException())))
        assertTrue(Http.isRetryable(SocketTimeoutException("timeout")))
        assertFalse(Http.isRetryable(IOException("some parse error")))
    }

    @Test
    fun manualSwitchChangesMode() {
        assertEquals("system", Http.dnsMode)
        assertEquals("ali", Http.switchDns("ali"))
        assertEquals("ali", Http.dnsMode)
        // 再切同一档不算切换
        assertEquals("ali", Http.switchDns("ali"))
        assertEquals("dnspod", Http.switchDns("dnspod"))
        assertEquals("dnspod", Http.dnsMode)
    }

    @Test
    fun manualSwitchBackToSystemWorks() {
        Http.switchDns("114")
        assertEquals("114", Http.dnsMode)
        Http.switchDns("system")
        assertEquals("system", Http.dnsMode)
    }

    @Test
    fun labelNamesEveryMode() {
        assertEquals("系统 DNS", Http.label("system"))
        assertEquals("阿里 223.5.5.5", Http.label("ali"))
        assertEquals("腾讯 119.29.29.29", Http.label("dnspod"))
        assertEquals("114.114.114.114", Http.label("114"))
        assertEquals("谷歌 8.8.8.8", Http.label("google"))
        assertEquals("Cloudflare 1.1.1.1", Http.label("cf"))
        // 六个档位都要能被设置页取到，不能有开关开了却选不到的档
        Http.MODES.forEach { assertTrue(it, Http.label(it) != it) }
    }

    @Test
    fun privateAndLoopbackIpsLookSuspicious() {
        // 正常公网域不可能解析到这些地址，出现了基本就是本地 DNS 劫持
        assertTrue(Http.isSuspiciousIp("127.0.0.1"))
        assertTrue(Http.isSuspiciousIp("10.1.2.3"))
        assertTrue(Http.isSuspiciousIp("192.168.1.1"))
        assertTrue(Http.isSuspiciousIp("169.254.0.1"))
        assertTrue(Http.isSuspiciousIp("172.16.0.9"))
        assertTrue(Http.isSuspiciousIp("172.31.255.1"))
        assertTrue(Http.isSuspiciousIp("0.0.0.0"))
        assertTrue(Http.isSuspiciousIp(""))
    }

    @Test
    fun publicIpsLookFine() {
        assertFalse(Http.isSuspiciousIp("180.109.0.221"))
        assertFalse(Http.isSuspiciousIp("23.225.145.238"))
        assertFalse(Http.isSuspiciousIp("172.32.0.1"))   // 172.32 已不在私网段
        assertFalse(Http.isSuspiciousIp("8.8.8.8"))
    }

    @Test
    fun checkHijackIgnoresEmptyHost() {
        // 拿不到域名时不该瞎报「被劫持」
        assertFalse(Http.checkHijack(""))
    }
}
