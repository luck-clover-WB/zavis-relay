// ZAVIS Relay · 2026-12-29 · modified from WatchRelay · AGPL-3.0
package com.mcnaveen.watchrelay.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.mcnaveen.watchrelay.AppContainer
import com.mcnaveen.watchrelay.data.AppSettings
import com.mcnaveen.watchrelay.delivery.AlertPolicy
import com.mcnaveen.watchrelay.delivery.BackupRelay
import com.mcnaveen.watchrelay.ui.*
import com.mcnaveen.watchrelay.ui.components.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(container: AppContainer, settings: AppSettings, onOpenGuide: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = container.settingsRepository
    var backupStatus by remember { mutableStateOf("") }
    var showTopic by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var permissionCheck by remember { mutableIntStateOf(0) }
    val allowed = rememberResumeState(permissionCheck) {
        it.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted -> permissionCheck++
        prefs.update { it.copy(callState = granted) }
    }
    LaunchedEffect(allowed) {
        if (!allowed) prefs.update { it.copy(callState = false) }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp)) {
        PageTitle("설정")
        ToggleRow("음악 제어", settings.music, { on -> prefs.update { it.copy(music = on) } },
            "워치 음악 화면에서 갤럭시 플레이어를 조작합니다. 알림 접근이 필요합니다.")
        ToggleRow("알림 내용 숨기기", settings.privatePreview, { on -> prefs.update { it.copy(privatePreview = on) } },
            "워치에 발신자와 메시지 본문을 표시하지 않습니다.")
        if (Build.VERSION.SDK_INT >= 31) {
            ToggleRow("전화 상태로도 감지", settings.callState && allowed, { on ->
                if (on && !allowed) permissionLauncher.launch(Manifest.permission.READ_PHONE_STATE)
                else prefs.update { it.copy(callState = on) }
            }, "전화 알림이 빠질 때만 켜세요. 앱 선택과 별개로 벨이 울리면 알려 줍니다. 전화번호와 통화 기록은 조회하지 않습니다.")
        }
        ToggleRow("앱 이름을 제목으로", settings.includeAppName,
            { on -> prefs.update { it.copy(includeAppName = on) } }, "보낸 사람은 알림 내용에 표시합니다.")
        ToggleRow("진행 중인 알림", settings.forwardOngoing,
            { on -> prefs.update { it.copy(forwardOngoing = on) } }, "내비게이션 등 지속되는 알림도 전달합니다.")
        SectionBreak()
        UpdateSection(container.updates)
        SectionBreak()
        SectionTitle("보조 알림 · 선택")
        ToggleRow("아이폰으로 보완하기", settings.relayEnabled, { on ->
            backupStatus = ""
            showTopic = on
            prefs.update { it.copy(relayEnabled = on, relayTopic = if (on) AlertPolicy.topic() else "") }
        }, "워치가 응답하지 않을 때만 공개 ntfy.sh 서버에 알림 종류와 임의 채널명을 보냅니다. 메시지·번호·곡명은 보내지 않습니다. 서비스에 시각과 IP가 노출되며 늦거나 중복될 수 있습니다.")
        if (settings.relayEnabled) {
            ListRow("아이폰의 ntfy에서 + 로 구독", detail = "채널명은 비밀입니다. 끄고 다시 켜면 바뀝니다.",
                onClick = { showTopic = !showTopic }) { TextAction(if (showTopic) "숨김" else "보기", { showTopic = !showTopic }) }
            if (showTopic) {
                SelectionContainer { Text(settings.relayTopic, modifier = Modifier.padding(horizontal = Gutter)) }
            }
            ListRow("워치에서 ntfy 알림 미러링", detail = "집의 아이폰은 온라인·잠금 상태로 유지하고 외출 시 워치를 갤럭시 핫스팟에 연결하세요.")
            ListRow("보조 경로만 테스트", detail = backupStatus.ifBlank { "서버에 테스트 알림 한 건을 보냅니다." }) {
                if (sending) Note("전송 중") else TextAction("전송", {
                    sending = true
                    scope.launch {
                        backupStatus = withContext(Dispatchers.IO) { BackupRelay.send(settings, "test") }
                        sending = false
                    }
                })
            }
        }
        SectionBreak()
        ListRow("연결 방법과 문제 해결", onClick = onOpenGuide)
        ListRow("ZAVIS Relay · AGPL-3.0", detail = "WatchRelay를 수정한 개인용 버전입니다. 원본 GitHub 보기",
            onClick = { openUrl(context, GITHUB_URL) })
    }
}
