package com.capji.netpulse.domain.block

/** Pure logic (no Android classes) for the network-wide site / app blocker, so it can be unit-tested on the JVM. */
enum class BlockApp(val id: String, val domains: List<String>) {
    TIKTOK("tiktok", listOf("tiktok.com", "tiktokv.com", "tiktokcdn.com", "tiktokcdn-us.com", "byteoversea.com", "ibytedtos.com", "muscdn.com")),
    YOUTUBE("youtube", listOf("youtube.com", "youtu.be", "googlevideo.com", "ytimg.com", "youtube-nocookie.com", "youtubei.googleapis.com")),
    FACEBOOK("facebook", listOf("facebook.com", "fb.com", "facebook.net", "fbsbx.com", "messenger.com")),
    INSTAGRAM("instagram", listOf("instagram.com", "cdninstagram.com", "instagr.am")),
    SNAPCHAT("snapchat", listOf("snapchat.com", "sc-cdn.net", "snapkit.com")),
    PUBG("pubg", listOf("pubgmobile.com", "igamecj.com", "proximabeta.com", "gpubgm.com")),
    WHATSAPP("whatsapp", listOf("whatsapp.com", "whatsapp.net", "wa.me")),
}

object SiteBlocker {
    const val COMMENT = "netpulse-site"
    private val LABEL = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$")

    /** "https://WWW.Example.com/path?x" -> "example.com". Returns null when the input is not a plausible domain. */
    fun normalize(input: String): String? {
        var s = input.trim().lowercase()
        s = s.removePrefix("http://").removePrefix("https://")
        s = s.substringBefore('/').substringBefore('?').substringBefore('#').substringBefore(':')
        s = s.removePrefix("www.").trim('.')
        if (s.length !in 3..253 || !s.contains('.')) return null
        val labels = s.split('.')
        if (labels.any { !LABEL.matches(it) }) return null
        if (labels.last().all { it.isDigit() }) return null // an IP address, not a domain
        return s
    }

    fun domainsOf(apps: Collection<BlockApp>): Set<String> = apps.flatMap { it.domains }.toSet()

    /** An app counts as blocked only when every one of its domains is in the blocked set. */
    fun isAppBlocked(app: BlockApp, blocked: Set<String>): Boolean = blocked.containsAll(app.domains)

    /** RouterOS 7 /ip/dns/static entry: answers 0.0.0.0 for the domain and (match-subdomain) all its subdomains. */
    fun mikrotikEntry(domain: String, matchSubdomain: Boolean = true): Map<String, String> = buildMap {
        put("name", domain)
        put("address", "0.0.0.0")
        put("comment", COMMENT)
        if (matchSubdomain) put("match-subdomain", "yes")
    }
}
