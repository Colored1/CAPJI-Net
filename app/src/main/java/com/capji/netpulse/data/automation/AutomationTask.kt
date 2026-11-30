package com.capji.netpulse.data.automation

import org.json.JSONArray
import org.json.JSONObject

enum class Feature { BLOCK_DEVICE, SPEED_LIMIT, SITE_BLOCK }

/** What the automator must do on the router's web admin. Pure data -> JSON for the page agent. */
data class AutomationTask(
    val feature: Feature,
    val enable: Boolean = true,
    val mac: String = "",
    val ip: String = "",
    val downKbps: Int = 0,
    val upKbps: Int = 0,
    val domains: List<String> = emptyList(),
) {
    fun toAgentJson(domain: String = "", visited: Collection<String> = emptyList()): JSONObject = JSONObject().apply {
        put("feature", feature.name)
        put("enable", enable)
        put("mac", Keywords.macUpper(mac))
        put("ip", ip)
        put("down", downKbps)
        put("up", upKbps)
        put("domain", domain)
        put("domainsAll", domains.joinToString("\n"))
        put("kw", JSONArray(Keywords.forFeature(feature)))
        put("menu", JSONArray(Keywords.MENU))
        put("addWords", JSONArray(Keywords.ADD))
        put("applyWords", JSONArray(Keywords.APPLY))
        put("loginWords", JSONArray(Keywords.LOGIN))
        put("visited", JSONArray(visited))
    }
}

object Keywords {
    val BLOCK = listOf(
        "mac filter", "mac filtering", "wlan filter", "wifi filter", "wireless filter", "blacklist", "black list", "access control", "block list",
        "filtre mac", "filtrage mac", "liste noire", "contrôle d'accès", "filtro mac", "lista negra", "control de acceso",
        "تصفية mac", "فلتر mac", "فلترة mac", "القائمة السوداء", "التحكم في الوصول", "التحكم بالوصول",
    )
    val SPEED = listOf(
        "bandwidth control", "bandwidth", "qos", "traffic control", "rate limit", "speed limit", "limit rate",
        "contrôle de bande passante", "bande passante", "limitation de débit", "control de ancho de banda", "ancho de banda", "limitar velocidad",
        "عرض النطاق", "جودة الخدمة", "تحديد السرعة", "التحكم في السرعة", "التحكم بالسرعة",
    )
    val SITE = listOf(
        "url filter", "domain filter", "website filter", "parental control", "web filter", "content filter", "site blocking", "url blocking",
        "filtre url", "filtrage url", "contrôle parental", "filtre de domaine", "filtro url", "filtro de dominio", "control parental", "filtro de sitios",
        "تصفية url", "فلتر المواقع", "تصفية المواقع", "الرقابة الأبوية", "مراقبة الوالدين", "حظر المواقع", "تصفية النطاق",
    )
    val MENU = listOf(
        "advanced", "security", "firewall", "network", "wlan", "wifi", "wireless", "management", "tools", "settings", "parental",
        "avancé", "sécurité", "réseau", "avanzado", "seguridad", "red", "متقدم", "الأمان", "الشبكة", "إعدادات", "الإعدادات",
    )
    val ADD = listOf("add", "save", "apply", "ok", "submit", "ajouter", "enregistrer", "appliquer", "valider", "guardar", "aplicar", "agregar", "añadir", "إضافة", "اضافة", "حفظ", "تطبيق", "موافق")
    val APPLY = listOf("apply", "save", "submit", "ok", "appliquer", "enregistrer", "valider", "aplicar", "guardar", "تطبيق", "حفظ", "موافق")
    val LOGIN = listOf("login", "log in", "sign in", "submit", "ok", "connexion", "se connecter", "iniciar sesión", "acceder", "دخول", "تسجيل الدخول")

    fun forFeature(f: Feature) = when (f) {
        Feature.BLOCK_DEVICE -> BLOCK
        Feature.SPEED_LIMIT -> SPEED
        Feature.SITE_BLOCK -> SITE
    }

    /** Sum of the lengths of the feature keywords contained in [text] (0 = unrelated). */
    fun score(text: String, f: Feature): Int {
        val t = text.lowercase()
        return forFeature(f).filter { t.contains(it) }.sumOf { it.length }
    }

    fun macUpper(mac: String) = mac.trim().replace('-', ':').uppercase()
}
