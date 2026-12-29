// ZAVIS Relay · 2026-12-29 · AGPL-3.0
package com.mcnaveen.watchrelay.ui.screens

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mcnaveen.watchrelay.BuildConfig
import com.mcnaveen.watchrelay.ui.components.*
import com.mcnaveen.watchrelay.ui.openUrl
import com.mcnaveen.watchrelay.ui.rememberResumeState
import com.mcnaveen.watchrelay.update.ReleaseFeed
import com.mcnaveen.watchrelay.update.RelayUpdates
import com.mcnaveen.watchrelay.update.UpdateStatus
import kotlinx.coroutines.launch

@Composable
internal fun UpdateSection(updates: RelayUpdates) {
    val current by updates.status.collectAsStateWithLifecycle()
    val checkOnLaunch by updates.launchCheck.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val canInstall = rememberResumeState { it.packageManager.canRequestPackageInstalls() }
    val scope = rememberCoroutineScope()
    var starting by remember { mutableStateOf(false) }

    SectionTitle("앱 업데이트") {
        TextAction("GitHub", { openUrl(context, ReleaseFeed.WEBSITE) })
    }
    val label = "설치 버전 ${BuildConfig.VERSION_NAME}"
    when (val state = current) {
        UpdateStatus.Idle -> ListRow(label, detail = "GitHub에서 새 버전을 확인합니다.") {
            TextAction("확인", updates::checkLatest)
        }
        UpdateStatus.Checking -> ListRow(label, detail = "최신 버전 확인 중…")
        UpdateStatus.Current -> ListRow(label, detail = "최신 버전을 사용 중입니다.") {
            TextAction("다시 확인", updates::checkLatest)
        }
        is UpdateStatus.New -> {
            val info = state.release
            val size = "%.1f MB".format(info.bytes / 1_000_000.0)
            ListRow("새 버전 ${info.version}", detail = "$label · $size") {
                TextAction("다운로드", updates::download)
            }
        }
        is UpdateStatus.Downloading -> {
            ListRow("업데이트 받는 중", detail = if (state.percent < 100) "${state.percent}%" else "파일과 서명 확인 중…")
            LinearProgressIndicator(progress = { state.percent / 100f }, modifier = Modifier.padding(horizontal = Gutter))
        }
        is UpdateStatus.Ready -> {
            val help = if (canInstall) "서명 확인 완료 · Android에서 업데이트를 승인하세요."
                else "이 출처의 앱 설치를 허용한 다음 돌아와 설치를 누르세요."
            ListRow("새 버전 ${state.release.version}", detail = help) {
                if (canInstall) {
                    TextAction(if (starting) "확인 중" else "설치", {
                        if (!starting) {
                            starting = true
                            scope.launch {
                                try { updates.install(context) } finally { starting = false }
                            }
                        }
                    }, enabled = !starting)
                } else TextAction("권한 설정", { updates.requestPermission(context) })
            }
        }
        is UpdateStatus.Failure -> ListRow(label, detail = state.reason) {
            TextAction("다시 확인", updates::checkLatest)
        }
    }
    ToggleRow("앱을 열 때 확인", checkOnLaunch, updates::setLaunchCheck,
        "하루 한 번 GitHub에 접속해 새 버전만 확인합니다. 다운로드와 설치는 직접 선택합니다.")
    Note("워치 앱은 맥의 Xcode에서 별도로 업데이트합니다.",
        modifier = Modifier.padding(horizontal = Gutter, vertical = 6.dp))
}
