package com.capji.netpulse

import com.capji.netpulse.data.driver.HuaweiHiLinkDriver
import com.capji.netpulse.data.net.Crypto
import com.capji.netpulse.domain.model.RouterProfile
import com.capji.netpulse.domain.model.RouterType
import com.capji.netpulse.domain.model.UiTextException
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket

/**
 * Local mock of the Huawei HiLink web-admin protocol (the one used by B310/B315/B525 4G CPEs).
 * It verifies OUR driver against the protocol as documented/implemented, NOT against real firmware:
 * real devices must still be confirmed with the in-app "Modem status log".
 */
class MockRouterIntegrationTest {
    private val tok = "tok123"

    private fun hilink(loginReply: String, seen: MutableList<RecordedRequest> = mutableListOf()): MockWebServer {
        val s = MockWebServer()
        s.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen += request
                val p = request.path.orEmpty()
                return when {
                    p.startsWith("/api/webserver/SesTokInfo") -> MockResponse().setBody("<response><SesInfo>SessionID=abc</SesInfo><TokInfo>$tok</TokInfo></response>")
                    p.startsWith("/api/user/login") -> MockResponse().setBody(loginReply)
                    p.startsWith("/api/device/information") -> MockResponse().setBody("<response><DeviceName>B315s-22</DeviceName><SoftwareVersion>21.318.01</SoftwareVersion></response>")
                    else -> MockResponse().setBody("<response></response>")
                }
            }
        }
        s.start()
        return s
    }

    private fun profile(s: MockWebServer) = RouterProfile("t", "t", RouterType.HUAWEI_LTE, "${s.hostName}:${s.port}", "admin")
    private fun idOf(r: Result<*>) = (r.exceptionOrNull() as? UiTextException)?.text?.id

    @Test fun loginSuccessReadsModelAndSendsSha256Challenge() = runBlocking {
        val seen = mutableListOf<RecordedRequest>()
        val s = hilink("<response>OK</response>", seen)
        val d = HuaweiHiLinkDriver()
        val r = d.connect(profile(s), "secret")
        assertTrue(r.exceptionOrNull()?.toString(), r.isSuccess)
        assertEquals("B315s-22", r.getOrThrow().model)
        val body = seen.first { it.path.orEmpty().startsWith("/api/user/login") }.body.readUtf8()
        val expected = Crypto.b64(Crypto.sha256Hex("admin" + Crypto.b64(Crypto.sha256Hex("secret")) + tok))
        assertTrue("password must be sent as the documented hash, never in clear text", body.contains(expected) && !body.contains(">secret<"))
        d.disconnect(); s.shutdown()
    }

    @Test fun wrongPasswordGivesExactCredentialsMessage() = runBlocking {
        val s = hilink("<error><code>108006</code><message></message></error>")
        val d = HuaweiHiLinkDriver()
        assertEquals(R.string.err_wrong_credentials, idOf(d.connect(profile(s), "bad")))
        d.disconnect(); s.shutdown()
    }

    @Test fun lockedLoginIsReportedAsLocked() = runBlocking {
        val s = hilink("<error><code>108005</code><message></message></error>")
        val d = HuaweiHiLinkDriver()
        assertEquals(R.string.err_login_locked, idOf(d.connect(profile(s), "bad")))
        d.disconnect(); s.shutdown()
    }

    @Test fun unreachableGatewayGivesUnreachableMessage() = runBlocking {
        val free = ServerSocket(0).use { it.localPort } // a port nobody listens on
        val d = HuaweiHiLinkDriver()
        val r = d.connect(RouterProfile("t", "t", RouterType.HUAWEI_LTE, "127.0.0.1:$free", "admin"), "x")
        assertEquals(R.string.err_unreachable, idOf(r))
    }
}
