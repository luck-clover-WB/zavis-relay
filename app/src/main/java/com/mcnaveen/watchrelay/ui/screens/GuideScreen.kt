// ZAVIS Relay · 2026-12-29 · modified from WatchRelay · AGPL-3.0
package com.mcnaveen.watchrelay.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mcnaveen.watchrelay.ui.components.Gutter
import com.mcnaveen.watchrelay.ui.components.Note
import com.mcnaveen.watchrelay.ui.components.PageTitle
import com.mcnaveen.watchrelay.ui.components.SectionBreak
import com.mcnaveen.watchrelay.ui.components.SectionTitle
import com.mcnaveen.watchrelay.ui.components.TextAction

private val steps = listOf(
    "맥에 페어링된 아이폰을 USB로 연결하고 워치 잠금을 푸세요. 개발자 모드는 기기 연결을 시작한 뒤 나타날 수 있습니다.",
    "Xcode에서 watchos/WatchRelay.xcodeproj를 열고 Signing & Capabilities에서 Personal Team을 고르세요.",
    "실제 Apple Watch를 선택하고 실행한 다음 워치에서 블루투스와 알림을 허용하세요.",
    "갤럭시에서 연결을 켜고 알림 접근을 허용하세요. 워치에 홈 화면의 영문·숫자 8자리를 입력합니다.",
    "테스트를 전송하고 워치 수신을 확인하세요. 음악을 재생한 뒤 워치의 음악 탭을 여세요.",
)

private val answers = listOf(
    "화면을 끄면 알림이 누락돼요" to
        "watchOS가 백그라운드 블루투스 실행을 제한합니다. 워치 앱을 열어 다시 연결하거나 보조 알림을 설정하세요.",
    "연결되지 않아요" to
        "두 기기의 블루투스를 켜고 워치에서 ZAVIS Relay를 연 뒤 갤럭시 홈에서 다시 연결을 누르세요. 연결 코드는 유지됩니다. Wi-Fi는 필요하지 않습니다.",
    "갤럭시 앱을 업데이트하려면?" to
        "설정에서 업데이트 확인 → 다운로드 → 설치를 누르세요. 이전 앱은 지우지 마세요. 워치 업데이트는 맥의 Xcode에서 진행합니다.",
    "일주일 뒤 실행되지 않아요" to
        "무료 Apple 계정은 7일마다 같은 서명과 앱 ID로 Xcode에서 다시 실행해야 합니다.",
    "전화는 어떻게 받나요?" to
        "수신 알림만 표시합니다. 통화는 갤럭시나 이어폰에서 하세요. 전화 앱의 알림이 보이지 않으면 설정에서 전화 상태 감지를 켜세요.",
    "알림이 어디에 저장되나요?" to
        "워치 앱 내 기록은 메모리에만 둡니다. 워치 알림 센터에 남을 수 있으니 필요할 때 기록을 지우세요.",
)

@Composable
fun GuideScreen(onBack: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 32.dp),
    ) {
        TextAction("뒤로", onClick = onBack, modifier = Modifier.padding(start = Gutter - 12.dp, top = 8.dp))
        PageTitle("연결 방법", modifier = Modifier.padding(top = 0.dp))
        steps.forEachIndexed { index, step ->
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = Gutter, vertical = 8.dp)) {
                Text(
                    text = "${index + 1}",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.width(28.dp),
                )
                Text(step, style = MaterialTheme.typography.bodyLarge)
            }
        }
        SectionBreak()
        SectionTitle("도움말")
        answers.forEach { (question, answer) ->
            Column(modifier = Modifier.padding(horizontal = Gutter, vertical = 10.dp)) {
                Text(question, style = MaterialTheme.typography.bodyLarge)
                Note(answer)
            }
        }
    }
}
