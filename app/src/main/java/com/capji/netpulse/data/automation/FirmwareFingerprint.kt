package com.capji.netpulse.data.automation

import com.capji.netpulse.domain.model.RouterType

/** Everything the harmless pre-login probes returned (all lower-casing is done here). */
data class ProbeSignals(
    val rootBody: String = "",
    val rootHeaders: String = "",
    val rootCode: Int = 0,
    val hilinkSesInfo: String = "",
    val hnapCode: Int = 0,
    val hnapBody: String = "",
    val ontRandCode: Int = 0,
    val ontRandBody: String = "",
)

sealed interface Fingerprint {
    data class Family(val type: RouterType) : Fingerprint
    /** Voucher / card (captive-portal) network: not an admin interface. */
    data object HotspotPortal : Fingerprint
    data object Unknown : Fingerprint
}

/** Pure, unit-tested brand detection. Order matters: the most specific signatures first. */
object FirmwareFingerprint {
    fun identify(s: ProbeSignals): Fingerprint {
        val page = (s.rootBody + " " + s.rootHeaders).lowercase()
        if (s.hilinkSesInfo.contains("<SesInfo>", true)) return Fingerprint.Family(RouterType.HUAWEI_LTE)
        if (s.hnapCode == 200 && s.hnapBody.contains("HNAP", true)) return Fingerprint.Family(RouterType.DLINK)
        if (page.contains("tenda") || page.contains("/login/auth")) return Fingerprint.Family(RouterType.TENDA)
        if (page.contains("frm_logintoken") || page.contains("zxhn") || page.contains("zte corporation")) return Fingerprint.Family(RouterType.ZTE)
        if (page.contains("tp-link") || page.contains("tplink") || page.contains("/userrpm/") || (page.contains("luci") && page.contains("tp"))) return Fingerprint.Family(RouterType.TPLINK)
        if (s.rootCode == 401 && s.rootHeaders.lowercase().contains("tp-link")) return Fingerprint.Family(RouterType.TPLINK)
        val rand = s.ontRandBody.trim().removePrefix("﻿")
        if (s.ontRandCode == 200 && rand.isNotEmpty() && rand.length < 80 && !rand.contains("<")) return Fingerprint.Family(RouterType.HUAWEI_ONT)
        if (page.contains("huawei") || page.contains("hg8") || page.contains("echolife")) return Fingerprint.Family(RouterType.HUAWEI_ONT)
        val hotspotForm = page.contains("hotspot") && (page.contains("name=\"username\"") || page.contains("chap"))
        if (page.contains("routeros") || page.contains("mikrotik")) {
            return if (hotspotForm) Fingerprint.HotspotPortal else Fingerprint.Family(RouterType.MIKROTIK)
        }
        if (hotspotForm && page.contains("name=\"password\"") && page.contains("dst")) return Fingerprint.HotspotPortal
        return Fingerprint.Unknown
    }
}
