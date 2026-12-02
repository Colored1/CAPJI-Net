package com.capji.netpulse.data

import com.capji.netpulse.AppGraph
import com.capji.netpulse.R
import com.capji.netpulse.domain.model.UiText
import com.capji.netpulse.domain.model.UiTextException
import com.capji.netpulse.domain.driver.RouterDriver
import com.capji.netpulse.domain.model.Capability
import com.capji.netpulse.domain.model.ConnectionState
import com.capji.netpulse.domain.model.DataQuota
import com.capji.netpulse.domain.model.NetDevice
import com.capji.netpulse.domain.model.RouterProfile
import com.capji.netpulse.domain.model.RouterType
import com.capji.netpulse.domain.model.SpeedLimit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf

/** Single source of truth for "which router am I talking to" + its live device list. */
@OptIn(ExperimentalCoroutinesApi::class)
class RouterRepository(private val driverFor: (RouterType) -> RouterDriver) {

    private val _connection = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val connection: StateFlow<ConnectionState> = _connection.asStateFlow()

    private val driver = MutableStateFlow<RouterDriver?>(null)
    private var creds: com.capji.netpulse.data.automation.AdminCreds? = null
    /** State of changes made through the web-admin automation (the router driver itself doesn't know about them). */
    private val autoBlocked = MutableStateFlow<Set<String>>(emptySet())
    private val autoLimits = MutableStateFlow<Map<String, SpeedLimit>>(emptyMap())

    private val names = MutableStateFlow<Map<String, String>>(emptyMap())
    private var nameJob: kotlinx.coroutines.Job? = null
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)

    val devices: Flow<List<NetDevice>> = kotlinx.coroutines.flow.combine(
        driver.flatMapLatest { it?.observeDevices() ?: flowOf(emptyList()) }, names, autoBlocked, autoLimits,
    ) { list, n, ab, al ->
        list.map { d0 ->
            val d = enrich(d0, n)
            d.copy(blocked = d.blocked || d.mac in ab, limit = d.limit ?: al[d.mac])
        }
    }

    /** Fills in a missing/generic hostname from SSDP/mDNS and re-runs brand/model detection. */
    private fun enrich(d: NetDevice, n: Map<String, String>): NetDevice {
        val generic = d.hostname.isBlank() || d.hostname.equals("unknown", true) || d.hostname.equals("android", true)
        val extra = n[d.ip] ?: return d
        if (!generic) return d
        val id = com.capji.netpulse.domain.identify.DeviceIdentifier.identify(d.mac, extra)
        return d.copy(hostname = extra, model = id.model ?: d.model, kind = if (id.model != null) id.kind else d.kind)
    }

    private fun startNames() {
        nameJob?.cancel()
        nameJob = scope.launch {
            while (true) {
                runCatching { names.value = com.capji.netpulse.core.NameDiscovery.discover(AppGraph.context) }
                kotlinx.coroutines.delay(90_000)
            }
        }
    }
    val events: Flow<UiText> = driver.flatMapLatest { it?.events ?: emptyFlow() }

    suspend fun connect(profile: RouterProfile, password: String) {
        _connection.value = ConnectionState.Connecting
        val d = driverFor(profile.type)
        d.connect(profile, password)
            .onSuccess {
                driver.value = d
                autoBlocked.value = emptySet(); autoLimits.value = emptyMap()
                val host = it.gateway.ifBlank { profile.host }
                creds = com.capji.netpulse.data.automation.AdminCreds(host, profile.username, password)
                // Anything the driver can't do natively is attempted through the web-admin automation (verified afterwards)
                val automated = profile.type != RouterType.DEMO && password.isNotBlank()
                val info = if (automated) it.copy(
                    capabilities = it.capabilities + setOf(Capability.BLOCK, Capability.SPEED_LIMIT, Capability.SITE_BLOCK),
                    notes = it.notes + UiText(R.string.note_automation),
                ) else it
                com.capji.netpulse.data.net.Diag.add("connected: driver=${profile.type} model=${it.model} firmware=${it.firmware} gateway=$host")
                startNames()
                _connection.value = ConnectionState.Connected(profile, info)
            }
            .onFailure { com.capji.netpulse.data.net.Diag.add("connect failed: ${(it as? UiTextException)?.text?.id ?: it.message}"); _connection.value = ConnectionState.Failed(
                    (it as? UiTextException)?.text
                        ?: it.message?.takeIf { m -> m.isNotBlank() }?.let { m -> UiText(raw = m) }
                        ?: UiText(R.string.err_connection_failed),
                ) }
    }

    fun disconnect() {
        driver.value?.disconnect()
        driver.value = null
        nameJob?.cancel(); names.value = emptyMap()
        _connection.value = ConnectionState.Disconnected
    }

    private fun notConnected() = Result.failure<Unit>(UiTextException(UiText(R.string.err_not_connected)))

    fun currentDriver(): RouterDriver? = driver.value

    private fun profile() = (_connection.value as? ConnectionState.Connected)?.profile

    suspend fun refresh() = driver.value?.refresh()
    private fun isUnsupported(r: Result<Unit>): Boolean {
        val id = ((r.exceptionOrNull() as? UiTextException)?.text?.id) ?: return false
        return id in setOf(R.string.err_block_unsupported, R.string.limit_unsupported, R.string.site_block_unsupported)
    }

    private fun ipOf(mac: String) = lastDevices[mac]?.ip.orEmpty()
    private fun hostOf(mac: String) = lastDevices[mac]?.hostname.orEmpty()

    private suspend fun automate(task: com.capji.netpulse.data.automation.AutomationTask): Result<Unit> {
        val c = creds ?: return notConnected()
        return com.capji.netpulse.data.automation.WebAutomator.run(com.capji.netpulse.AppGraph.context, c, task)
    }

    suspend fun setBlocked(mac: String, blocked: Boolean): Result<Unit> {
        val d = driver.value ?: return notConnected()
        var r = if (Capability.BLOCK in d.capabilities) d.setBlocked(mac, blocked) else Result.failure(UiTextException(UiText(R.string.err_block_unsupported)))
        if (isUnsupported(r)) {
            com.capji.netpulse.data.net.Diag.add("device triple: hostname=${hostOf(mac).ifBlank { "-" }} ip=${ipOf(mac).ifBlank { "-" }} mac=$mac")
            r = automate(com.capji.netpulse.data.automation.AutomationTask(com.capji.netpulse.data.automation.Feature.BLOCK_DEVICE, enable = blocked, mac = mac, ip = ipOf(mac), hostname = hostOf(mac)))
            if (r.isSuccess) autoBlocked.value = if (blocked) autoBlocked.value + mac else autoBlocked.value - mac
        }
        if (r.isSuccess) profile()?.let { com.capji.netpulse.work.Bg.cancelTimer(it.id, mac) }
        return r
    }
    suspend fun setLimit(mac: String, limit: SpeedLimit?): Result<Unit> {
        val d = driver.value ?: return notConnected()
        var r = d.setLimit(mac, limit)
        if (isUnsupported(r)) {
            val diag = com.capji.netpulse.data.net.Diag
            diag.add("device triple: hostname=${hostOf(mac).ifBlank { "-" }} ip=${ipOf(mac).ifBlank { "-" }} mac=$mac")
            if (limit != null && ipOf(mac).isNotBlank()) {
                // Step A: pin MAC <-> IP so a DHCP renewal can't move the device out from under the QoS rule
                val b = automate(com.capji.netpulse.data.automation.AutomationTask(com.capji.netpulse.data.automation.Feature.STATIC_BIND, mac = mac, ip = ipOf(mac), hostname = hostOf(mac)))
                val bid = (b.exceptionOrNull() as? UiTextException)?.text?.id
                diag.add("static DHCP / IP-MAC binding: " + if (b.isSuccess) "saved and verified" else "not applied (${bid ?: b.exceptionOrNull()?.message})")
                if (b.isFailure && bid != R.string.err_feature_missing) return b
            }
            r = automate(
                com.capji.netpulse.data.automation.AutomationTask(
                    com.capji.netpulse.data.automation.Feature.SPEED_LIMIT, enable = limit != null, mac = mac, ip = ipOf(mac), hostname = hostOf(mac),
                    downKbps = limit?.downKbps ?: 0, upKbps = limit?.upKbps ?: 0,
                ),
            )
            if (r.isSuccess) autoLimits.value = if (limit != null) autoLimits.value + (mac to limit) else autoLimits.value - mac
        }
        return r
    }

    suspend fun setDomainsBlocked(domains: Set<String>, blocked: Boolean): Result<Unit> {
        val d = driver.value ?: return notConnected()
        var r = d.setDomainsBlocked(domains, blocked)
        if (isUnsupported(r)) {
            r = automate(com.capji.netpulse.data.automation.AutomationTask(com.capji.netpulse.data.automation.Feature.SITE_BLOCK, enable = blocked, domains = domains.sorted()))
        }
        return r
    }
    suspend fun setQuota(mac: String, quota: DataQuota?) = driver.value?.setQuota(mac, quota) ?: notConnected()
    suspend fun pause(mac: String, minutes: Int): Result<Unit> {
        val r = driver.value?.pause(mac, minutes) ?: return notConnected()
        val p = profile()
        if (r.isSuccess && p != null) {
            if (minutes > 0 && AppGraph.settings.bgTimers.value) {
                val name = (devicesSnapshot()[mac])?.displayName ?: mac
                com.capji.netpulse.work.Bg.startTimer(p, mac, name, minutes)
            } else com.capji.netpulse.work.Bg.cancelTimer(p.id, mac)
        }
        return r
    }

    private fun devicesSnapshot(): Map<String, NetDevice> = lastDevices

    @Volatile private var lastDevices: Map<String, NetDevice> = emptyMap()
    fun remember(list: List<NetDevice>) { lastDevices = list.associateBy { it.mac } }
}
