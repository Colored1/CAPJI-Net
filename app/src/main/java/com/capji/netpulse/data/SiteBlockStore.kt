package com.capji.netpulse.data

import android.content.Context

/** Remembers which domains the user asked to block, per router address. */
object SiteBlockStore {
    private fun prefs(c: Context) = c.getSharedPreferences("site_block", Context.MODE_PRIVATE)
    fun load(c: Context, host: String): Set<String> = prefs(c).getStringSet("d_$host", emptySet())?.toSet().orEmpty()
    fun save(c: Context, host: String, domains: Set<String>) { prefs(c).edit().putStringSet("d_$host", domains).apply() }
}
