package com.capji.netpulse

import androidx.test.platform.app.InstrumentationRegistry
import com.capji.netpulse.data.automation.AdminCreds
import com.capji.netpulse.data.automation.AutomationTask
import com.capji.netpulse.data.automation.Feature
import com.capji.netpulse.data.automation.WebAutomator
import com.capji.netpulse.domain.model.UiTextException
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder

/**
 * Runs the REAL off-screen WebView automator on the emulator against a local mock modem web-admin.
 * The mock pages are written by us to look like typical consumer firmwares (login form, nested menus,
 * MAC filter, Static DHCP, QoS in Kbps or Mbps, URL filter). They prove the engine works end to end on such pages;
 * they are NOT recordings of real Huawei/ZTE/TP-Link/Tenda firmware.
 */
class MockAdminAutomationTest {
    private class Modem(val password: String = "pw", val segmentedMac: Boolean = false, val mbps: Boolean = false, val nested: Boolean = false, val hasQos: Boolean = true) {
        val macs = mutableListOf<String>()
        val binds = mutableListOf<String>()
        val qos = mutableListOf<String>()
        val urls = mutableListOf<String>()
        var loggedIn = false
        val server = MockWebServer()

        private fun page(title: String, body: String) = MockResponse().setHeader("Content-Type", "text/html").setBody("<html><head><title>$title</title></head><body>$body</body></html>")
        private fun form(p: String) = p.split("&").filter { it.contains("=") }.associate { URLDecoder.decode(it.substringBefore("="), "UTF-8") to URLDecoder.decode(it.substringAfter("="), "UTF-8") }
        private fun menu(): String {
            val items = buildString {
                append("<li onclick=\"location='/macfilter'\">MAC Filter</li><li onclick=\"location='/dhcp'\">Static DHCP</li><li onclick=\"location='/urlfilter'\">URL Filter</li>")
                if (hasQos) append("<li onclick=\"location='/qos'\">Bandwidth Control</li>")
            }
            return if (nested) "<ul><li onclick=\"document.getElementById('sub').style.display='block'\">Advanced</li></ul><ul id='sub' style='display:none'>$items</ul>" else "<ul>$items</ul>"
        }

        fun start(): Modem {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty().substringBefore("?")
                    val f = if (request.method == "POST") form(request.body.readUtf8()) else emptyMap()
                    if (path == "/login") { loggedIn = f["password"] == password; return if (loggedIn) page("Home", menu()) else loginPage() }
                    if (path == "/" || !loggedIn) return loginPage()
                    return when (path) {
                        "/main" -> page("Home", menu())
                        "/macfilter" -> {
                            val mac = if (segmentedMac) (1..6).joinToString("-") { f["m$it"].orEmpty() } else f["mac"].orEmpty()
                            if (request.method == "POST" && mac.length >= 17) macs += "$mac ${f["desc"].orEmpty()}"
                            val inputs = if (segmentedMac) (1..6).joinToString("") { "<input name='m$it' maxlength='2' size='2'>" } else "<input name='mac' placeholder='XX-XX-XX-XX-XX-XX'>"
                            page("MAC Filter", "<h2>MAC Filter</h2><form method='post' action='/macfilter'>MAC $inputs Description <input name='desc'> <input type='submit' value='Add'></form><table>${macs.joinToString("") { "<tr><td>$it</td></tr>" }}</table>")
                        }
                        "/dhcp" -> {
                            if (request.method == "POST" && f["mac"].orEmpty().isNotBlank()) binds += "${f["mac"]} ${f["ip"]} ${f["hostname"]}"
                            page("Static DHCP", "<h2>Static DHCP</h2><form method='post' action='/dhcp'>MAC <input name='mac'> IP <input name='ip'> Hostname <input name='hostname'> <input type='submit' value='Add'></form><table>${binds.joinToString("") { "<tr><td>$it</td></tr>" }}</table>")
                        }
                        "/qos" -> {
                            if (request.method == "POST" && f["ip"].orEmpty().isNotBlank()) qos += "${f["ip"]} down=${f["down_rate"]} up=${f["up_rate"]}"
                            val unit = if (mbps) "Mbps" else "Kbps"
                            page("Bandwidth Control", "<h2>Bandwidth Control</h2><form method='post' action='/qos'><table><tr><td>IP</td><td><input name='ip'></td></tr><tr><td>Download ($unit)</td><td><input name='down_rate'></td></tr><tr><td>Upload ($unit)</td><td><input name='up_rate'></td></tr></table><input type='submit' value='Save'></form><table>${qos.joinToString("") { "<tr><td>$it</td></tr>" }}</table>")
                        }
                        "/urlfilter" -> {
                            if (request.method == "POST" && f["url"].orEmpty().isNotBlank()) urls += f["url"]!!
                            page("URL Filter", "<h2>URL Filter</h2><form method='post' action='/urlfilter'>URL <input name='url'> <input type='submit' value='Add'></form><table>${urls.joinToString("") { "<tr><td>$it</td></tr>" }}</table>")
                        }
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            server.start(); return this
        }

        private fun loginPage() = page("Login", "<form method='post' action='/login'>User <input type='text' name='username'> Password <input type='password' name='password'> <input type='submit' value='Login'></form>")
        val host get() = "127.0.0.1:${server.port}"
    }

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val started = mutableListOf<Modem>()
    private fun modem(m: Modem) = m.start().also { started += it }
    @After fun stop() = started.forEach { runCatching { it.server.shutdown() } }

    private fun run(m: Modem, task: AutomationTask, pw: String = "pw") = runBlocking { WebAutomator.run(ctx, AdminCreds(m.host, "admin", pw), task) }
    private fun idOf(r: Result<*>) = (r.exceptionOrNull() as? UiTextException)?.text?.id
    private val mac = "aa:bb:cc:dd:ee:ff"

    @Test fun blocksDeviceWithHostnameAndDashMac() {
        val m = modem(Modem())
        val r = run(m, AutomationTask(Feature.BLOCK_DEVICE, mac = mac, hostname = "Ali-iPhone"))
        assertTrue(r.exceptionOrNull()?.toString(), r.isSuccess)
        assertEquals(1, m.macs.size)
        assertTrue(m.macs[0].lowercase().startsWith("aa-bb-cc-dd-ee-ff") && m.macs[0].contains("Ali-iPhone"))
    }

    @Test fun blocksDeviceOnSegmentedMacFormAndNestedMenu() {
        val m = modem(Modem(segmentedMac = true, nested = true))
        val r = run(m, AutomationTask(Feature.BLOCK_DEVICE, mac = mac, hostname = "TV"))
        assertTrue(r.exceptionOrNull()?.toString(), r.isSuccess)
        assertTrue(m.macs.single().lowercase().startsWith("aa-bb-cc-dd-ee-ff"))
    }

    @Test fun staticBindingThenSpeedLimitInKbps() {
        val m = modem(Modem())
        val bind = run(m, AutomationTask(Feature.STATIC_BIND, mac = mac, ip = "192.168.1.23", hostname = "Ali-iPhone"))
        assertTrue(bind.exceptionOrNull()?.toString(), bind.isSuccess)
        assertTrue(m.binds.single().contains("192.168.1.23") && m.binds.single().contains("Ali-iPhone"))
        val lim = run(m, AutomationTask(Feature.SPEED_LIMIT, mac = mac, ip = "192.168.1.23", downKbps = 2048, upKbps = 512))
        assertTrue(lim.exceptionOrNull()?.toString(), lim.isSuccess)
        assertEquals("192.168.1.23 down=2048 up=512", m.qos.single())
    }

    @Test fun speedLimitConvertsToMbpsWhenFormIsLabelledMbps() {
        val m = modem(Modem(mbps = true))
        val r = run(m, AutomationTask(Feature.SPEED_LIMIT, mac = mac, ip = "192.168.1.30", downKbps = 4000, upKbps = 1000))
        assertTrue(r.exceptionOrNull()?.toString(), r.isSuccess)
        assertEquals("192.168.1.30 down=4 up=1", m.qos.single())
    }

    @Test fun blocksWebsites() {
        val m = modem(Modem())
        val r = run(m, AutomationTask(Feature.SITE_BLOCK, domains = listOf("example.com", "tiktok.com")))
        assertTrue(r.exceptionOrNull()?.toString(), r.isSuccess)
        assertEquals(listOf("example.com", "tiktok.com"), m.urls)
    }

    @Test fun wrongPasswordReportsCredentialsError() {
        val m = modem(Modem())
        assertEquals(R.string.err_wrong_credentials, idOf(run(m, AutomationTask(Feature.BLOCK_DEVICE, mac = mac), pw = "bad")))
        assertTrue(m.macs.isEmpty())
    }

    @Test fun missingQosMenuReportsFeatureMissingNotSuccess() {
        val m = modem(Modem(hasQos = false))
        val r = run(m, AutomationTask(Feature.SPEED_LIMIT, mac = mac, ip = "192.168.1.30", downKbps = 1000, upKbps = 1000))
        assertEquals(R.string.err_feature_missing, idOf(r))
        assertTrue(m.qos.isEmpty())
    }

    @Test fun unreachableModemReportsUnreachable() {
        val m = Modem().start().also { it.server.shutdown() }
        assertEquals(R.string.err_unreachable, idOf(run(m, AutomationTask(Feature.BLOCK_DEVICE, mac = mac))))
    }
}
