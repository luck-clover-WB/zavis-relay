# ZAVIS Relay 1.2.1

갤럭시의 전화·메시지 알림을 Apple Watch에서 받고, 손목에서 갤럭시 음악을 제어합니다. Galaxy S25+와 Apple Watch Series 7을 기준으로 만든 [WatchRelay](https://github.com/mcnaveen/watchrelay) 수정판입니다.

**[갤럭시 APK 다운로드](https://github.com/luck-clover-WB/zavis-relay/releases/download/v1.2.1/ZAVIS-Relay-1.2.1.apk)** · [맥용 Xcode 프로젝트와 전체 소스 ZIP](https://github.com/luck-clover-WB/zavis-relay/releases/download/v1.2.1/ZAVIS-Relay-1.2.1.zip) · [최신 릴리스](https://github.com/luck-clover-WB/zavis-relay/releases/latest)

## 기존 사용자

1. 1.2.0에서는 갤럭시 ZAVIS Relay의 **설정 → 앱 업데이트 → 확인 → 다운로드**를 누르세요. **권한 설정**이 뜨면 ZAVIS Relay의 설치를 허용한 뒤 돌아와 **설치**를 누르고 안드로이드에서 업데이트를 승인하세요.
2. 1.1.0에서는 위 APK를 받아 **업데이트**를 누르세요. 어느 버전에서든 기존 앱을 삭제하지 마세요. 설정과 연결 코드가 유지됩니다. 이번 변경은 갤럭시 전용이며 워치를 다시 설치할 필요가 없습니다.
3. 새 버전을 자동으로 확인하려면 **앱을 열 때 확인**을 켜세요. 기본값은 꺼짐입니다. 앱을 열 때 하루 최대 한 번 버전을 조회하고 다운로드와 설치는 사용자가 선택합니다.

업데이트 확인과 다운로드는 공개 GitHub Releases를 이용합니다. 로그인과 별도 서버 설정이 필요 없습니다. GitHub에는 네트워크 요청에 수반되는 IP 주소 등이 전달됩니다. 앱에서 알림, 전화번호, 연결 코드, 곡명이나 개인 계정을 업데이트 요청에 넣지 않습니다. APK 크기, SHA-256, 앱 ID, 버전과 기존 앱의 서명 인증서를 확인합니다. GitHub 요청이 일시 제한되면 잠시 후 다시 확인하거나 위 최신 릴리스를 여세요.

## 처음 설치할 때

갤럭시에는 APK를 설치하고 맥북에서는 ZIP을 풀어 `watchos/WatchRelay.xcodeproj`를 엽니다. Xcode에서 본인의 Team과 실제 워치를 선택해 실행하세요. 아이폰과 워치의 페어링을 유지한 채 워치 앱에 갤럭시의 연결 코드를 입력합니다. 전체 순서는 ZIP에 들어 있는 [한국어 설치 안내](INSTALL-KO.html)를 브라우저에서 열어 확인하세요.

## 워치 앱 자동 서명 갱신

기존 워치 앱 1.1과 무료 Personal Team을 사용하는 경우 맥에서 [자동 갱신 도구와 설정 안내](https://github.com/luck-clover-WB/zavis-relay/blob/main/macos/README.md)를 열어 한 번 설정할 수 있습니다. 만료 24시간 전부터 서명과 재설치를 시도합니다. 맥에서 Xcode가 워치에 접근할 수 있어야 하며, Apple 계정 재인증 등은 직접 확인해야 합니다. 맥 도구는 별도 사전 릴리스로 제공합니다.

## 연결이 불안정할 때

두 기기의 블루투스를 켜고 가까이 두세요. 알림과 음악 제어는 Wi-Fi 없이도 동작하도록 설계했습니다. 앱 업데이트에는 인터넷 연결이 필요합니다.

- **워치 연결됨**은 워치 앱과 인증한 상태입니다. 특정 알림의 수신 여부는 전송 기록에서 확인하세요. 홈에 표시하는 마지막 수신 확인 시각은 워치 앱이 응답한 기록입니다.
- **워치 응답 지연**이 표시되면 같은 연결에서 해당 알림을 같은 ID로 한 번 더 보냅니다. 수신 확인이 계속 없으면 **워치 응답 없음**으로 표시하고 연결 복구를 시도합니다. 자동 재연결은 분당 한 번으로 제한합니다.
- **워치 연결 끊김**이 계속되면 워치에서 ZAVIS Relay를 열고 갤럭시 홈에서 **다시 연결**을 누르세요. 연결 코드와 시스템 블루투스 설정은 유지됩니다.
- 연결을 기다리는 동안 전송을 시작하지 않은 일반·테스트 알림은 생성 시점부터 최대 15초 동안 메모리에서만 대기합니다. 이미 전송을 시작한 알림은 다음 연결에서 다시 보내지 않습니다. 전화와 보조 알림 사용 시에는 이 대기 및 재전송 기능을 적용하지 않습니다.

워치 앱을 열고 테스트 알림을 보낸 후 워치 목록에 한 건만 표시되는지, 갤럭시 전송 기록에 **워치 앱 수신 확인**이 남는지 확인하세요. watchOS의 백그라운드 실행 제한은 그대로 적용됩니다.

## 이후 워치 앱 업데이트

워치 앱이 변경된 릴리스에서만 새 프로젝트가 필요합니다. 맥에서 최신 ZIP을 받거나, 아래 명령을 프로젝트 루트에서 실행하세요. Python 3이 필요합니다.

```sh
python3 watchos/Update-Watch.command
```

이 도구는 공개 ZIP을 검증하고 다운로드 폴더에 새 워치 프로젝트를 만들어 Xcode로 엽니다. 같은 폴더에 기존 프로젝트가 있으면 단일 Team과 Bundle Identifier를 새 프로젝트로 복사합니다. 원본은 유지합니다. 두 값이 기존 설치와 같은지 확인하고 본인의 Apple Watch를 선택해 **⌘R**로 설치합니다. 수동으로 무료 Personal Team 서명을 갱신할 때는 기존 프로젝트로 다시 실행하면 됩니다.

[변경 및 라이선스 안내](NOTICE.md) · [AGPL-3.0](LICENSE)

## 작동 방식

- 안드로이드가 BLE 주변 기기로 동작하고 워치가 중앙 기기로 연결합니다. 기본 경로는 두 기기만 사용하며 네트워크를 사용하지 않습니다.
- 자동 생성한 영문·숫자 8자리 코드를 한 번 입력합니다. WatchRelay의 PBKDF2-HMAC-SHA256 및 AES-GCM 구현에 연결별 UUID 확인, 명령 순번, 워치 앱의 수신 확인을 추가했습니다. 이 수정판과 원본은 함께 연결되지 않습니다.
- 안드로이드 기본 선택은 삼성·Google 전화 및 메시지, 통화 시스템 서비스와 카카오톡입니다. 알림 접근 권한은 안드로이드 전체 알림에 영향을 주며, 앱이 선택된 패키지만 처리합니다. OS가 가린 내용은 볼 수 없습니다. 전화 앱 알림이 없는 경우 전화 상태 감지를 별도로 켤 수 있습니다. 통화 연결, 거절, 문자 답장, 연락처·문자함·통화기록 조회 기능은 없습니다.
- 재생 중인 Android MediaSession을 우선 선택하고 없으면 일시정지 세션을 찾습니다. 현재 플레이어가 제공하는 명령과 대상 토큰을 확인합니다. 워치 음악 화면이 활성 상태일 때만 3초 간격으로 상태를 조회하고 명령 직후 한 번 더 확인합니다. 재생·일시정지, 이전·다음 곡, 음량 조절을 지원합니다. 오디오를 캡처하거나 워치로 스트리밍하지 않습니다.
- 워치는 앱 메모리에 최근 알림 30개, 갤럭시는 앱 메모리에 종류·결과 40개를 유지합니다. 중복 방지용 내용 비교도 갤럭시 메모리에서 처리합니다. 별도로 watchOS 알림 센터에 남을 수 있습니다. 연결 코드와 설정은 재실행을 위해 앱의 로컬 설정에 저장합니다. 사용을 중지할 경우 갤럭시의 알림 접근 권한도 해제하세요.
- 워치 앱이 알림을 복호화하고 읽은 경우에만 전송 기록에 수신 확인을 남깁니다. 실제 화면 표시·진동·사용자 확인을 뜻하지 않습니다. 연결이 끊기면 미전송 메시지를 장기간 쌓아 두지 않습니다. 연결 코드 변경은 현재 연결과 대기를 종료합니다.
- 선택 기능인 보조 알림은 처음에 꺼져 있습니다. 켜면 연결 부재 또는 수신 확인 시간 초과 시 ntfy.sh로 일반 문구만 전송합니다. 수신 전화 대기 시간은 약 2.6초, 나머지는 5.5초입니다. 공개 중계 서버와 채널 구독자는 알림 종류를 알 수 있습니다. 지연과 중복이 가능하며 워치에 도착했는지 확인하지 못합니다. 전화번호·메시지 내용·곡명·연결 코드는 전송하지 않습니다. 채널은 비밀로 관리하세요. 음악 제어는 BLE로만 동작합니다.
- [Apple의 백그라운드 BLE 제한](https://developer.apple.com/videos/play/wwdc2022/10135/)이 적용됩니다. 운동이나 물리치료 세션을 가동하지 않으며 상시 알림은 보장하지 않습니다. [무료 계정의 서명은 7일 후 만료](https://developer.apple.com/help/account/basics/about-your-developer-account/)됩니다. 별도 Apple Push 설정이나 유료 서비스가 필요하지 않습니다.

## 개발 및 검증

### 애플워치

실제 설치에는 watchOS 10 이상, 호환되는 Xcode 16 이상 및 맥이 필요합니다. 프로젝트에 소스와 공유 스킴이 포함돼 XcodeGen을 설치할 필요가 없습니다. 자동 서명에서 본인의 Personal Team을 정하고 실제 워치를 선택하세요. 기본 앱 ID는 `kr.zavis.relaypersonal.watchkitapp`입니다.

맥에서 직접 서명 전 빌드와 통신 검사를 하려면 압축을 푼 프로젝트 루트의 터미널에서 아래 명령을 사용합니다. 워치에 설치하지 않고 임시 디렉터리에서 검사합니다.

```sh
bash watchos/verify.command
```

### 안드로이드

JDK 17, Android SDK Platform 36, Build Tools 37.0.0이 필요합니다. 최소 API 26, 전화 상태 감지는 31 이상입니다. `ANDROID_HOME`과 `JAVA_HOME`을 설정하고 이 폴더에서 실행합니다. Windows에서는 `./gradlew` 대신 `.\gradlew.bat`을 사용합니다.

```sh
./gradlew --no-daemon --max-workers=1 "-Pkotlin.compiler.execution.strategy=in-process" testDebugUnitTest testReleaseUnitTest assembleRelease lintRelease
```

개발용 APK는 `assembleDebug`로 만들 수 있습니다. 앱 ID는 `kr.zavis.watchrelay`입니다. 서명 키가 다른 APK는 기존 앱 위에 설치할 수 없습니다. Windows에서 `tools/sign-local.ps1`은 서명되지 않은 release APK를 현재 Windows 계정의 개인 키로 서명합니다. 키와 보호된 암호는 로컬 사용자 영역에만 보관합니다. 소스 압축에 서명 정보는 포함하지 않습니다. 업데이트에는 반드시 원래 키가 필요합니다.

릴리스 빌드 후에는 같은 JDK 17과 Python 3.10 이상에서 `python tools/test_media.py`를 실행할 수 있습니다. 컴파일된 음악 제어 코드에 두 가상 플레이어를 연결해 여섯 명령, 토글 전용 플레이어, 고정 음량, 세션 전환과 권한 철회를 확인합니다. 실제 안드로이드 플레이어는 별도 확인이 필요합니다.

### 양방향 통신 테스트

`watchos/Tests/Fixtures`의 데이터는 공개 테스트 코드와 가상 발신자·곡명으로 만든 예제입니다. 앱이 자동 생성하는 개인 연결 코드와 관계없습니다. Android 테스트는 생성된 Swift 명령 파일이 없으면 동봉한 테스트 파일을 사용합니다. 양쪽을 새로 생성하려면 먼저 `testDebugUnitTest --tests "*InteropTest.androidToWatch"`를 실행합니다. 맥에서 아래처럼 실행한 뒤 `testDebugUnitTest --tests "*InteropTest.watchToAndroid"`를 실행합니다.

```sh
xcrun --sdk macosx swiftc "watchos/WatchRelay Watch App/Protocol.swift" "watchos/WatchRelay Watch App/LinkSession.swift" watchos/Tests/main.swift -o app/build/relay-fixtures/check
app/build/relay-fixtures/check app/build/relay-fixtures
```

Linux에서는 Swift 6.0.3과 Swift Crypto 3.8.0의 debug 빌드, OpenSSL 3을 사용해 `SWIFT_CRYPTO_DIR=/path/to/swift-crypto bash tools/test-linux.sh`로 대체 검사할 수 있습니다. 이 검사는 통신 코드만 별도 컴파일하고 앱 소스는 구문 검사합니다. Apple SDK 호환성, 실제 블루투스, 알림 도착, 실제 재생 앱 반응은 맥과 본인 기기에서 검증해야 합니다.

### 설치 파일

Windows 원본 작업 공간에서 APK 서명 후 `python -X utf8 tools/package_release.py`를 실행하면 프로젝트의 상위 폴더 아래 `dist`에 소스 ZIP, 한국어 안내, 검사값과 Wi-Fi 전송 실행 파일을 둡니다. Python 3.10 이상이 필요합니다. QR 표시에는 선택적으로 zxing-cpp가 필요합니다. 전송은 해당 PC에서 수동으로 실행할 때만 시작하며 한 시간 후 종료됩니다. 로컬 HTTP이므로 공용망에서는 사용하지 마세요.

### 배포 형식

버전은 `app/build.gradle.kts`의 Major, Minor, Patch로 정합니다. 버전 코드는 `Major × 10000 + Minor × 100 + Patch`이며 Minor와 Patch는 각각 0~99입니다. 정식 릴리스 태그 형식은 `vX.Y.Z`이고 필수 첨부 파일은 `ZAVIS-Relay-X.Y.Z.apk`와 `ZAVIS-Relay-X.Y.Z.zip`입니다. 변경 사항과 안내 문서도 같은 버전으로 갱신하세요. 서명 후 패키지 생성과 해시 대조를 마친 뒤 같은 소스 커밋의 GitHub Releases에 게시합니다. 초안 및 사전 릴리스는 앱에 배포되지 않습니다. 다른 배포자가 포크할 때는 앱 ID, 서명 키, 업데이트 저장소와 안내 링크를 함께 변경하세요.
