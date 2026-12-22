package com.xiaofu.daily.sync

import com.xiaofu.daily.data.local.entity.SyncPeerEntity
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 已配对设备存取抽象（生产走 Room SyncDao，单测走内存 Map） */
interface SyncPeerStore {
    suspend fun getPeer(deviceId: String): SyncPeerEntity?
    suspend fun upsertPeer(peer: SyncPeerEntity)
    suspend fun updatePeerEndpoint(deviceId: String, ip: String?, port: Int)
    suspend fun updatePeerName(deviceId: String, name: String)
    suspend fun updatePeerSyncProgress(deviceId: String, remoteSeq: Long, syncedAt: Long)
}

/** 6 位配对核对码交互回调 */
interface PairingApprovalCallback {
    /** 弹出核对弹窗等待用户确认；返回 true 表示确认配对，false 表示取消或超时 */
    suspend fun confirmPairing(peerId: String, peerName: String, sasCode: String): Boolean
}

sealed interface SyncOutcome {
    data class Success(
        val peerId: String,
        val peerName: String,
        val applied: SyncApplyStats,
        val photosReceived: Int,
        val photosSent: Int,
    ) : SyncOutcome

    data class Busy(val peerId: String) : SyncOutcome
    data class ProtocolMismatch(val remoteVersion: Int) : SyncOutcome
    data class Unpaired(val peerId: String) : SyncOutcome
    data class Failed(val message: String, val cause: Throwable? = null) : SyncOutcome
}

sealed interface PairOutcome {
    data class Paired(val peer: SyncPeerEntity) : PairOutcome
    data class Rejected(val reason: String) : PairOutcome
    data class Failed(val message: String, val cause: Throwable? = null) : PairOutcome
}

/**
 * 局域网 TCP 同步服务端与客户端（零第三方依赖）：
 * - 帧协议：4 字节大端长度 + 负载（握手明文 JSON，认证后全部走 AES-256-GCM 加密）
 * - 加密负载首字节：0x01 = JSON 控制/增量消息，0x02 = 原始照片二进制分片
 */
class SyncTransport(
    private val deviceInfo: () -> DeviceInfo,
    private val syncStore: SyncStore,
    private val peerStore: SyncPeerStore,
    private val photoDir: File,
    private val stagingDir: File,
    private val pairingWindowOpen: () -> Boolean,
    private val pairingApproval: PairingApprovalCallback,
    private val onSyncCompleted: ((SyncOutcome.Success) -> Unit)? = null,
    private val onPaired: ((SyncPeerEntity) -> Unit)? = null,
) {
    private val activePeers = ConcurrentHashMap.newKeySet<String>()
    private val pairingLock = Any()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var acceptJob: Job? = null

    @Volatile
    private var pairingInProgress = false

    val boundPort: Int
        get() = serverSocket?.localPort ?: 0

    fun startServer(scope: CoroutineScope, preferredPort: Int = SyncPeerEntity.DEFAULT_PORT): Int {
        if (serverSocket != null && serverSocket?.isClosed == false) return boundPort
        val ss = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(preferredPort))
            }
        } catch (_: IOException) {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(0))
            }
        }
        serverSocket = ss
        acceptJob = scope.launch(Dispatchers.IO) {
            while (isActive && !ss.isClosed) {
                val socket = try {
                    ss.accept()
                } catch (_: IOException) {
                    break
                }
                launch(Dispatchers.IO) {
                    socket.use { handleIncoming(it) }
                }
            }
        }
        return ss.localPort
    }

    fun stopServer() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    // ---------- 主动发起配对 ----------

    suspend fun pairWith(
        host: String,
        port: Int,
        timeoutMs: Int = CONNECT_TIMEOUT_MS,
    ): PairOutcome = withContext(Dispatchers.IO) {
        if (!tryAcquirePairing()) return@withContext PairOutcome.Rejected("当前正在配对，请稍后再试")
        try {
            Socket().use { socket ->
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                socket.soTimeout = NORMAL_SO_TIMEOUT_MS
                val conn = FrameConn(socket)
                val me = deviceInfo()
                val keyPair = SyncCrypto.generateEcKeyPair()
                val pubB64 = SyncCrypto.encodePublicKey(keyPair.public)
                val nonceA = SyncCrypto.randomNonce()

                conn.writePlainJson(
                    linkedMapOf(
                        "t" to "PAIR_HELLO",
                        "proto" to SYNC_PROTOCOL_VERSION,
                        "id" to me.id,
                        "name" to me.name,
                        "port" to boundPort.takeIf { it > 0 },
                        "pub" to pubB64,
                        "nonce" to SyncCrypto.toBase64(nonceA),
                    ),
                )

                val reply = conn.readPlainJson()
                when (reply.jStr("t")) {
                    "PAIR_REJECT" -> return@withContext PairOutcome.Rejected(
                        rejectReasonToText(reply.jStrOrNull("reason")),
                    )
                    "PAIR_HELLO_ACK" -> Unit
                    else -> return@withContext PairOutcome.Failed("配对响应格式无效")
                }

                val remoteProto = reply.jInt("proto", -1)
                if (remoteProto != SYNC_PROTOCOL_VERSION) {
                    return@withContext PairOutcome.Rejected(protoMismatchText(remoteProto))
                }
                val peerId = reply.jStr("id")
                if (peerId == me.id) return@withContext PairOutcome.Rejected("不能与本机配对")
                val peerName = reply.jStr("name").trim().take(DeviceIdentity.MAX_NAME_LENGTH).ifBlank { "家人手机" }
                val peerPubBytes = SyncCrypto.fromBase64(reply.jStr("pub"))
                val peerPub = SyncCrypto.decodePublicKey(reply.jStr("pub"))
                val nonceB = SyncCrypto.fromBase64(reply.jStr("nonce"))

                val ecdhSecret = SyncCrypto.ecdhSharedSecret(keyPair.private, peerPub)
                val candidateKey = SyncCrypto.derivePairingKey(ecdhSecret, nonceA, nonceB)
                val sasCode = SyncCrypto.deriveSasCode(keyPair.public.encoded, peerPubBytes, nonceA, nonceB)

                socket.soTimeout = PAIRING_CONFIRM_TIMEOUT_MS
                val approved = pairingApproval.confirmPairing(peerId, peerName, sasCode)
                if (!approved) {
                    runCatching { conn.writePlainJson(linkedMapOf("t" to "PAIR_CANCEL")) }
                    return@withContext PairOutcome.Rejected("已取消配对")
                }

                val confirmMacA = SyncCrypto.macProof(candidateKey, "CONFIRM|${me.id}|$peerId")
                conn.writePlainJson(linkedMapOf("t" to "PAIR_CONFIRM", "mac" to confirmMacA))

                val peerConfirm = conn.readPlainJson()
                if (peerConfirm.jStr("t") != "PAIR_CONFIRM") {
                    return@withContext PairOutcome.Rejected("对方已取消配对")
                }
                val macB = peerConfirm.jStr("mac")
                if (!SyncCrypto.verifyMacProof(candidateKey, "CONFIRM|$peerId|${me.id}", macB)) {
                    return@withContext PairOutcome.Failed("配对校验失败，请重试")
                }

                val peer = SyncPeerEntity(
                    deviceId = peerId,
                    deviceName = peerName,
                    sharedSecretB64 = SyncCrypto.toBase64(candidateKey),
                    lastIp = host,
                    lastPort = port,
                    lastRemoteSeq = 0L,
                    lastSyncedAt = 0L,
                    pairedAt = System.currentTimeMillis(),
                )
                peerStore.upsertPeer(peer)
                onPaired?.invoke(peer)
                PairOutcome.Paired(peer)
            }
        } catch (_: SocketTimeoutException) {
            PairOutcome.Failed("连接或确认超时")
        } catch (t: Throwable) {
            PairOutcome.Failed(t.message?.takeIf { it.isNotBlank() } ?: "配对失败", t)
        } finally {
            releasePairing()
        }
    }

    // ---------- 主动发起加密同步 ----------

    suspend fun syncWith(
        peerId: String,
        host: String,
        port: Int,
        timeoutMs: Int = CONNECT_TIMEOUT_MS,
    ): SyncOutcome = withContext(Dispatchers.IO) {
        val peer = peerStore.getPeer(peerId) ?: return@withContext SyncOutcome.Unpaired(peerId)
        if (!activePeers.add(peerId)) return@withContext SyncOutcome.Busy(peerId)
        try {
            Socket().use { socket ->
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                socket.soTimeout = NORMAL_SO_TIMEOUT_MS
                val conn = FrameConn(socket)
                val me = deviceInfo()
                val key = SyncCrypto.fromBase64(peer.sharedSecretB64)
                val nonceC = SyncCrypto.randomNonce()

                conn.writePlainJson(
                    linkedMapOf(
                        "t" to "AUTH_HELLO",
                        "proto" to SYNC_PROTOCOL_VERSION,
                        "id" to me.id,
                        "name" to me.name,
                        "port" to boundPort.takeIf { it > 0 },
                        "nonce" to SyncCrypto.toBase64(nonceC),
                    ),
                )

                val challenge = conn.readPlainJson()
                when (challenge.jStr("t")) {
                    "AUTH_REJECT" -> {
                        val reason = challenge.jStrOrNull("reason")
                        return@withContext when {
                            reason == "busy" -> SyncOutcome.Busy(peerId)
                            reason == "unpaired" -> SyncOutcome.Unpaired(peerId)
                            reason?.startsWith("proto_") == true -> SyncOutcome.ProtocolMismatch(
                                challenge.jInt("proto", -1),
                            )
                            else -> SyncOutcome.Failed(rejectReasonToText(reason))
                        }
                    }
                    "AUTH_CHALLENGE" -> Unit
                    else -> return@withContext SyncOutcome.Failed("认证响应格式无效")
                }

                val remoteProto = challenge.jInt("proto", -1)
                if (remoteProto != SYNC_PROTOCOL_VERSION) {
                    return@withContext SyncOutcome.ProtocolMismatch(remoteProto)
                }
                val remoteId = challenge.jStr("id")
                if (remoteId != peerId) {
                    return@withContext SyncOutcome.Failed("设备身份不匹配")
                }
                val remoteName = challenge.jStr("name").trim().take(DeviceIdentity.MAX_NAME_LENGTH)
                    .ifBlank { peer.deviceName }
                val nonceS = SyncCrypto.fromBase64(challenge.jStr("nonce"))
                val serverMac = challenge.jStr("mac")
                val serverLabel = "S|${SyncCrypto.toBase64(nonceC)}|${SyncCrypto.toBase64(nonceS)}|$peerId"
                if (!SyncCrypto.verifyMacProof(key, serverLabel, serverMac)) {
                    return@withContext SyncOutcome.Failed("设备认证失败，可能需要重新配对")
                }

                val clientLabel = "C|${SyncCrypto.toBase64(nonceC)}|${SyncCrypto.toBase64(nonceS)}|${me.id}"
                conn.writePlainJson(
                    linkedMapOf("t" to "AUTH_VERIFY", "mac" to SyncCrypto.macProof(key, clientLabel)),
                )

                val sessionKey = SyncCrypto.deriveSessionKey(key, nonceC, nonceS)
                conn.enableEncryption(SyncCrypto.FrameCipher(sessionKey, isClient = true))

                if (remoteName != peer.deviceName) peerStore.updatePeerName(peerId, remoteName)
                peerStore.updatePeerEndpoint(peerId, host, port)

                // 1. 拉取服务端增量（支持分页）
                var remoteSeq = peer.lastRemoteSeq
                var needFromClientSince = 0L
                var appliedStats = SyncApplyStats()
                while (true) {
                    conn.writeEncryptedJson(linkedMapOf("t" to "SYNC_PULL", "since_seq" to remoteSeq))
                    val resp = conn.readEncryptedJson()
                    if (resp.jStr("t") != "SYNC_DELTA") {
                        return@withContext SyncOutcome.Failed("同步响应异常")
                    }
                    val delta = SyncDeltaPayload.fromMap(resp.jObjOrNull("delta") ?: emptyMap())
                    val hasMore = resp.jBool("has_more", false)
                    needFromClientSince = resp.jLong("need_from_client_since", needFromClientSince)

                    appliedStats += syncStore.applyDelta(delta)
                    if (delta.currentSeq > remoteSeq) {
                        remoteSeq = delta.currentSeq
                        peerStore.updatePeerSyncProgress(peerId, remoteSeq, System.currentTimeMillis())
                    }
                    if (!hasMore) break
                }

                // 2. 推送本机增量给服务端（支持分页）
                var pushSince = needFromClientSince
                while (true) {
                    val delta = syncStore.buildDelta(pushSince, PAGE_LIMIT)
                    val hasMore = delta.records.size >= PAGE_LIMIT
                    conn.writeEncryptedJson(
                        linkedMapOf(
                            "t" to "SYNC_PUSH",
                            "delta" to delta.toMap(),
                            "has_more" to hasMore,
                        ),
                    )
                    val ack = conn.readEncryptedJson()
                    if (ack.jStr("t") != "SYNC_PUSH_ACK") {
                        return@withContext SyncOutcome.Failed("同步推送确认失败")
                    }
                    if (delta.currentSeq > pushSince) pushSince = delta.currentSeq
                    if (!hasMore) break
                }

                // 3. 双向补齐缺失原图
                val received = requestAndReceivePhotos(conn)
                val sent = serveRequestedPhotos(conn)

                conn.writeEncryptedJson(linkedMapOf("t" to "SYNC_DONE"))
                peerStore.updatePeerSyncProgress(peerId, remoteSeq, System.currentTimeMillis())

                val outcome = SyncOutcome.Success(
                    peerId = peerId,
                    peerName = remoteName,
                    applied = appliedStats,
                    photosReceived = received,
                    photosSent = sent,
                )
                onSyncCompleted?.invoke(outcome)
                outcome
            }
        } catch (_: SocketTimeoutException) {
            SyncOutcome.Failed("同步超时")
        } catch (t: Throwable) {
            SyncOutcome.Failed(t.message?.takeIf { it.isNotBlank() } ?: "同步失败", t)
        } finally {
            activePeers.remove(peerId)
        }
    }

    // ---------- 服务端处理 ----------

    private suspend fun handleIncoming(socket: Socket) {
        socket.tcpNoDelay = true
        socket.soTimeout = NORMAL_SO_TIMEOUT_MS
        val conn = FrameConn(socket)
        val first = runCatching { conn.readPlainJson() }.getOrNull() ?: return
        when (first.jStr("t")) {
            "PAIR_HELLO" -> handlePairing(socket, conn, first)
            "AUTH_HELLO" -> handleAuthSync(socket, conn, first)
        }
    }

    private suspend fun handlePairing(
        socket: Socket,
        conn: FrameConn,
        hello: Map<String, Any?>,
    ) {
        if (!pairingWindowOpen()) {
            runCatching { conn.writePlainJson(linkedMapOf("t" to "PAIR_REJECT", "reason" to "pairing_closed")) }
            return
        }
        val remoteProto = hello.jInt("proto", -1)
        if (remoteProto != SYNC_PROTOCOL_VERSION) {
            runCatching {
                conn.writePlainJson(
                    linkedMapOf("t" to "PAIR_REJECT", "reason" to "proto_mismatch", "proto" to SYNC_PROTOCOL_VERSION),
                )
            }
            return
        }
        if (!tryAcquirePairing()) {
            runCatching { conn.writePlainJson(linkedMapOf("t" to "PAIR_REJECT", "reason" to "busy")) }
            return
        }
        try {
            val me = deviceInfo()
            val peerId = hello.jStr("id")
            if (peerId == me.id) {
                runCatching { conn.writePlainJson(linkedMapOf("t" to "PAIR_REJECT", "reason" to "self")) }
                return
            }
            val peerName = hello.jStr("name").trim().take(DeviceIdentity.MAX_NAME_LENGTH).ifBlank { "家人手机" }
            val peerPubB64 = hello.jStr("pub")
            val peerPubBytes = SyncCrypto.fromBase64(peerPubB64)
            val peerPub = SyncCrypto.decodePublicKey(peerPubB64)
            val nonceA = SyncCrypto.fromBase64(hello.jStr("nonce"))

            val keyPair = SyncCrypto.generateEcKeyPair()
            val nonceB = SyncCrypto.randomNonce()

            conn.writePlainJson(
                linkedMapOf(
                    "t" to "PAIR_HELLO_ACK",
                    "proto" to SYNC_PROTOCOL_VERSION,
                    "id" to me.id,
                    "name" to me.name,
                    "pub" to SyncCrypto.encodePublicKey(keyPair.public),
                    "nonce" to SyncCrypto.toBase64(nonceB),
                ),
            )

            val ecdhSecret = SyncCrypto.ecdhSharedSecret(keyPair.private, peerPub)
            val candidateKey = SyncCrypto.derivePairingKey(ecdhSecret, nonceA, nonceB)
            val sasCode = SyncCrypto.deriveSasCode(peerPubBytes, keyPair.public.encoded, nonceA, nonceB)

            socket.soTimeout = PAIRING_CONFIRM_TIMEOUT_MS
            val approved = pairingApproval.confirmPairing(peerId, peerName, sasCode)
            if (!approved) {
                runCatching { conn.writePlainJson(linkedMapOf("t" to "PAIR_CANCEL")) }
                return
            }

            val confirmMacB = SyncCrypto.macProof(candidateKey, "CONFIRM|${me.id}|$peerId")
            conn.writePlainJson(linkedMapOf("t" to "PAIR_CONFIRM", "mac" to confirmMacB))

            val peerConfirm = conn.readPlainJson()
            if (peerConfirm.jStr("t") != "PAIR_CONFIRM") return
            val macA = peerConfirm.jStr("mac")
            if (!SyncCrypto.verifyMacProof(candidateKey, "CONFIRM|$peerId|${me.id}", macA)) return

            val remoteIp = socket.inetAddress?.hostAddress
            val remotePort = hello.jIntOrNull("port")?.takeIf { it in 1..65535 } ?: SyncPeerEntity.DEFAULT_PORT
            val peer = SyncPeerEntity(
                deviceId = peerId,
                deviceName = peerName,
                sharedSecretB64 = SyncCrypto.toBase64(candidateKey),
                lastIp = remoteIp,
                lastPort = remotePort,
                lastRemoteSeq = 0L,
                lastSyncedAt = 0L,
                pairedAt = System.currentTimeMillis(),
            )
            peerStore.upsertPeer(peer)
            onPaired?.invoke(peer)
        } catch (_: Throwable) {
            // 局域网中断或超时静默清理，等待重新发起
        } finally {
            releasePairing()
        }
    }

    private suspend fun handleAuthSync(
        socket: Socket,
        conn: FrameConn,
        hello: Map<String, Any?>,
    ) {
        val remoteProto = hello.jInt("proto", -1)
        if (remoteProto != SYNC_PROTOCOL_VERSION) {
            val reason = if (remoteProto > SYNC_PROTOCOL_VERSION) "proto_too_new" else "proto_too_old"
            runCatching {
                conn.writePlainJson(
                    linkedMapOf("t" to "AUTH_REJECT", "reason" to reason, "proto" to SYNC_PROTOCOL_VERSION),
                )
            }
            return
        }
        val peerId = runCatching { hello.jStr("id") }.getOrNull() ?: return
        val me = deviceInfo()
        if (peerId == me.id) return

        val peer = peerStore.getPeer(peerId)
        if (peer == null) {
            runCatching { conn.writePlainJson(linkedMapOf("t" to "AUTH_REJECT", "reason" to "unpaired")) }
            return
        }
        if (!activePeers.add(peerId)) {
            runCatching { conn.writePlainJson(linkedMapOf("t" to "AUTH_REJECT", "reason" to "busy")) }
            return
        }
        try {
            val key = SyncCrypto.fromBase64(peer.sharedSecretB64)
            val nonceC = SyncCrypto.fromBase64(hello.jStr("nonce"))
            val remoteName = hello.jStr("name").trim().take(DeviceIdentity.MAX_NAME_LENGTH)
                .ifBlank { peer.deviceName }
            val remotePort = hello.jIntOrNull("port")?.takeIf { it in 1..65535 } ?: peer.lastPort
            val nonceS = SyncCrypto.randomNonce()
            val serverLabel = "S|${SyncCrypto.toBase64(nonceC)}|${SyncCrypto.toBase64(nonceS)}|${me.id}"

            conn.writePlainJson(
                linkedMapOf(
                    "t" to "AUTH_CHALLENGE",
                    "proto" to SYNC_PROTOCOL_VERSION,
                    "id" to me.id,
                    "name" to me.name,
                    "nonce" to SyncCrypto.toBase64(nonceS),
                    "mac" to SyncCrypto.macProof(key, serverLabel),
                ),
            )

            val verify = conn.readPlainJson()
            if (verify.jStr("t") != "AUTH_VERIFY") return
            val clientLabel = "C|${SyncCrypto.toBase64(nonceC)}|${SyncCrypto.toBase64(nonceS)}|$peerId"
            if (!SyncCrypto.verifyMacProof(key, clientLabel, verify.jStr("mac"))) return

            val sessionKey = SyncCrypto.deriveSessionKey(key, nonceC, nonceS)
            conn.enableEncryption(SyncCrypto.FrameCipher(sessionKey, isClient = false))

            if (remoteName != peer.deviceName) peerStore.updatePeerName(peerId, remoteName)
            socket.inetAddress?.hostAddress?.let { ip ->
                peerStore.updatePeerEndpoint(peerId, ip, remotePort)
            }

            var appliedStats = SyncApplyStats()
            var remoteSeq = peer.lastRemoteSeq
            var photosSent = 0
            var photosReceived = 0
            var photoTurnDone = false

            while (true) {
                val msg = conn.readEncryptedJson()
                when (msg.jStr("t")) {
                    "SYNC_PULL" -> {
                        val sinceSeq = msg.jLong("since_seq", 0L)
                        val delta = syncStore.buildDelta(sinceSeq, PAGE_LIMIT)
                        val hasMore = delta.records.size >= PAGE_LIMIT
                        conn.writeEncryptedJson(
                            linkedMapOf(
                                "t" to "SYNC_DELTA",
                                "delta" to delta.toMap(),
                                "has_more" to hasMore,
                                "need_from_client_since" to remoteSeq,
                            ),
                        )
                    }

                    "SYNC_PUSH" -> {
                        val delta = SyncDeltaPayload.fromMap(msg.jObjOrNull("delta") ?: emptyMap())
                        val stats = syncStore.applyDelta(delta)
                        appliedStats += stats
                        if (delta.currentSeq > remoteSeq) {
                            remoteSeq = delta.currentSeq
                            peerStore.updatePeerSyncProgress(peerId, remoteSeq, System.currentTimeMillis())
                        }
                        conn.writeEncryptedJson(
                            linkedMapOf("t" to "SYNC_PUSH_ACK", "applied" to stats.totalChanges),
                        )
                    }

                    "PHOTO_NEED" -> {
                        // 第一轮客户端发来需求：服务端回传；随后服务端发起自己的需求
                        val files = msg.jList("files").mapNotNull { it as? String }
                        photosSent += sendRequestedPhotos(conn, files)
                        if (!photoTurnDone) {
                            photoTurnDone = true
                            photosReceived += requestAndReceivePhotos(conn)
                        }
                    }

                    "SYNC_DONE" -> {
                        peerStore.updatePeerSyncProgress(peerId, remoteSeq, System.currentTimeMillis())
                        onSyncCompleted?.invoke(
                            SyncOutcome.Success(
                                peerId = peerId,
                                peerName = remoteName,
                                applied = appliedStats,
                                photosReceived = photosReceived,
                                photosSent = photosSent,
                            ),
                        )
                        return
                    }

                    else -> return
                }
            }
        } catch (_: Throwable) {
            // 对端断开或校验失败，静默释放
        } finally {
            activePeers.remove(peerId)
        }
    }

    // ---------- 照片传输 ----------

    private suspend fun requestAndReceivePhotos(conn: FrameConn): Int {
        val needed = syncStore.missingPhotoNames()
        conn.writeEncryptedJson(linkedMapOf("t" to "PHOTO_NEED", "files" to needed))
        if (needed.isEmpty()) return 0
        stagingDir.mkdirs()
        var received = 0
        for (expected in needed) {
            val meta = conn.readEncryptedJson()
            when (meta.jStr("t")) {
                "PHOTO_SKIP" -> continue
                "PHOTO_META" -> {
                    val fileName = meta.jStr("file")
                    val size = meta.jLong("size", -1L)
                    val expectedSha = meta.jStrOrNull("sha256").orEmpty()
                    if (!SyncPhotoFiles.isValidName(fileName) || fileName != expected ||
                        size < 0L || size > MAX_PHOTO_BYTES || expectedSha.length != 64
                    ) {
                        throw IOException("照片元数据非法：$fileName")
                    }
                    val temp = File(stagingDir, "$fileName.tmp")
                    var remaining = size
                    temp.outputStream().buffered().use { out ->
                        while (remaining > 0L) {
                            val chunk = conn.readEncryptedBinary()
                            if (chunk.size.toLong() > remaining) {
                                throw IOException("照片分片越界：$fileName")
                            }
                            out.write(chunk)
                            remaining -= chunk.size
                        }
                    }
                    val actualSha = SyncPhotoFiles.sha256Hex(temp)
                    if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                        temp.delete()
                        continue
                    }
                    if (SyncPhotoFiles.commitTempFile(temp, photoDir, fileName)) {
                        received++
                    }
                }
                else -> throw IOException("意外的照片响应类型")
            }
        }
        return received
    }

    private fun serveRequestedPhotos(conn: FrameConn): Int {
        val req = conn.readEncryptedJson()
        if (req.jStr("t") != "PHOTO_NEED") throw IOException("缺少 PHOTO_NEED")
        val files = req.jList("files").mapNotNull { it as? String }
        return sendRequestedPhotos(conn, files)
    }

    private fun sendRequestedPhotos(conn: FrameConn, files: List<String>): Int {
        var sent = 0
        val buf = ByteArray(PHOTO_CHUNK_BYTES)
        for (name in files) {
            val file = if (SyncPhotoFiles.isValidName(name)) File(photoDir, name) else null
            if (file == null || !file.isFile || file.length() > MAX_PHOTO_BYTES) {
                conn.writeEncryptedJson(linkedMapOf("t" to "PHOTO_SKIP", "file" to name))
                continue
            }
            val sha = SyncPhotoFiles.sha256Hex(file)
            conn.writeEncryptedJson(
                linkedMapOf(
                    "t" to "PHOTO_META",
                    "file" to name,
                    "size" to file.length(),
                    "sha256" to sha,
                ),
            )
            file.inputStream().buffered().use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    conn.writeEncryptedBinary(if (n == buf.size) buf else buf.copyOf(n))
                }
            }
            sent++
        }
        return sent
    }

    private fun tryAcquirePairing(): Boolean = synchronized(pairingLock) {
        if (pairingInProgress) return false
        pairingInProgress = true
        true
    }

    private fun releasePairing() = synchronized(pairingLock) {
        pairingInProgress = false
    }

    // ---------- 帧 IO ----------

    private class FrameConn(socket: Socket) {
        private val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
        private val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
        private var cipher: SyncCrypto.FrameCipher? = null

        fun enableEncryption(frameCipher: SyncCrypto.FrameCipher) {
            cipher = frameCipher
        }

        fun writePlainJson(obj: Map<String, Any?>) {
            writeFrame(SimpleJson.encode(obj).toByteArray(Charsets.UTF_8))
        }

        fun readPlainJson(): Map<String, Any?> {
            val raw = readFrame()
            return SimpleJson.decodeObject(raw.toString(Charsets.UTF_8))
        }

        fun writeEncryptedJson(obj: Map<String, Any?>) {
            val jsonBytes = SimpleJson.encode(obj).toByteArray(Charsets.UTF_8)
            val payload = ByteArray(1 + jsonBytes.size)
            payload[0] = TAG_JSON
            System.arraycopy(jsonBytes, 0, payload, 1, jsonBytes.size)
            writeFrame(requireNotNull(cipher).encrypt(payload))
        }

        fun readEncryptedJson(): Map<String, Any?> {
            val plain = requireNotNull(cipher).decrypt(readFrame())
            if (plain.isEmpty() || plain[0] != TAG_JSON) {
                throw IOException("加密帧类型错误")
            }
            return SimpleJson.decodeObject(String(plain, 1, plain.size - 1, Charsets.UTF_8))
        }

        fun writeEncryptedBinary(chunk: ByteArray) {
            val payload = ByteArray(1 + chunk.size)
            payload[0] = TAG_BINARY
            System.arraycopy(chunk, 0, payload, 1, chunk.size)
            writeFrame(requireNotNull(cipher).encrypt(payload))
        }

        fun readEncryptedBinary(): ByteArray {
            val plain = requireNotNull(cipher).decrypt(readFrame())
            if (plain.isEmpty() || plain[0] != TAG_BINARY) {
                throw IOException("加密二进制帧类型错误")
            }
            return plain.copyOfRange(1, plain.size)
        }

        private fun writeFrame(bytes: ByteArray) {
            if (bytes.size > MAX_FRAME_BYTES) throw IOException("帧超出上限：${bytes.size}")
            output.writeInt(bytes.size)
            output.write(bytes)
            output.flush()
        }

        private fun readFrame(): ByteArray {
            val len = input.readInt()
            if (len <= 0 || len > MAX_FRAME_BYTES) throw IOException("非法帧长度：$len")
            return ByteArray(len).also { input.readFully(it) }
        }
    }

    private fun rejectReasonToText(reason: String?): String = when (reason) {
        "pairing_closed" -> "对方未打开「局域网同步」页面"
        "busy" -> "对方正在同步或配对中"
        "proto_mismatch", "proto_too_new", "proto_too_old" -> "对方版本与本机不兼容，请先升级"
        "self" -> "不能与本机配对"
        else -> "对方拒绝了请求"
    }

    private fun protoMismatchText(remoteProto: Int): String =
        if (remoteProto > SYNC_PROTOCOL_VERSION) {
            "对方小福日常版本较新，请先在「我的 → 关于」升级后再配对"
        } else {
            "对方小福日常版本较旧，请先升级对方应用后再配对"
        }

    companion object {
        private const val TAG_JSON: Byte = 0x01
        private const val TAG_BINARY: Byte = 0x02
        private const val MAX_FRAME_BYTES = 16 * 1024 * 1024
        private const val MAX_PHOTO_BYTES = 25L * 1024L * 1024L
        private const val PHOTO_CHUNK_BYTES = 64 * 1024
        private const val PAGE_LIMIT = 500
        private const val CONNECT_TIMEOUT_MS = 2_500
        private const val NORMAL_SO_TIMEOUT_MS = 15_000
        private const val PAIRING_CONFIRM_TIMEOUT_MS = 65_000
    }
}
