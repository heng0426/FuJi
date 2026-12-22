package com.xiaofu.daily.sync

import android.content.Context
import com.xiaofu.daily.data.local.XiaoFuDatabase
import com.xiaofu.daily.data.local.dao.SyncDao
import com.xiaofu.daily.data.local.entity.SyncPeerEntity
import com.xiaofu.daily.widget.WidgetUpdater
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class PendingPairing(
    val peerId: String,
    val peerName: String,
    val sasCode: String,
    val deferred: CompletableDeferred<Boolean>,
)

data class SyncPeerUi(
    val entity: SyncPeerEntity,
    val online: Boolean,
    val ip: String?,
    val port: Int,
    val syncing: Boolean,
)

/**
 * 局域网多机同步总协调器（单进程单例，由 AppContainer 初始化并绑定 MainActivity 生命周期）。
 *
 * - 无常驻后台服务：仅在 App 处于前台（onStart..onStop）时监听 TCP/NSD/UDP；
 * - 配对窗口仅在用户打开「局域网同步」页时开放；
 * - 本地写入经 800ms 防抖自动推拉增量；
 * - 实际合入远端变更时刷新小组件，并通过 messages 流发射轻提示。
 */
class SyncCoordinator(
    context: Context,
    private val db: XiaoFuDatabase,
) {
    private val appContext = context.applicationContext
    private val syncDao: SyncDao = db.syncDao()
    private val photoDir = File(appContext.filesDir, "photos").apply { mkdirs() }
    private val stagingDir = File(appContext.cacheDir, "sync_staging").apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val syncStore = RoomSyncStore(db, photoDir)
    private val peerStore = RoomSyncPeerStore(syncDao)

    private val _foreground = MutableStateFlow(false)
    private val _pairingWindowOpen = MutableStateFlow(false)
    private val _deviceInfo = MutableStateFlow(DeviceIdentity.current(appContext))
    val deviceInfo: StateFlow<DeviceInfo> = _deviceInfo.asStateFlow()

    private val _autoSyncEnabled = MutableStateFlow(DeviceIdentity.autoSyncEnabled(appContext))
    val autoSyncEnabled: StateFlow<Boolean> = _autoSyncEnabled.asStateFlow()

    private val _localPort = MutableStateFlow(SyncPeerEntity.DEFAULT_PORT)
    val localPort: StateFlow<Int> = _localPort.asStateFlow()

    private val _syncingPeerIds = MutableStateFlow<Set<String>>(emptySet())
    val syncingPeerIds: StateFlow<Set<String>> = _syncingPeerIds.asStateFlow()

    private val _pendingPairing = MutableStateFlow<PendingPairing?>(null)
    val pendingPairing: StateFlow<PendingPairing?> = _pendingPairing.asStateFlow()

    private val _pairingBusy = MutableStateFlow(false)
    val pairingBusy: StateFlow<Boolean> = _pairingBusy.asStateFlow()

    private val _messages = MutableSharedFlow<String>(
        extraBufferCapacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    @Volatile
    private var cachedPeerIds: Set<String> = emptySet()

    private val lastAutoAttemptAt = ConcurrentHashMap<String, Long>()
    private var debounceJob: Job? = null

    private val transport = SyncTransport(
        deviceInfo = { _deviceInfo.value },
        syncStore = syncStore,
        peerStore = peerStore,
        photoDir = photoDir,
        stagingDir = stagingDir,
        pairingWindowOpen = { _pairingWindowOpen.value },
        pairingApproval = object : PairingApprovalCallback {
            override suspend fun confirmPairing(peerId: String, peerName: String, sasCode: String): Boolean {
                val deferred = CompletableDeferred<Boolean>()
                val request = PendingPairing(peerId, peerName, sasCode, deferred)
                _pendingPairing.value = request
                return try {
                    withTimeoutOrNull(PAIR_CONFIRM_TIMEOUT_MS) { deferred.await() } ?: false
                } finally {
                    if (_pendingPairing.value === request) {
                        _pendingPairing.value = null
                    }
                }
            }
        },
        onSyncCompleted = { result -> handleSyncSuccess(result) },
        onPaired = { peer ->
            _messages.tryEmit("已与 ${peer.deviceName} 配对")
            scope.launch {
                delay(250L)
                syncPeer(peer.deviceId, userInitiated = true)
            }
        },
    )

    private val discovery = LanDiscovery(
        context = appContext,
        deviceInfo = { _deviceInfo.value },
        tcpPort = { transport.boundPort },
        pairingWindowOpen = { _pairingWindowOpen.value },
        knownPeerIds = { cachedPeerIds },
        onPeerSeen = { peer -> onDiscoveredPeerSeen(peer) },
    )

    val isOnWifi: StateFlow<Boolean> = discovery.isOnWifi
    val localIp: StateFlow<String?> = discovery.localIp

    val peers: Flow<List<SyncPeerEntity>> = syncDao.observePeers()

    val peerItems: Flow<List<SyncPeerUi>> = combine(
        syncDao.observePeers(),
        discovery.peers,
        _syncingPeerIds,
    ) { entities, discovered, syncing ->
        val onlineMap = discovered.associateBy { it.deviceId }
        entities.map { entity ->
            val online = onlineMap[entity.deviceId]
            SyncPeerUi(
                entity = entity,
                online = online != null,
                ip = online?.ip ?: entity.lastIp,
                port = online?.port ?: entity.lastPort,
                syncing = entity.deviceId in syncing,
            )
        }
    }

    val nearbyUnpaired: Flow<List<DiscoveredPeer>> = combine(
        syncDao.observePeers(),
        discovery.peers,
    ) { entities, discovered ->
        val known = entities.mapTo(mutableSetOf()) { it.deviceId }
        discovered.filter { it.pairOpen && it.deviceId !in known }
    }

    init {
        scope.launch {
            syncDao.observePeers().collect { list ->
                cachedPeerIds = list.mapTo(mutableSetOf()) { it.deviceId }
            }
        }
    }

    // ---------- 生命周期 ----------

    fun onAppStarted() {
        if (_foreground.value) return
        _foreground.value = true
        val port = transport.startServer(scope)
        if (port > 0) _localPort.value = port
        discovery.start(scope)
        if (_autoSyncEnabled.value) {
            scope.launch {
                delay(300L)
                probeCachedPeersAndSync()
            }
        }
    }

    fun onAppStopped() {
        if (!_foreground.value) return
        _foreground.value = false
        debounceJob?.cancel()
        _pendingPairing.value?.deferred?.complete(false)
        discovery.stop()
        transport.stopServer()
    }

    fun setPairingWindowOpen(open: Boolean) {
        if (_pairingWindowOpen.value == open) return
        _pairingWindowOpen.value = open
        if (_foreground.value) {
            discovery.refreshAdvertisement(scope)
            if (open) discovery.sendDiscoverNow(scope)
        }
    }

    // ---------- 用户操作 ----------

    fun renameDevice(newName: String) {
        _deviceInfo.value = DeviceIdentity.setDeviceName(appContext, newName)
        if (_foreground.value) discovery.refreshAdvertisement(scope)
    }

    fun setAutoSyncEnabled(enabled: Boolean) {
        DeviceIdentity.setAutoSyncEnabled(appContext, enabled)
        _autoSyncEnabled.value = enabled
        if (enabled && _foreground.value) {
            scope.launch { probeCachedPeersAndSync() }
        }
    }

    fun respondPairing(approved: Boolean) {
        _pendingPairing.value?.deferred?.complete(approved)
    }

    fun rescan() {
        discovery.sendDiscoverNow(scope)
    }

    fun pairWithPeer(peer: DiscoveredPeer) {
        if (_pairingBusy.value) return
        scope.launch {
            _pairingBusy.value = true
            try {
                when (val out = transport.pairWith(peer.ip, peer.port)) {
                    is PairOutcome.Paired -> Unit
                    is PairOutcome.Rejected -> _messages.tryEmit(out.reason)
                    is PairOutcome.Failed -> _messages.tryEmit("配对失败：${out.message}")
                }
            } finally {
                _pairingBusy.value = false
            }
        }
    }

    /** 手动输入 IP[:端口] 兜底：若命中已配对设备上次 IP 则直连同步，否则发起 6 位码配对 */
    fun connectManual(rawAddress: String) {
        val parsed = parseManualAddress(rawAddress)
        if (parsed == null) {
            _messages.tryEmit("请输入有效的地址，例如 192.168.1.10:45679")
            return
        }
        val (host, port) = parsed
        scope.launch {
            val matchedPeer = syncDao.getPeers().firstOrNull { it.lastIp == host }
            if (matchedPeer != null) {
                syncPeer(matchedPeer.deviceId, overrideHost = host, overridePort = port, userInitiated = true)
            } else {
                _pairingBusy.value = true
                try {
                    when (val out = transport.pairWith(host, port)) {
                        is PairOutcome.Paired -> Unit
                        is PairOutcome.Rejected -> _messages.tryEmit(out.reason)
                        is PairOutcome.Failed -> _messages.tryEmit("连接失败：${out.message}")
                    }
                } finally {
                    _pairingBusy.value = false
                }
            }
        }
    }

    fun syncPeer(
        peerId: String,
        overrideHost: String? = null,
        overridePort: Int? = null,
        userInitiated: Boolean = true,
    ) {
        scope.launch {
            val peer = syncDao.getPeer(peerId) ?: return@launch
            val online = discovery.peers.value.firstOrNull { it.deviceId == peerId }
            val host = overrideHost ?: online?.ip ?: peer.lastIp
            val port = overridePort ?: online?.port ?: peer.lastPort
            if (host.isNullOrBlank()) {
                if (userInitiated) _messages.tryEmit("${peer.deviceName} 当前不在线")
                return@launch
            }
            _syncingPeerIds.update { it + peerId }
            try {
                when (val outcome = transport.syncWith(peerId, host, port)) {
                    is SyncOutcome.Success -> {
                        if (userInitiated && outcome.applied.totalChanges == 0 && outcome.photosReceived == 0) {
                            _messages.tryEmit("已与 ${outcome.peerName} 同步，已是最新")
                        }
                    }
                    is SyncOutcome.Busy -> {
                        if (userInitiated) _messages.tryEmit("${peer.deviceName} 正在同步中")
                    }
                    is SyncOutcome.ProtocolMismatch -> {
                        val msg = if (outcome.remoteVersion > SYNC_PROTOCOL_VERSION) {
                            "对方小福日常版本较新，请先升级后再同步"
                        } else {
                            "对方小福日常版本较旧，请先升级对方应用"
                        }
                        _messages.tryEmit(msg)
                    }
                    is SyncOutcome.Unpaired -> {
                        if (userInitiated) _messages.tryEmit("${peer.deviceName} 已解除配对，请重新配对")
                    }
                    is SyncOutcome.Failed -> {
                        if (userInitiated) _messages.tryEmit("同步失败：${outcome.message}")
                    }
                }
            } finally {
                _syncingPeerIds.update { it - peerId }
            }
        }
    }

    fun unpair(peerId: String) {
        scope.launch {
            val peer = syncDao.getPeer(peerId)
            syncDao.deletePeer(peerId)
            if (peer != null) _messages.tryEmit("已解除与 ${peer.deviceName} 的配对")
        }
    }

    /** 本地写入提交后的防抖触发：800ms 后向所有在线/上次可达的已配对设备同步 */
    fun notifyLocalChange() {
        if (!_foreground.value || !_autoSyncEnabled.value || !discovery.isOnWifi.value) return
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(LOCAL_CHANGE_DEBOUNCE_MS)
            probeCachedPeersAndSync()
        }
    }

    private fun onDiscoveredPeerSeen(peer: DiscoveredPeer) {
        if (!_foreground.value || !_autoSyncEnabled.value) return
        if (peer.deviceId !in cachedPeerIds) return
        val now = System.currentTimeMillis()
        val last = lastAutoAttemptAt[peer.deviceId] ?: 0L
        if (now - last < AUTO_SYNC_COOLDOWN_MS) return

        // 字典序较小的一方立即发起，较大的一方延迟 1.2s 兜底（解决"先开的手机已在前台"时双方都能触发）
        val iAmInitiator = _deviceInfo.value.id < peer.deviceId
        lastAutoAttemptAt[peer.deviceId] = now
        scope.launch {
            if (!iAmInitiator) {
                delay(1_200L)
                val p = syncDao.getPeer(peer.deviceId) ?: return@launch
                if (System.currentTimeMillis() - p.lastSyncedAt < 3_000L) return@launch
            }
            syncPeer(peer.deviceId, overrideHost = peer.ip, overridePort = peer.port, userInitiated = false)
        }
    }

    private suspend fun probeCachedPeersAndSync() {
        if (!_foreground.value || !_autoSyncEnabled.value || !discovery.isOnWifi.value) return
        val peers = syncDao.getPeers()
        val onlineMap = discovery.peers.value.associateBy { it.deviceId }
        val now = System.currentTimeMillis()
        peers.forEach { peer ->
            val online = onlineMap[peer.deviceId]
            val ip = online?.ip ?: peer.lastIp ?: return@forEach
            val port = online?.port ?: peer.lastPort
            val last = lastAutoAttemptAt[peer.deviceId] ?: 0L
            if (now - last < AUTO_SYNC_COOLDOWN_MS) return@forEach
            lastAutoAttemptAt[peer.deviceId] = now
            syncPeer(peer.deviceId, overrideHost = ip, overridePort = port, userInitiated = false)
        }
    }

    private fun handleSyncSuccess(outcome: SyncOutcome.Success) {
        if (outcome.applied.totalChanges > 0 || outcome.photosReceived > 0) {
            WidgetUpdater.refreshAllAsync(appContext)
        }
        val summary = outcome.applied.summaryText()
        if (summary.isNotEmpty()) {
            _messages.tryEmit("已与 ${outcome.peerName} 同步：$summary")
        }
    }

    private class RoomSyncPeerStore(private val dao: SyncDao) : SyncPeerStore {
        override suspend fun getPeer(deviceId: String): SyncPeerEntity? = dao.getPeer(deviceId)
        override suspend fun upsertPeer(peer: SyncPeerEntity) = dao.upsertPeer(peer)
        override suspend fun updatePeerEndpoint(deviceId: String, ip: String?, port: Int) =
            dao.updatePeerEndpoint(deviceId, ip, port)
        override suspend fun updatePeerName(deviceId: String, name: String) =
            dao.updatePeerName(deviceId, name)
        override suspend fun updatePeerSyncProgress(deviceId: String, remoteSeq: Long, syncedAt: Long) =
            dao.updatePeerSyncProgress(deviceId, remoteSeq, syncedAt)
    }

    companion object {
        private const val LOCAL_CHANGE_DEBOUNCE_MS = 800L
        private const val AUTO_SYNC_COOLDOWN_MS = 3_500L
        private const val PAIR_CONFIRM_TIMEOUT_MS = 60_000L

        private val IPV4_PATTERN = Regex("""^(\d{1,3}\.){3}\d{1,3}$""")

        fun parseManualAddress(raw: String): Pair<String, Int>? {
            val clean = raw.trim()
            if (clean.isEmpty()) return null
            val parts = clean.split(":")
            val host = parts[0].trim()
            val port = when (parts.size) {
                1 -> SyncPeerEntity.DEFAULT_PORT
                2 -> parts[1].trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
                else -> return null
            }
            if (!IPV4_PATTERN.matches(host)) return null
            val octetsValid = host.split(".").all { it.toIntOrNull() in 0..255 }
            if (!octetsValid) return null
            return host to port
        }
    }
}
