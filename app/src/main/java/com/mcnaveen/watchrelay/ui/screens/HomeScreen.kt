// ZAVIS Relay · 2026-12-29 · modified from WatchRelay · AGPL-3.0
package com.mcnaveen.watchrelay.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mcnaveen.watchrelay.AppContainer
import com.mcnaveen.watchrelay.update.UpdateStatus
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mcnaveen.watchrelay.data.AppSettings
import com.mcnaveen.watchrelay.data.BridgeState
import com.mcnaveen.watchrelay.data.LinkIssue
import com.mcnaveen.watchrelay.data.LogEntry
import com.mcnaveen.watchrelay.data.RelayMessage
import com.mcnaveen.watchrelay.delivery.Pairing
import com.mcnaveen.watchrelay.ui.components.ConfirmDialog
import com.mcnaveen.watchrelay.ui.components.FilledField
import com.mcnaveen.watchrelay.ui.components.Gutter
import com.mcnaveen.watchrelay.ui.components.InkSwitch
import com.mcnaveen.watchrelay.ui.components.LinkFigure
import com.mcnaveen.watchrelay.ui.components.ListRow
import com.mcnaveen.watchrelay.ui.components.Note
import com.mcnaveen.watchrelay.ui.components.PrimaryButton
import com.mcnaveen.watchrelay.ui.components.SectionBreak
import com.mcnaveen.watchrelay.ui.components.SectionTitle
import com.mcnaveen.watchrelay.ui.components.TextAction
import com.mcnaveen.watchrelay.ui.components.alignTextEnd
import com.mcnaveen.watchrelay.ui.copyToClipboard
import com.mcnaveen.watchrelay.ui.openNotificationAccessSettings
import com.mcnaveen.watchrelay.ui.requestIgnoreBatteryOptimizations
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

private const val DefaultTestText = "갤럭시에서 보낸 테스트입니다."

private class Status(
    val title: String,
    val detail: String? = null,
    val actionLabel: String? = null,
    val onAction: () -> Unit = {},
)

@Composable
fun HomeScreen(
    container: AppContainer,
    settings: AppSettings,
    bridgeState: BridgeState,
    entries: List<LogEntry>,
    hasNotificationAccess: Boolean,
    hasBluetoothPermission: Boolean,
    ignoringBattery: Boolean,
    onToggleBridge: (Boolean) -> Unit,
    onGrantBluetooth: () -> Unit,
    onTurnOnBluetooth: () -> Unit,
    onOpenUpdates: () -> Unit,
) {
    val context = LocalContext.current
    val updateState by container.updates.status.collectAsStateWithLifecycle()
    val issue = bridgeState.issue
    val connected = settings.bridgeEnabled && hasBluetoothPermission && bridgeState.watchConnected && issue == null
    val reconnect: () -> Unit = {
        if (bridgeState.running) container.bridgeManager.reconnect() else onToggleBridge(true)
    }
    val holding = if (bridgeState.heldAlerts > 0) " 알림 ${bridgeState.heldAlerts}건을 최대 15초간 보관합니다." else ""

    val status = when {
        !settings.bridgeEnabled -> Status("연결 꺼짐", "오른쪽 스위치를 켜서 연결을 시작하세요.")
        !hasBluetoothPermission -> Status(
            "권한 필요",
            "근처 기기 권한을 허용하세요.",
            "허용",
            onGrantBluetooth,
        )
        bridgeState.running && !bridgeState.bluetoothEnabled ->
            Status("블루투스 꺼짐", actionLabel = "블루투스 켜기", onAction = onTurnOnBluetooth)
        connected -> {
            val confirmed = bridgeState.lastReceiptAt?.let { "마지막 수신 확인 ${formatTime(it)}" } ?: "수신 확인 전"
            Status("워치 연결됨", "${bridgeState.watchName ?: "Apple Watch"} · $confirmed")
        }
        bridgeState.error != null -> Status("연결 확인 필요", bridgeState.error, "다시 연결", reconnect)
        issue != null -> Status(
            issue.title, issue.detail + holding,
            if (issue == LinkIssue.LOST || issue == LinkIssue.SILENT) "다시 연결" else null, reconnect,
        )
        else -> Status("워치 찾는 중", "워치에서 ZAVIS Relay를 열어 주세요." + holding,
            if (bridgeState.running) "다시 연결" else null, reconnect)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 32.dp),
    ) {
        item {
            LinkFigure(
                enabled = settings.bridgeEnabled,
                connected = connected,
                deliveryId = entries.firstOrNull()?.takeIf { it.ok }?.id,
                modifier = Modifier.padding(start = Gutter, end = Gutter, top = 32.dp, bottom = 28.dp),
            )
        }
        item { StatusBlock(status, settings.bridgeEnabled, onToggleBridge, if (connected) reconnect else null) }

        val available = when (val state = updateState) {
            is UpdateStatus.New -> state.release
            is UpdateStatus.Ready -> state.release
            else -> null
        }
        if (available != null) {
            item {
                ListRow("새 버전 ${available.version}", detail = "설정에서 업데이트할 수 있어요.", onClick = onOpenUpdates) {
                    TextAction("보기", onOpenUpdates)
                }
            }
        }
        // Listed only while missing. Once allowed there is nothing to say.
        if (!hasNotificationAccess) {
            item {
                ListRow(
                    title = "알림 접근",
                    detail = "선택한 앱의 알림과 음악 제어에 필요합니다.",
                ) {
                    TextAction("허용", modifier = Modifier.alignTextEnd(), onClick = { openNotificationAccessSettings(context) })
                }
            }
        }
        if (!ignoringBattery) {
            item {
                ListRow(
                    title = "백그라운드 실행",
                    detail = "절전 예외로 두면 연결 유지에 도움이 됩니다.",
                ) {
                    TextAction("허용", modifier = Modifier.alignTextEnd(), onClick = { requestIgnoreBatteryOptimizations(context) })
                }
            }
        }

        item { SectionBreak() }
        item { PairingBlock(container, settings) }
        item { SectionBreak() }
        item {
            Note("전화 · 문자 · 카카오톡을 기본으로 전달합니다. 앱 탭에서 변경하세요. 손목을 내리면 watchOS 제한으로 알림이 늦거나 누락될 수 있습니다.",
                modifier = Modifier.padding(horizontal = Gutter, vertical = 12.dp))
        }
        item { TestField(container) }

        if (entries.isNotEmpty()) {
            item { SectionBreak() }
            item {
                SectionTitle("전송 기록") {
                    TextAction("지우기", onClick = { container.logRepository.clear() })
                }
            }
            items(entries) { LogRow(it) }
        }
    }
}

@Composable
private fun StatusBlock(
    status: Status,
    bridgeEnabled: Boolean,
    onToggleBridge: (Boolean) -> Unit,
    reconnect: (() -> Unit)?,
) {
    Column(modifier = Modifier.padding(horizontal = Gutter)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = status.title,
                style = MaterialTheme.typography.headlineLarge,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            Spacer(Modifier.width(16.dp))
            InkSwitch(
                checked = bridgeEnabled,
                onCheckedChange = onToggleBridge,
                modifier = Modifier.semantics { contentDescription = "워치 연결 켜기 또는 끄기" },
            )
        }
        status.detail?.let { detail ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Note(detail, modifier = Modifier.weight(1f).padding(top = 2.dp))
                if (reconnect != null) TextAction("재연결", reconnect, modifier = Modifier.alignTextEnd())
            }
        }
        status.actionLabel?.let {
            Spacer(Modifier.height(16.dp))
            PrimaryButton(text = it, onClick = status.onAction)
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun PairingBlock(container: AppContainer, settings: AppSettings) {
    val context = LocalContext.current
    var confirming by remember { mutableStateOf(false) }
    val code = Pairing.format(settings.pairingCode)
    var reveal by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier.padding(start = Gutter, end = Gutter - 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Note("연결 코드")
            Text(if (reveal) code else "••••-••••", style = MaterialTheme.typography.titleLarge, maxLines = 1)
        }
        TextAction(if (reveal) "숨김" else "보기", onClick = { reveal = !reveal })
        TextAction("변경", onClick = { confirming = true })
    }

    if (confirming) {
        ConfirmDialog(
            title = "연결 코드를 바꿀까요?",
            text = "새 코드를 워치에 입력할 때까지 연결이 해제됩니다.",
            confirmLabel = "코드 변경",
            onConfirm = {
                container.settingsRepository.update { it.copy(pairingCode = Pairing.generateCode()) }
                container.bridgeManager.refresh()
                reveal = true
                confirming = false
            },
            onDismiss = { confirming = false },
        )
    }
}

/** The outcome is not shown here: it appears in the log below and as motion in the figure above. */
@Composable
private fun TestField(container: AppContainer) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var text by rememberSaveable { mutableStateOf("") }

    fun send() {
        focus.clearFocus()
        val message = RelayMessage(
            id = UUID.randomUUID().toString(),
            app = "ZAVIS Relay",
            title = "ZAVIS Relay",
            text = text.trim().ifBlank { DefaultTestText },
            timestamp = System.currentTimeMillis(),
        )
        scope.launch(Dispatchers.Default) {
            container.bridgeManager.send(message, logFailureOnNoWatch = true)
        }
    }

    Column(modifier = Modifier.padding(horizontal = Gutter)) {
        Text(
            text = "테스트 알림",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier
                .padding(top = 4.dp, bottom = 12.dp)
                .semantics { heading() },
        )
        FilledField(
            value = text,
            onValueChange = { if (it.length <= 300) text = it },
            placeholder = DefaultTestText,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { send() }),
            trailing = { TextAction("전송", onClick = { send() }, modifier = Modifier.padding(end = 4.dp)) },
        )
    }
}

@Composable
private fun LogRow(entry: LogEntry) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Gutter, vertical = 10.dp),
    ) {
        Row {
            Text(
                text = entry.title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(16.dp))
            Note(formatTime(entry.timestamp))
        }
        if (entry.message.isNotBlank()) {
            Text(
                text = entry.message,
                style = MaterialTheme.typography.bodyLarge,
                color = cs.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // Success needs no caption. The text after the dash is advice that the status block already gives.
        if (!entry.ok) {
            Text(
                text = entry.detail.substringBefore(" — "),
                style = MaterialTheme.typography.bodyLarge,
                color = cs.error,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())
private val dateTimeFormatter = DateTimeFormatter.ofPattern("MMM d, HH:mm", Locale.getDefault())

private fun formatTime(timestamp: Long): String {
    val zone = ZoneId.systemDefault()
    val dt = Instant.ofEpochMilli(timestamp).atZone(zone)
    return dt.format(if (dt.toLocalDate() == LocalDate.now(zone)) timeFormatter else dateTimeFormatter)
}
