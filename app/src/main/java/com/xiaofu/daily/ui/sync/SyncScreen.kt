package com.xiaofu.daily.ui.sync

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xiaofu.daily.AppContainer
import com.xiaofu.daily.R
import com.xiaofu.daily.sync.DeviceIdentity
import com.xiaofu.daily.sync.DiscoveredPeer
import com.xiaofu.daily.sync.PendingPairing
import com.xiaofu.daily.sync.SyncPeerUi
import com.xiaofu.daily.ui.components.CardSurface
import com.xiaofu.daily.ui.components.RoundIconButton
import com.xiaofu.daily.ui.components.TextFieldBox
import com.xiaofu.daily.ui.components.bottomBarAwarePadding
import com.xiaofu.daily.ui.format.Fmt

/**
 * 局域网多机同步管理页：
 * - 打开此页期间开放新设备被发现与 6 位码配对窗口，离开即关闭；
 * - 展示本机昵称/局域网地址/自动同步开关、已配对设备与附近可配对设备；
 * - 支持手动输入 IP:端口兜底连接（绕过屏蔽组播/广播的路由器）。
 */
@Composable
fun SyncScreen(
    onBack: () -> Unit,
    onMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onBack)
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val sync = AppContainer.sync

    DisposableEffect(Unit) {
        sync.setPairingWindowOpen(true)
        onDispose { sync.setPairingWindowOpen(false) }
    }

    val deviceInfo by sync.deviceInfo.collectAsState()
    val isOnWifi by sync.isOnWifi.collectAsState()
    val localIp by sync.localIp.collectAsState()
    val localPort by sync.localPort.collectAsState()
    val autoSync by sync.autoSyncEnabled.collectAsState()
    val peers by sync.peerItems.collectAsState(initial = emptyList())
    val nearby by sync.nearbyUnpaired.collectAsState(initial = emptyList())
    val pendingPairing by sync.pendingPairing.collectAsState()
    val pairingBusy by sync.pairingBusy.collectAsState()

    var showRename by remember { mutableStateOf(false) }
    var showManual by remember { mutableStateOf(false) }
    var unpairTarget by remember { mutableStateOf<SyncPeerUi?>(null) }

    val addressText = if (isOnWifi && !localIp.isNullOrBlank()) "$localIp:$localPort" else null

    Column(
        modifier
            .fillMaxSize()
            .background(cs.background)
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundIconButton(R.drawable.ic_ms_arrow_back, onBack, contentDescription = "返回")
            Text(
                "局域网同步",
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = cs.onBackground,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp),
            )
            RoundIconButton(
                iconRes = R.drawable.ic_ms_sync,
                onClick = {
                    sync.rescan()
                    onMessage("正在重新扫描局域网设备")
                },
                contentDescription = "重新扫描",
            )
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = 6.dp,
                bottom = bottomBarAwarePadding(extra = 28.dp),
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 1. 本机信息与开关
            item(key = "self") {
                CardSurface(contentPadding = 0.dp) {
                    Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(cs.primaryContainer),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painterResource(R.drawable.ic_ms_devices),
                                    contentDescription = null,
                                    modifier = Modifier.size(19.dp),
                                    tint = cs.onPrimaryContainer,
                                )
                            }
                            Column(
                                Modifier
                                    .weight(1f)
                                    .padding(start = 12.dp),
                            ) {
                                Text(
                                    deviceInfo.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = cs.onSurface,
                                )
                                Text(
                                    text = addressText ?: "请连接与家人相同的 Wi-Fi",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (addressText != null) cs.onSurfaceVariant else cs.error,
                                    modifier = Modifier
                                        .padding(top = 2.dp)
                                        .then(
                                            if (addressText != null) {
                                                Modifier.clickable {
                                                    copyText(context, addressText)
                                                    onMessage("已复制地址 $addressText")
                                                }
                                            } else {
                                                Modifier
                                            },
                                        ),
                                )
                            }
                            Text(
                                "改名",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = cs.primary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .border(1.dp, cs.outline, RoundedCornerShape(999.dp))
                                    .clickable { showRename = true }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp)
                                .height(1.dp)
                                .background(cs.outline),
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "打开应用时自动同步",
                                style = MaterialTheme.typography.bodyLarge,
                                color = cs.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            Switch(
                                checked = autoSync,
                                onCheckedChange = { sync.setAutoSyncEnabled(it) },
                                colors = SwitchDefaults.colors(
                                    checkedTrackColor = cs.primary,
                                    checkedThumbColor = Color.White,
                                ),
                            )
                        }
                    }
                }
            }

            // 2. 已配对设备
            if (peers.isNotEmpty()) {
                item(key = "paired_header") {
                    SectionTitle("已配对设备")
                }
                item(key = "paired_list") {
                    CardSurface(contentPadding = 0.dp) {
                        Column(Modifier.padding(horizontal = 18.dp, vertical = 4.dp)) {
                            peers.forEachIndexed { idx, item ->
                                PairedPeerRow(
                                    item = item,
                                    last = idx == peers.lastIndex,
                                    onSync = { sync.syncPeer(item.entity.deviceId, userInitiated = true) },
                                    onUnpair = { unpairTarget = item },
                                )
                            }
                        }
                    }
                }
            }

            // 3. 附近设备（可配对）
            item(key = "nearby_header") {
                SectionTitle("附近设备")
            }
            item(key = "nearby_card") {
                CardSurface(contentPadding = 0.dp) {
                    Column(Modifier.padding(horizontal = 18.dp, vertical = 6.dp)) {
                        if (nearby.isEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Text(
                                    if (isOnWifi) "在另一台手机打开此页面即可发现" else "连接 Wi-Fi 后自动搜索",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = cs.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        } else {
                            nearby.forEachIndexed { idx, peer ->
                                NearbyPeerRow(
                                    peer = peer,
                                    busy = pairingBusy,
                                    last = idx == nearby.lastIndex,
                                    onClick = { sync.pairWithPeer(peer) },
                                )
                            }
                        }
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(cs.outline),
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { showManual = true }
                                .padding(vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                "手动输入地址连接",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Medium,
                                color = cs.primary,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showRename) {
        RenameDeviceDialog(
            initial = deviceInfo.name,
            onDismiss = { showRename = false },
            onSave = {
                sync.renameDevice(it)
                showRename = false
            },
        )
    }

    if (showManual) {
        ManualConnectDialog(
            onDismiss = { showManual = false },
            onConnect = { addr ->
                showManual = false
                sync.connectManual(addr)
            },
        )
    }

    unpairTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { unpairTarget = null },
            containerColor = cs.surface,
            shape = RoundedCornerShape(22.dp),
            title = {
                Text("解除配对", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
            },
            text = {
                Text(
                    "解除与「${target.entity.deviceName}」的配对后，将不再与其自动同步；已同步的历史记录会保留在本机。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    sync.unpair(target.entity.deviceId)
                    unpairTarget = null
                }) { Text("解除", color = cs.error, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = {
                TextButton(onClick = { unpairTarget = null }) { Text("取消", color = cs.onSurfaceVariant) }
            },
        )
    }

    pendingPairing?.let { req ->
        SasConfirmDialog(
            request = req,
            onCancel = { sync.respondPairing(false) },
            onConfirm = { sync.respondPairing(true) },
        )
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 6.dp, top = 4.dp),
    )
}

@Composable
private fun PairedPeerRow(
    item: SyncPeerUi,
    last: Boolean,
    onSync: () -> Unit,
    onUnpair: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val dotColor = if (item.online) Color(0xFF3A9D5D) else cs.onSurfaceVariant.copy(alpha = 0.35f)
    val subText = buildString {
        append(if (item.online) "在线" else "离线")
        if (item.entity.lastSyncedAt > 0L) {
            append(" · 上次 ${Fmt.shortDateTime(item.entity.lastSyncedAt)}")
        } else {
            append(" · 尚未同步")
        }
    }
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Column(
                Modifier
                    .weight(1f)
                    .padding(start = 10.dp),
            ) {
                Text(
                    item.entity.deviceName,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = cs.onSurface,
                )
                Text(
                    subText,
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (item.syncing) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .padding(horizontal = 12.dp)
                        .size(16.dp),
                    strokeWidth = 2.dp,
                    color = cs.primary,
                )
            } else {
                Text(
                    "同步",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = cs.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .border(1.dp, cs.outline, RoundedCornerShape(999.dp))
                        .clickable(onClick = onSync)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
            Spacer(Modifier.width(4.dp))
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onUnpair),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.ic_ms_delete),
                    contentDescription = "解除配对",
                    modifier = Modifier.size(17.dp),
                    tint = cs.onSurfaceVariant.copy(alpha = 0.7f),
                )
            }
        }
        if (!last) Box(Modifier.fillMaxWidth().height(1.dp).background(cs.outline))
    }
}

@Composable
private fun NearbyPeerRow(
    peer: DiscoveredPeer,
    busy: Boolean,
    last: Boolean,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(enabled = !busy, onClick = onClick)
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(cs.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.ic_ms_devices),
                    contentDescription = null,
                    modifier = Modifier.size(17.dp),
                    tint = cs.onSurfaceVariant,
                )
            }
            Column(
                Modifier
                    .weight(1f)
                    .padding(start = 12.dp),
            ) {
                Text(peer.deviceName, style = MaterialTheme.typography.bodyLarge, color = cs.onSurface)
                Text(
                    "${peer.ip}:${peer.port}",
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
            Text(
                "配对",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = if (busy) cs.onSurfaceVariant else cs.primary,
            )
        }
        if (!last) Box(Modifier.fillMaxWidth().height(1.dp).background(cs.outline))
    }
}

@Composable
private fun RenameDeviceDialog(
    initial: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = cs.surface,
        shape = RoundedCornerShape(22.dp),
        title = {
            Text("修改本机名称", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
        },
        text = {
            TextFieldBox(
                value = text,
                onValueChange = { text = it.take(DeviceIdentity.MAX_NAME_LENGTH) },
                placeholder = "例如：妈妈的手机",
            )
        },
        confirmButton = {
            TextButton(onClick = { onSave(text) }, enabled = text.isNotBlank()) {
                Text("保存", color = if (text.isNotBlank()) cs.primary else cs.onSurfaceVariant)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", color = cs.onSurfaceVariant) }
        },
    )
}

@Composable
private fun ManualConnectDialog(
    onDismiss: () -> Unit,
    onConnect: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var address by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = cs.surface,
        shape = RoundedCornerShape(22.dp),
        title = {
            Text("手动输入地址", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
        },
        text = {
            TextFieldBox(
                value = address,
                onValueChange = { address = it.take(32) },
                placeholder = "192.168.1.10:45679",
                keyboardType = KeyboardType.Uri,
            )
        },
        confirmButton = {
            TextButton(onClick = { onConnect(address) }, enabled = address.isNotBlank()) {
                Text("连接", color = if (address.isNotBlank()) cs.primary else cs.onSurfaceVariant)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", color = cs.onSurfaceVariant) }
        },
    )
}

@Composable
private fun SasConfirmDialog(
    request: PendingPairing,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val formatted = if (request.sasCode.length == 6) {
        "${request.sasCode.substring(0, 3)} ${request.sasCode.substring(3, 6)}"
    } else {
        request.sasCode
    }
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = cs.surface,
        shape = RoundedCornerShape(22.dp),
        title = {
            Text("核对配对码", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    "确认两台手机显示的 6 位数字一致",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Text(
                    request.peerName,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = cs.onSurface,
                    modifier = Modifier.padding(top = 12.dp),
                )
                Text(
                    formatted,
                    fontSize = 32.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    letterSpacing = 2.sp,
                    color = cs.primary,
                    modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("确认配对", color = cs.primary, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text("取消", color = cs.onSurfaceVariant)
            }
        },
    )
}

private fun copyText(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText("局域网同步地址", text))
}
