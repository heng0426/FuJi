package com.xiaofu.daily.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.util.Base64
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class DiscoveredPeer(
    val deviceId: String,
    val deviceName: String,
    val ip: String,
    val port: Int,
    val pairOpen: Boolean,
    val lastSeenAt: Long,
)

/**
 * 局域网双发现引擎（零第三方依赖）：
 * 1. Android NSD (mDNS)：服务类型 `_xiaofudaily._tcp.`，实例名纯 ASCII 避开部分 ROM 中文截断；
 * 2. UDP 广播（端口 45678）：绕过屏蔽组播 mDNS 的家用路由器；
 * 3. Wi-Fi 网络状态监听与本机 IPv4 获取（同步持有 MulticastLock 仅在前台生效）。
 */
class LanDiscovery(
    context: Context,
    private val deviceInfo: () -> DeviceInfo,
    private val tcpPort: () -> Int,
    private val pairingWindowOpen: () -> Boolean,
    private val knownPeerIds: () -> Set<String>,
    private val onPeerSeen: ((DiscoveredPeer) -> Unit)? = null,
) {
    private val appContext = context.applicationContext
    private val connectivity = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val wifiManager = appContext.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val nsdManager = appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager

    private val seenMap = ConcurrentHashMap<String, DiscoveredPeer>()
    private val _peers = MutableStateFlow<List<DiscoveredPeer>>(emptyList())
    val peers: StateFlow<List<DiscoveredPeer>> = _peers.asStateFlow()

    private val _isOnWifi = MutableStateFlow(checkIsOnWifi())
    val isOnWifi: StateFlow<Boolean> = _isOnWifi.asStateFlow()

    private val _localIp = MutableStateFlow<String?>(if (_isOnWifi.value) findLocalWifiIpv4() else null)
    val localIp: StateFlow<String?> = _localIp.asStateFlow()

    private var multicastLock: WifiManager.MulticastLock? = null
    private var udpSocket: DatagramSocket? = null
    private var udpJob: Job? = null
    private var beaconJob: Job? = null
    private var pruneJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var registeredServiceName: String? = null
    private var activeScope: CoroutineScope? = null

    // Android 老版本 NsdManager.resolveService 不允许并发调用，这里串行排队
    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    @Volatile
    private var running = false

    fun start(scope: CoroutineScope) {
        if (running) return
        running = true
        activeScope = scope
        refreshNetworkInfo()
        registerNetworkCallback()
        if (_isOnWifi.value) {
            startLanChannels(scope)
        }
    }

    fun stop() {
        if (!running) return
        running = false
        activeScope = null
        unregisterNetworkCallback()
        stopLanChannels()
        seenMap.clear()
        _peers.value = emptyList()
    }

    /** 切换“开放配对窗口”或昵称变更后立即重新广播 */
    fun refreshAdvertisement(scope: CoroutineScope) {
        if (!running) return
        refreshNetworkInfo()
        if (!_isOnWifi.value) {
            stopLanChannels()
            return
        }
        if (udpSocket == null) {
            startLanChannels(scope)
        } else {
            // 更新 NSD TXT 记录并补发一轮 UDP 探测
            stopNsd()
            startNsd()
            scope.launch(Dispatchers.IO) { sendUdpDiscover() }
        }
    }

    fun sendDiscoverNow(scope: CoroutineScope) {
        if (!running || !_isOnWifi.value) return
        scope.launch(Dispatchers.IO) { sendUdpDiscover() }
    }

    private fun startLanChannels(scope: CoroutineScope) {
        if (udpSocket != null) return
        acquireMulticastLock()
        startNsd()
        startUdp(scope)
        beaconJob = scope.launch(Dispatchers.IO) {
            sendUdpDiscover()
            while (isActive && running) {
                delay(if (pairingWindowOpen()) PAIR_BEACON_MS else IDLE_BEACON_MS)
                sendUdpDiscover()
            }
        }
        pruneJob = scope.launch(Dispatchers.Default) {
            while (isActive && running) {
                delay(5_000L)
                pruneStalePeers()
            }
        }
    }

    private fun stopLanChannels() {
        beaconJob?.cancel()
        beaconJob = null
        pruneJob?.cancel()
        pruneJob = null
        udpJob?.cancel()
        udpJob = null
        runCatching { udpSocket?.close() }
        udpSocket = null
        stopNsd()
        releaseMulticastLock()
    }

    private fun startNsd() {
        val mgr = nsdManager ?: return
        val port = tcpPort()
        if (port <= 0) return
        val me = deviceInfo()
        val info = NsdServiceInfo().apply {
            serviceName = "XiaoFu-${me.id.take(8)}"
            serviceType = SERVICE_TYPE
            setPort(port)
            runCatching {
                setAttribute("v", SYNC_PROTOCOL_VERSION.toString())
                setAttribute("id", me.id)
                setAttribute("name", Base64.encodeToString(me.name.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
                setAttribute("pair", if (pairingWindowOpen()) "1" else "0")
            }
        }
        val regListener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                registeredServiceName = serviceInfo.serviceName
            }
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
        }
        registrationListener = regListener
        runCatching { mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, regListener) }

        val discListener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (serviceInfo.serviceType != SERVICE_TYPE) return
                if (serviceInfo.serviceName == registeredServiceName) return
                enqueueResolve(serviceInfo)
            }
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val idPrefix = serviceInfo.serviceName.removePrefix("XiaoFu-")
                if (idPrefix.length == 8) {
                    val toRemove = seenMap.keys.filter { it.startsWith(idPrefix) }
                    if (toRemove.isNotEmpty()) {
                        toRemove.forEach { seenMap.remove(it) }
                        publishPeers()
                    }
                }
            }
        }
        discoveryListener = discListener
        runCatching { mgr.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discListener) }
    }

    private fun stopNsd() {
        val mgr = nsdManager ?: return
        discoveryListener?.let { runCatching { mgr.stopServiceDiscovery(it) } }
        discoveryListener = null
        registrationListener?.let { runCatching { mgr.unregisterService(it) } }
        registrationListener = null
        synchronized(resolveQueue) {
            resolveQueue.clear()
            resolving = false
        }
    }

    private fun enqueueResolve(info: NsdServiceInfo) {
        synchronized(resolveQueue) {
            resolveQueue.addLast(info)
            if (resolving) return
            resolving = true
        }
        resolveNext()
    }

    @Suppress("DEPRECATION")
    private fun resolveNext() {
        val next = synchronized(resolveQueue) {
            if (resolveQueue.isEmpty()) {
                resolving = false
                return
            }
            resolveQueue.removeFirst()
        }
        val mgr = nsdManager ?: return
        runCatching {
            mgr.resolveService(
                next,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                        resolveNext()
                    }
                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        handleNsdResolved(serviceInfo)
                        resolveNext()
                    }
                },
            )
        }.onFailure { resolveNext() }
    }

    @Suppress("DEPRECATION")
    private fun handleNsdResolved(info: NsdServiceInfo) {
        val attrs = info.attributes ?: return
        val id = attrs["id"]?.toString(Charsets.UTF_8)?.takeIf { it.isNotBlank() } ?: return
        val me = deviceInfo()
        if (id == me.id) return
        val ip = info.host?.hostAddress?.takeIf { it.isNotBlank() && !it.startsWith("127.") } ?: return
        val port = info.port.takeIf { it in 1..65535 } ?: return
        val name = attrs["name"]?.let { raw ->
            runCatching {
                String(Base64.decode(raw, Base64.DEFAULT), Charsets.UTF_8)
            }.getOrNull()
        }?.trim()?.take(DeviceIdentity.MAX_NAME_LENGTH)?.ifBlank { "家人手机" } ?: "家人手机"
        val pairOpen = attrs["pair"]?.toString(Charsets.UTF_8) == "1"

        val isTrusted = id in knownPeerIds()
        if (!isTrusted && !(pairingWindowOpen() && pairOpen)) return
        recordPeer(DiscoveredPeer(id, name, ip, port, pairOpen, System.currentTimeMillis()))
    }

    private fun startUdp(scope: CoroutineScope) {
        val sock = runCatching {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(UDP_PORT))
            }
        }.getOrElse {
            runCatching {
                DatagramSocket().apply { broadcast = true }
            }.getOrNull() ?: return
        }
        udpSocket = sock
        udpJob = scope.launch(Dispatchers.IO) {
            val buf = ByteArray(2048)
            val packet = DatagramPacket(buf, buf.size)
            while (isActive && !sock.isClosed) {
                try {
                    sock.receive(packet)
                    val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                    handleUdpPacket(sock, packet.address, packet.port, text)
                } catch (_: Throwable) {
                    if (sock.isClosed) break
                }
            }
        }
    }

    private fun handleUdpPacket(sock: DatagramSocket, senderIp: InetAddress, senderPort: Int, text: String) {
        val msg = runCatching { SimpleJson.decodeObject(text) }.getOrNull() ?: return
        val type = runCatching { msg.jStr("t") }.getOrNull() ?: return
        val senderId = runCatching { msg.jStr("id") }.getOrNull()?.takeIf { it.isNotBlank() } ?: return
        val me = deviceInfo()
        if (senderId == me.id) return
        val ip = senderIp.hostAddress?.takeIf { it.isNotBlank() && !it.startsWith("127.") } ?: return
        val port = msg.jIntOrNull("port")?.takeIf { it in 1..65535 } ?: return
        val name = msg.jStrOrNull("name")?.trim()?.take(DeviceIdentity.MAX_NAME_LENGTH)?.ifBlank { "家人手机" } ?: "家人手机"
        val pairOpen = msg.jBool("pair", false)
        val isTrusted = senderId in knownPeerIds()

        // 仅在开放配对窗口或对方已信任时才应答，普通前台对陌生设备保持隐身
        if (type == "DISCOVER" && (pairingWindowOpen() || isTrusted)) {
            sendUdpPacket(sock, senderIp, senderPort, buildBeacon("ANNOUNCE"))
        }

        if (isTrusted || (pairingWindowOpen() && pairOpen)) {
            recordPeer(DiscoveredPeer(senderId, name, ip, port, pairOpen, System.currentTimeMillis()))
        }
    }

    private fun sendUdpDiscover() {
        val sock = udpSocket ?: return
        val port = tcpPort()
        if (port <= 0) return
        val payload = buildBeacon("DISCOVER")
        val targets = buildSet {
            add("255.255.255.255")
            findBroadcastAddress()?.let { add(it) }
        }
        targets.forEach { addr ->
            runCatching {
                sendUdpPacket(sock, InetAddress.getByName(addr), UDP_PORT, payload)
            }
        }
    }

    private fun sendUdpPacket(sock: DatagramSocket, addr: InetAddress, port: Int, payload: ByteArray) {
        sock.send(DatagramPacket(payload, payload.size, addr, port))
    }

    private fun buildBeacon(type: String): ByteArray {
        val me = deviceInfo()
        return SimpleJson.encode(
            linkedMapOf(
                "t" to type,
                "v" to SYNC_PROTOCOL_VERSION,
                "id" to me.id,
                "name" to me.name,
                "port" to tcpPort(),
                "pair" to pairingWindowOpen(),
            ),
        ).toByteArray(Charsets.UTF_8)
    }

    private fun recordPeer(peer: DiscoveredPeer) {
        seenMap[peer.deviceId] = peer
        publishPeers()
        onPeerSeen?.invoke(peer)
    }

    private fun pruneStalePeers() {
        val cutoff = System.currentTimeMillis() - PEER_TTL_MS
        var removed = false
        val it = seenMap.entries.iterator()
        while (it.hasNext()) {
            if (it.next().value.lastSeenAt < cutoff) {
                it.remove()
                removed = true
            }
        }
        if (removed) publishPeers()
    }

    private fun publishPeers() {
        _peers.value = seenMap.values.sortedBy { it.deviceName }
    }

    private fun registerNetworkCallback() {
        val cm = connectivity ?: return
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                refreshNetworkInfo()
                if (running && _isOnWifi.value) {
                    activeScope?.let { startLanChannels(it) }
                }
            }
            override fun onLost(network: Network) {
                refreshNetworkInfo()
                if (!_isOnWifi.value) {
                    stopLanChannels()
                    seenMap.clear()
                    _peers.value = emptyList()
                }
            }
        }
        networkCallback = cb
        runCatching { cm.registerNetworkCallback(req, cb) }
    }

    private fun unregisterNetworkCallback() {
        val cm = connectivity ?: return
        networkCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        networkCallback = null
    }

    private fun refreshNetworkInfo() {
        val onWifi = checkIsOnWifi()
        _isOnWifi.value = onWifi
        _localIp.value = if (onWifi) findLocalWifiIpv4() else null
    }

    private fun checkIsOnWifi(): Boolean {
        val cm = connectivity ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private fun acquireMulticastLock() {
        runCatching {
            if (multicastLock == null) {
                multicastLock = wifiManager?.createMulticastLock("XiaoFuSync")?.apply {
                    setReferenceCounted(false)
                }
            }
            multicastLock?.acquire()
        }
    }

    private fun releaseMulticastLock() {
        runCatching {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        }
    }

    private fun findLocalWifiIpv4(): String? = runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        interfaces
            .filter { it.isUp && !it.isLoopback && !it.name.startsWith("rmnet") && !it.name.startsWith("tun") }
            .sortedByDescending { if (it.name.startsWith("wlan") || it.name.startsWith("wifi")) 1 else 0 }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && !it.isLoopbackAddress && it.isSiteLocalAddress }
            ?.hostAddress
    }.getOrNull()

    private fun findBroadcastAddress(): String? = runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        interfaces
            .filter { it.isUp && !it.isLoopback && (it.name.startsWith("wlan") || it.name.startsWith("wifi")) }
            .flatMap { it.interfaceAddresses }
            .firstOrNull { it.address is Inet4Address && !it.address.isLoopbackAddress }
            ?.broadcast
            ?.hostAddress
    }.getOrNull()

    companion object {
        const val SERVICE_TYPE = "_xiaofudaily._tcp."
        const val UDP_PORT = 45678
        private const val PAIR_BEACON_MS = 3_000L
        private const val IDLE_BEACON_MS = 12_000L
        private const val PEER_TTL_MS = 25_000L
    }
}
