package com.capji.netpulse

import com.capji.netpulse.data.automation.AutomationTask
import com.capji.netpulse.data.automation.Feature
import com.capji.netpulse.data.automation.Fingerprint
import com.capji.netpulse.data.automation.FirmwareFingerprint
import com.capji.netpulse.data.automation.Keywords
import com.capji.netpulse.data.automation.ProbeSignals
import com.capji.netpulse.domain.model.RouterType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationTest {
    private fun fam(s: ProbeSignals) = (FirmwareFingerprint.identify(s) as? Fingerprint.Family)?.type

    @Test fun huaweiLte() = assertEquals(RouterType.HUAWEI_LTE, fam(ProbeSignals(rootBody = "<html>", hilinkSesInfo = "<response><SesInfo>SessionID=abc</SesInfo></response>")))
    @Test fun huaweiOntByRandCount() = assertEquals(RouterType.HUAWEI_ONT, fam(ProbeSignals(rootBody = "<html>", ontRandCode = 200, ontRandBody = "﻿6a3f9c01")))
    @Test fun huaweiOntByName() = assertEquals(RouterType.HUAWEI_ONT, fam(ProbeSignals(rootBody = "<title>HG8245H</title>")))
    @Test fun zte() = assertEquals(RouterType.ZTE, fam(ProbeSignals(rootBody = "<input name=\"Frm_Logintoken\"> ZXHN F670")))
    @Test fun tplink() = assertEquals(RouterType.TPLINK, fam(ProbeSignals(rootBody = "<script src=/userRpm/LoginRpm.htm>", rootHeaders = "server: tp-link")))
    @Test fun tplinkBasicAuth() = assertEquals(RouterType.TPLINK, fam(ProbeSignals(rootCode = 401, rootHeaders = "www-authenticate: Basic realm=\"TP-LINK Wireless N Router WR840N\"")))
    @Test fun tenda() = assertEquals(RouterType.TENDA, fam(ProbeSignals(rootBody = "<title>Tenda N301</title>")))
    @Test fun dlink() = assertEquals(RouterType.DLINK, fam(ProbeSignals(rootBody = "x", hnapCode = 200, hnapBody = "<HNAP1>")))
    @Test fun mikrotik() = assertEquals(RouterType.MIKROTIK, fam(ProbeSignals(rootBody = "RouterOS router configuration page - mikrotik")))

    @Test fun mikrotikHotspotIsNotAnAdminInterface() {
        val s = ProbeSignals(rootBody = "<title>hotspot login</title> mikrotik <input name=\"username\"> chap")
        assertEquals(Fingerprint.HotspotPortal, FirmwareFingerprint.identify(s))
    }

    @Test fun unknownFirmwareFallsToUniversalAutomator() = assertEquals(Fingerprint.Unknown, FirmwareFingerprint.identify(ProbeSignals(rootBody = "<html>my isp modem</html>")))

    @Test fun keywordsInFourLanguages() {
        assertTrue(Keywords.score("Wireless MAC Filter", Feature.BLOCK_DEVICE) > 0)
        assertTrue(Keywords.score("Filtrage MAC", Feature.BLOCK_DEVICE) > 0)
        assertTrue(Keywords.score("Lista negra", Feature.BLOCK_DEVICE) > 0)
        assertTrue(Keywords.score("تصفية MAC", Feature.BLOCK_DEVICE) > 0)
        assertTrue(Keywords.score("Bandwidth Control", Feature.SPEED_LIMIT) > 0)
        assertTrue(Keywords.score("Control de ancho de banda", Feature.SPEED_LIMIT) > 0)
        assertTrue(Keywords.score("الرقابة الأبوية", Feature.SITE_BLOCK) > 0)
        assertTrue(Keywords.score("Contrôle parental", Feature.SITE_BLOCK) > 0)
        assertEquals(0, Keywords.score("Wi-Fi password", Feature.SITE_BLOCK))
    }

    @Test fun blockTaskPayload() {
        val j = AutomationTask(Feature.BLOCK_DEVICE, mac = "aa-bb-cc-dd-ee-ff").toAgentJson()
        assertEquals("BLOCK_DEVICE", j.getString("feature"))
        assertEquals("AA:BB:CC:DD:EE:FF", j.getString("mac"))
        assertTrue(j.getJSONArray("kw").length() > 5)
    }

    @Test fun speedTaskPayload() {
        val j = AutomationTask(Feature.SPEED_LIMIT, mac = "aa:bb:cc:dd:ee:ff", ip = "192.168.1.20", downKbps = 2048, upKbps = 512).toAgentJson()
        assertEquals(2048, j.getInt("down")); assertEquals(512, j.getInt("up")); assertEquals("192.168.1.20", j.getString("ip"))
    }

    @Test fun siteTaskPayload() {
        val j = AutomationTask(Feature.SITE_BLOCK, domains = listOf("a.com", "b.com")).toAgentJson(domain = "a.com")
        assertEquals("a.com", j.getString("domain")); assertEquals("a.com\nb.com", j.getString("domainsAll"))
    }
}

class TripleBindingTest {
    @Test fun bindTaskCarriesHostnameIpMac() {
        val j = AutomationTask(Feature.STATIC_BIND, mac = "aa-bb-cc-dd-ee-ff", ip = "192.168.1.23", hostname = "Ali's iPhone").toAgentJson()
        assertEquals("STATIC_BIND", j.getString("feature"))
        assertEquals("192.168.1.23", j.getString("ip"))
        assertEquals("AA:BB:CC:DD:EE:FF", j.getString("mac"))
        assertEquals("Ali-s-iPhone", j.getString("hostname")) // sanitised for router form validation
    }

    @Test fun bindKeywordsInFourLanguages() {
        assertTrue(Keywords.score("Static DHCP", Feature.STATIC_BIND) > 0)
        assertTrue(Keywords.score("IP & MAC Binding", Feature.STATIC_BIND) > 0)
        assertTrue(Keywords.score("Réservation DHCP", Feature.STATIC_BIND) > 0)
        assertTrue(Keywords.score("Reserva DHCP", Feature.STATIC_BIND) > 0)
        assertTrue(Keywords.score("حجز عنوان IP", Feature.STATIC_BIND) > 0)
    }

    @Test fun macFormats() {
        assertEquals("AA:BB:CC:DD:EE:FF", Keywords.macUpper("aa-bb-cc-dd-ee-ff"))
        assertEquals("AA-BB-CC-DD-EE-FF", Keywords.macDash("aa:bb:cc:dd:ee:ff"))
    }

    @Test fun kbpsMbpsConversion() {
        assertEquals(2048, Keywords.toFormUnit(2048, mbps = false))
        assertEquals(2, Keywords.toFormUnit(2048, mbps = true))
        assertEquals(1, Keywords.toFormUnit(300, mbps = true)) // never 0 (0 would mean "unlimited")
    }
}
