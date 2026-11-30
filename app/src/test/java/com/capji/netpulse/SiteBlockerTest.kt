package com.capji.netpulse

import com.capji.netpulse.data.driver.MikroTikRestDriver
import com.capji.netpulse.domain.block.BlockApp
import com.capji.netpulse.domain.block.SiteBlocker
import com.capji.netpulse.domain.model.RouterProfile
import com.capji.netpulse.domain.model.RouterType
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SiteBlockerTest {
    @Test fun normalizeStripsSchemePathAndWww() {
        assertEquals("example.com", SiteBlocker.normalize("https://WWW.Example.com/path?x=1"))
        assertEquals("tiktok.com", SiteBlocker.normalize("tiktok.com"))
        assertEquals("sub.site.org", SiteBlocker.normalize(" http://sub.site.org:8080/a "))
    }

    @Test fun normalizeRejectsGarbage() {
        assertNull(SiteBlocker.normalize(""))
        assertNull(SiteBlocker.normalize("localhost"))
        assertNull(SiteBlocker.normalize("192.168.1.1"))
        assertNull(SiteBlocker.normalize("bad domain.com"))
        assertNull(SiteBlocker.normalize("-bad.com"))
    }

    @Test fun everyAppHasValidDomains() {
        for (app in BlockApp.entries) {
            assertTrue(app.name, app.domains.isNotEmpty())
            app.domains.forEach { assertEquals(it, SiteBlocker.normalize(it)) }
        }
        assertEquals(7, BlockApp.entries.size)
    }

    @Test fun appBlockedOnlyWhenAllDomainsPresent() {
        val all = BlockApp.TIKTOK.domains.toSet()
        assertTrue(SiteBlocker.isAppBlocked(BlockApp.TIKTOK, all))
        assertFalse(SiteBlocker.isAppBlocked(BlockApp.TIKTOK, all - "tiktok.com"))
        assertFalse(SiteBlocker.isAppBlocked(BlockApp.YOUTUBE, all))
    }

    @Test fun mikrotikEntryPayload() {
        val e = SiteBlocker.mikrotikEntry("example.com")
        assertEquals("0.0.0.0", e["address"])
        assertEquals("yes", e["match-subdomain"])
        assertEquals(SiteBlocker.COMMENT, e["comment"])
        assertFalse(SiteBlocker.mikrotikEntry("example.com", matchSubdomain = false).containsKey("match-subdomain"))
    }

    private fun server(requests: MutableList<RecordedRequest>, existingStatic: String = "[]"): MockWebServer {
        val s = MockWebServer()
        s.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val path = request.path.orEmpty()
                return when {
                    path.contains("system/resource") -> MockResponse().setBody("""{"board-name":"hAP","version":"7.15"}""")
                    request.method == "GET" && path.contains("ip/dns/static") -> MockResponse().setBody(existingStatic)
                    request.method == "GET" -> MockResponse().setBody("[]")
                    else -> MockResponse().setBody("{}")
                }
            }
        }
        s.start()
        return s
    }

    private fun profile(s: MockWebServer) = RouterProfile("t", "t", RouterType.MIKROTIK, "${s.hostName}:${s.port}", "admin")

    @Test fun mikrotikBlockWritesDnsStaticEntries() = runBlocking {
        val seen = mutableListOf<RecordedRequest>()
        val s = server(seen)
        val d = MikroTikRestDriver()
        assertTrue(d.connect(profile(s), "pw").isSuccess)
        val r = d.setDomainsBlocked(setOf("example.com", "tiktok.com"), true)
        assertTrue(r.exceptionOrNull()?.toString(), r.isSuccess)
        val puts = seen.filter { it.method == "PUT" && it.path.orEmpty().endsWith("/ip/dns/static") }
        assertEquals(2, puts.size)
        val bodies = puts.joinToString { it.body.readUtf8() }
        assertTrue(bodies.contains("example.com") && bodies.contains("tiktok.com") && bodies.contains("0.0.0.0"))
        s.shutdown()
    }

    @Test fun mikrotikUnblockDeletesEntry() = runBlocking {
        val seen = mutableListOf<RecordedRequest>()
        val s = server(seen, """[{".id":"*7","name":"example.com","address":"0.0.0.0"}]""")
        val d = MikroTikRestDriver()
        d.connect(profile(s), "pw")
        assertTrue(d.setDomainsBlocked(setOf("example.com"), false).isSuccess)
        assertTrue(seen.any { it.method == "DELETE" && it.path.orEmpty().endsWith("/ip/dns/static/*7") })
        s.shutdown()
    }

    @Test fun mikrotikWrongPasswordFails() = runBlocking {
        val s = MockWebServer()
        s.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(401).setBody("{}") }
        s.start()
        assertTrue(MikroTikRestDriver().connect(profile(s), "bad").isFailure)
        s.shutdown()
    }
}
