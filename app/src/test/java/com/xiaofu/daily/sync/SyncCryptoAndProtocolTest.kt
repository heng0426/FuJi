package com.xiaofu.daily.sync

import com.xiaofu.daily.data.local.entity.SyncPeerEntity
import com.xiaofu.daily.data.local.model.RecordType
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncCryptoAndProtocolTest {

    private class MemPeerStore : SyncPeerStore {
        private val map = ConcurrentHashMap<String, SyncPeerEntity>()
        override suspend fun getPeer(deviceId: String) = map[deviceId]
        override suspend fun upsertPeer(peer: SyncPeerEntity) { map[peer.deviceId] = peer }
        override suspend fun updatePeerEndpoint(deviceId: String, ip: String?, port: Int) {
            map[deviceId]?.let { map[deviceId] = it.copy(lastIp = ip, lastPort = port) }
        }
        override suspend fun updatePeerName(deviceId: String, name: String) {
            map[deviceId]?.let { map[deviceId] = it.copy(deviceName = name) }
        }
        override suspend fun updatePeerSyncProgress(deviceId: String, remoteSeq: Long, syncedAt: Long) {
            map[deviceId]?.let { map[deviceId] = it.copy(lastRemoteSeq = remoteSeq, lastSyncedAt = syncedAt) }
        }
    }

    @Test
    fun simpleJsonRoundTripsUnicodeAndRejectsMalformed() {
        val obj = linkedMapOf<String, Any?>(
            "str" to "小福 \"你好\"\n换\t行",
            "num" to 1234567890123L,
            "flt" to 1.5,
            "bool" to true,
            "nil" to null,
            "arr" to listOf(1, "二", false),
        )
        val encoded = SimpleJson.encode(obj)
        val decoded = SimpleJson.decodeObject(encoded)
        assertEquals("小福 \"你好\"\n换\t行", decoded.jStr("str"))
        assertEquals(1234567890123L, decoded.jLong("num"))
        assertEquals(1.5, decoded.jDoubleOrNull("flt")!!, 0.0001)
        assertTrue(decoded.jBool("bool"))
        assertEquals(null, decoded["nil"])
        assertEquals(3, decoded.jList("arr").size)

        val bad = runCatching { SimpleJson.decodeObject("{unterminated") }
        assertTrue(bad.isFailure)
        val tooDeep = runCatching { SimpleJson.decodeObject("[".repeat(40) + "]".repeat(40)) }
        assertTrue(tooDeep.isFailure)
    }

    @Test
    fun frameCipherRejectsTamperAndReplay() {
        val key = SyncCrypto.randomNonce(32)
        val client = SyncCrypto.FrameCipher(key, isClient = true)
        val server = SyncCrypto.FrameCipher(key, isClient = false)

        val ct1 = client.encrypt("hello".toByteArray())
        val ct2 = client.encrypt("world".toByteArray())
        assertEquals("hello", server.decrypt(ct1).toString(Charsets.UTF_8))
        // 重放 ct1 必须失败（nonce 计数已递增）
        assertTrue(runCatching { server.decrypt(ct1) }.isFailure)
        // 篡改密文必须失败（GCM tag 校验）
        val tampered = ct2.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() }
        assertTrue(runCatching { server.decrypt(tampered) }.isFailure)
    }

    @Test
    fun fullLoopbackPairingEncryptedSyncAndPhotoTransfer() = runBlocking {
        val tmpRoot = Files.createTempDirectory("fujisync-test").toFile()
        val photosA = File(tmpRoot, "a_photos").apply { mkdirs() }
        val stageA = File(tmpRoot, "a_stage").apply { mkdirs() }
        val photosB = File(tmpRoot, "b_photos").apply { mkdirs() }
        val stageB = File(tmpRoot, "b_stage").apply { mkdirs() }

        // A 持有一张 200KB 照片（跨多个 64KB 分片）
        val photoBytes = ByteArray(200 * 1024) { (it * 31 + 7).toByte() }
        File(photosA, "r_test_photo.jpg").writeBytes(photoBytes)

        val storeA = InMemorySyncStore("dev-a") { File(photosA, it).isFile }
        val storeB = InMemorySyncStore("dev-b") { File(photosB, it).isFile }
        val peersA = MemPeerStore()
        val peersB = MemPeerStore()

        storeA.putLocalRecord(
            SyncRecordPayload(
                syncId = "rec-photo-1",
                type = RecordType.ANOMALY,
                occurredAt = 1_700_000_000_000L,
                note = "呕吐测试",
                createdAt = 1_700_000_000_000L,
                updatedAt = 1_700_000_001_000L,
                sourceDeviceId = "dev-a",
                sourceDeviceName = "爸爸手机",
                updatedByDeviceId = "dev-a",
                anomalyCategory = "呕吐",
                photos = listOf(SyncPhotoRef("r_test_photo.jpg", 0)),
            ),
        )
        storeB.putLocalRecord(
            SyncRecordPayload(
                syncId = "rec-water-b",
                type = RecordType.WATER,
                occurredAt = 1_700_000_002_000L,
                createdAt = 1_700_000_002_000L,
                updatedAt = 1_700_000_002_000L,
                sourceDeviceId = "dev-b",
                sourceDeviceName = "妈妈手机",
                updatedByDeviceId = "dev-b",
                amountMl = 90,
            ),
        )

        val sasA = AtomicReference<String>()
        val sasB = AtomicReference<String>()
        val bPairOpen = AtomicBoolean(false)

        val nodeA = SyncTransport(
            deviceInfo = { DeviceInfo("dev-a", "爸爸手机") },
            syncStore = storeA,
            peerStore = peersA,
            photoDir = photosA,
            stagingDir = stageA,
            pairingWindowOpen = { true },
            pairingApproval = object : PairingApprovalCallback {
                override suspend fun confirmPairing(peerId: String, peerName: String, sasCode: String): Boolean {
                    sasA.set(sasCode)
                    return true
                }
            },
        )
        val nodeB = SyncTransport(
            deviceInfo = { DeviceInfo("dev-b", "妈妈手机") },
            syncStore = storeB,
            peerStore = peersB,
            photoDir = photosB,
            stagingDir = stageB,
            pairingWindowOpen = { bPairOpen.get() },
            pairingApproval = object : PairingApprovalCallback {
                override suspend fun confirmPairing(peerId: String, peerName: String, sasCode: String): Boolean {
                    sasB.set(sasCode)
                    return true
                }
            },
        )

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val portB = nodeB.startServer(scope, preferredPort = 0)

            // 1. 配对窗口关闭时应拒绝
            val closedResult = nodeA.pairWith("127.0.0.1", portB)
            assertTrue(closedResult is PairOutcome.Rejected)

            // 2. 开放配对窗口 → 双方 6 位核对码完全一致
            bPairOpen.set(true)
            val pairJob = async { nodeA.pairWith("127.0.0.1", portB) }
            val pairResult = pairJob.await()
            assertTrue(pairResult is PairOutcome.Paired)
            assertEquals(6, sasA.get().length)
            assertEquals(sasA.get(), sasB.get())
            assertEquals(peersA.getPeer("dev-b")?.sharedSecretB64, peersB.getPeer("dev-a")?.sharedSecretB64)

            // 3. 双向加密同步 + 跨分片照片传输
            val syncResult = nodeA.syncWith("dev-b", "127.0.0.1", portB)
            assertTrue("expected Success, got $syncResult", syncResult is SyncOutcome.Success)
            val ok = syncResult as SyncOutcome.Success
            assertEquals(1, ok.applied.insertedRecords)
            assertEquals(1, ok.photosSent)

            // 验证两边数据与原图字节完全一致
            assertEquals(90, storeA.records["rec-water-b"]?.amountMl)
            assertEquals("呕吐", storeB.records["rec-photo-1"]?.anomalyCategory)
            assertArrayEquals(photoBytes, File(photosB, "r_test_photo.jpg").readBytes())

            // 4. 再次同步应零变更（幂等）
            val second = nodeA.syncWith("dev-b", "127.0.0.1", portB) as SyncOutcome.Success
            assertEquals(0, second.applied.totalChanges)
            assertEquals(0, second.photosSent)
            assertEquals(0, second.photosReceived)

            // 5. 未配对节点发起 AUTH_HELLO 必须被拒
            val rogue = SyncTransport(
                deviceInfo = { DeviceInfo("dev-rogue", "陌生手机") },
                syncStore = InMemorySyncStore("dev-rogue"),
                peerStore = MemPeerStore().apply {
                    upsertPeer(
                        SyncPeerEntity(
                            deviceId = "dev-b",
                            deviceName = "妈妈手机",
                            sharedSecretB64 = SyncCrypto.toBase64(SyncCrypto.randomNonce(32)),
                            pairedAt = 0L,
                        ),
                    )
                },
                photoDir = File(tmpRoot, "r_photos").apply { mkdirs() },
                stagingDir = File(tmpRoot, "r_stage").apply { mkdirs() },
                pairingWindowOpen = { false },
                pairingApproval = object : PairingApprovalCallback {
                    override suspend fun confirmPairing(peerId: String, peerName: String, sasCode: String) = false
                },
            )
            val rogueOut = rogue.syncWith("dev-b", "127.0.0.1", portB)
            assertTrue(rogueOut is SyncOutcome.Unpaired)
        } finally {
            nodeA.stopServer()
            nodeB.stopServer()
            scope.cancel()
            tmpRoot.deleteRecursively()
        }
    }
}
