# ZAVIS Relay · Apple Watch 자동 서명 갱신

이미 갤럭시와 연결된 **ZAVIS Relay 워치 앱 1.1(빌드 1)** 전용 맥 도구입니다. 갤럭시 1.1.0과 1.2.0에 포함된 워치 소스가 같습니다. 실제 맥과 워치에서 결과를 확인할 수 있도록 먼저 별도 사전 릴리스로 제공합니다.

**[맥에서 갱신 도구 받기](https://github.com/luck-clover-WB/zavis-relay/releases/download/watch-renew-v1.0.0/ZAVIS-Watch-Renew.pyz)** · [릴리스와 SHA-256](https://github.com/luck-clover-WB/zavis-relay/releases/tag/watch-renew-v1.0.0)

## 처음 한 번

1. 처음 워치에 설치할 때 사용한 맥 계정으로 로그인합니다. Xcode에서 본인 Apple 계정이 로그인 상태인지 확인하세요. 아이폰과 워치를 가까이 두고 워치를 손목에 차고 잠금을 풀어 주세요. **Device Hub**에서 워치가 보이는지 확인합니다. 기기가 안 보이면 페어링된 아이폰을 맥에 데이터 케이블로 연결해 보세요.
2. 맥에서 위 링크의 **ZAVIS-Watch-Renew.pyz**를 다운로드 폴더에 저장하세요. 압축을 풀 필요가 없습니다. 같은 이름의 파일이 이미 있으면 방금 받은 파일명을 확인하세요.
3. **⌘ + 스페이스**를 누르고 **터미널**을 찾아 엽니다. 다음 한 줄을 붙여 넣고 Enter를 누릅니다.

```sh
/usr/bin/python3 -I "$HOME/Downloads/ZAVIS-Watch-Renew.pyz"
```

4. 도구가 이전에 빌드한 프로젝트를 찾습니다. 경로를 요청하면 **처음 워치 설치에 사용했던** `WatchRelay.xcodeproj`를 Finder에서 터미널로 끌어 놓고 Enter를 누르세요. 그 프로젝트에 본인 Team과 Bundle Identifier가 저장돼 있어야 합니다. 여러 기기나 프로젝트가 표시되면 설치에 사용한 항목을 선택합니다.
5. 워치 이름과 앱 ID가 맞는지 확인한 뒤 **1 → Enter**로 설정을 시작합니다. 처음에 같은 워치 앱을 다시 서명해 한 번 덮어쓰고 설치 결과를 확인합니다. 본인이 시작한 Xcode 서명에 대한 키체인 요청만 확인하세요. 도구에 Apple 계정 암호나 인증 코드를 입력할 필요가 없습니다.
6. 터미널에 **자동 갱신 설정 완료**, **백그라운드 등록 정상**, **프로파일 만료**가 표시되는지 확인합니다. 그 뒤 터미널을 닫아도 됩니다. 재설치 때 블루투스 연결이 일시 중단될 수 있으니 워치에서 ZAVIS Relay를 열어 갤럭시 연결을 확인하세요.

도구는 기존 워치 앱을 삭제하거나 워치를 초기화하지 않습니다. 갤럭시 앱은 다시 설치하지 않아도 됩니다.

## 언제 동작하나요?

[Apple의 Personal Team 안내](https://developer.apple.com/help/account/basics/about-your-developer-account/)에 따르면 무료 계정의 앱 ID, 기기 등록과 프로비저닝 프로파일은 발급 후 7일에 만료됩니다. 이 도구는 설치 파일의 프로파일에 기록된 만료일을 사용합니다. 첫 실행에서 기존 프로파일을 사용했다면 만료일까지 7일보다 적게 남을 수 있습니다.

- **만료 24시간 전**부터 Xcode 자동 서명으로 갱신을 시도합니다. 필요한 경우 Xcode가 지정된 워치를 같은 팀에 다시 등록할 수 있습니다. Xcode의 기존 계정과 키체인을 이용합니다.
- 맥에 해당 사용자가 로그인한 동안 15분 단위로 시각을 확인하고 종료합니다. 갱신 시점 전에는 Xcode를 실행하거나 워치에 접속하지 않습니다. [잠자기 중 놓친 시각은 깨어난 뒤 확인합니다.](https://developer.apple.com/library/archive/documentation/MacOSX/Conceptual/BPSystemStartup/Chapters/ScheduledJobs.html)
- 워치가 멀리 있거나 Xcode가 기존 만료일을 반환하면 한 시간 간격으로 다시 시도합니다. 만료 두 시간 전부터 만료 후 하루까지는 15분 간격으로 재시도합니다. 만료까지 12시간 이내에 문제가 계속되면 맥 알림을 시도합니다. 알림은 macOS 알림 허용 설정과 집중 모드의 영향을 받습니다.
- **만료 전날에는** 맥을 인터넷에 연결하고 로그인한 채 워치와 아이폰을 맥 근처에 두세요. Xcode에서 워치에 접근할 수 있어야 합니다. 맥이 꺼져 있거나 기기가 잠겼거나 Apple 재로그인이 필요하면 수동 확인이 필요할 수 있습니다. Apple이 만료 전에 새 프로파일을 발급하지 않으면 만료 후 재설치까지 일시적으로 워치 앱을 실행하지 못할 수 있습니다.
- 새로운 만료일, 팀, 앱 ID, 워치와 서명을 검사합니다. [devicectl](https://developer.apple.com/documentation/xcode/interacting-with-devices-using-the-command-line)의 설치 응답과 해당 앱 목록을 확인한 뒤 만료일을 기록합니다. 이는 설치한 파일의 프로파일 만료일입니다. 워치 화면 표시와 갤럭시 연결 상태는 별도 확인이 필요합니다.

## 상태 확인과 해제

설치할 때와 같은 명령을 다시 실행하세요. **1**은 상태 확인, **2**는 지금 갱신 시도, **3**은 다시 설정, **4**는 자동 갱신 해제입니다. 같은 프로파일을 돌려받은 경우 지금 갱신을 눌러도 만료일은 연장되지 않습니다.

다운로드 파일이 없어도 등록된 도구를 열 수 있습니다.

```sh
/usr/bin/python3 -I "$HOME/Library/Application Support/ZAVIS Relay/WatchRenewal/ZAVIS-Watch-Renew.pyz"
```

| 점검 표시 | 확인할 내용 |
| --- | --- |
| `tools` | 호환되는 전체 Xcode와 watchOS SDK, Xcode 설정의 Locations → Command Line Tools를 확인합니다. |
| `watch`, `locked` | 워치를 손목에 찬 채 잠금을 풀고 Xcode에서 실제 워치가 보이는지 확인합니다. |
| `team`, `missing` | 원래 프로젝트의 Team과 앱 ID를 확인합니다. 필요한 경우 같은 워치에서 ⌘R로 앱을 한 번 실행합니다. |
| `source` | 워치 앱 코드나 버전이 달라 자동 덮어쓰기를 중단했습니다. 해당 워치 버전에 맞는 도구를 사용합니다. |
| `sign`, `profile` | Xcode 계정과 서명 설정, 키체인 접근을 확인하고 같은 프로젝트로 ⌘R을 시도합니다. |
| `install`, `launch` | 워치가 연결돼 있는지 확인합니다. 설치 후 실행만 안 된 경우 워치에서 앱을 직접 엽니다. |
| `same` | 기존 만료일이 유지됐습니다. 자동 재시도를 기다립니다. |
| `agent` | 시스템 설정 → 일반 → 로그인 항목 및 확장 프로그램에서 백그라운드 실행 차단 여부를 확인합니다. |

## 저장 범위와 검증

- `~/Library/Application Support/ZAVIS Relay/WatchRenewal/`에 실행 도구와 워치 식별자, Team, 앱 ID, 만료일 및 시도 결과를 보관합니다. 이 정보는 도구가 GitHub나 별도 서버에 보내지 않습니다. Xcode는 서명에 필요한 정보를 Apple과 교환합니다.
- 사용자별 등록 파일은 `~/Library/LaunchAgents/kr.zavis.relay.watch-renew.plist`입니다. 해제하면 등록 파일, 도구 복사본과 설정을 제거합니다. 기존 Xcode 프로젝트와 워치 앱은 유지됩니다.
- 워치 앱 업데이트는 별도입니다. 이 도구는 공개된 워치 1.1 소스만 포함합니다. 실행 중 서버 코드를 내려받지 않습니다. 선택한 로컬 프로젝트에서 서명 설정을 확인하고 소스를 대조합니다. 빌드에는 도구에 포함된 프로젝트로 만든 임시 복사본을 사용합니다.
- 워치 소스, 서명 검사와 재시도 절차는 모의 환경에서 테스트했습니다. 사용 중인 Xcode, Apple 계정, 백그라운드 권한, 키체인 및 실제 워치 설치 결과는 처음 설정할 때 확인하세요.

### 개발자용

저장소 루트에서 Python 3.9 이상으로 실행합니다. 테스트는 격리된 임시 디렉터리와 가상 기기를 사용합니다. 실제 키체인, 기기 또는 로그인 항목을 변경하지 않습니다.

```sh
python3 -B -m unittest discover -s macos -p 'test*.py'
python3 -B macos/package_renewal.py
python3 -I ../dist/ZAVIS-Watch-Renew.pyz --verify
```

[WatchRelay 원본](https://github.com/mcnaveen/watchrelay) · [변경 이력과 출처](../NOTICE.md) · [AGPL-3.0](../LICENSE)
