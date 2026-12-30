# ZAVIS Relay 1.2.1 · 2026-12-30

2026-12-29 · 맥용 ZAVIS Watch Renew 1.0.0을 추가했습니다. 기존 워치 앱 1.1을 로컬 Xcode에서 서명하여 지정된 워치에 다시 설치합니다. 갱신 도구와 빌드에 쓰는 워치 소스는 도구의 Python ZIP 파일과 [공개 저장소](https://github.com/luck-clover-WB/zavis-relay/tree/watch-renew-v1.0.0)에 포함돼 있습니다.

Copyright (C) 2026 [MC Naveen](https://github.com/mcnaveen) for [WatchRelay](https://github.com/mcnaveen/watchrelay/tree/a995e8780cf276f9d643513a31fa456d66b0ad4b).
This is an independently modified version of WatchRelay. This work is licensed under the [GNU Affero General Public License v3.0](LICENSE) and comes without warranty. The corresponding source for the modified Android app and watchOS app is provided in the accompanying ZAVIS-Relay-1.2.1.zip.

2026-12-29에 WatchRelay의 Android 및 watchOS 프로젝트를 ZAVIS 개인용으로 수정했습니다. 원본과 제작자가 다릅니다. 동일한 AGPL-3.0 조건과 원 저작자의 표시를 유지합니다.

- 앱 식별자, 이름, 한국어 화면, 설치 및 서명 방식과 기본 전달 대상 변경
- BLE 연결별 인증·명령 순서·알림 수신 확인과 중복 처리 추가
- 안드로이드 미디어 세션 기반 음악 제어, 수신 및 부재중 전화 구분, 선택적 전화 상태 감지 추가
- APNs 직접 발송, 관련 서명 권한 및 기존 장시간 세션 의존성 제거
- 기본 비활성인 익명 주제 기반 보조 알림 추가. 보조 채널에는 일반 안내 문구만 전송
- 메시지 이력 영구 저장 제거, 설정 백업 제외, 개발용 테스트·전송 도구와 기기 설치 안내 추가
- 1.2.0에서 GitHub Releases를 이용한 안드로이드 업데이트와 맥용 워치 프로젝트 다운로드 도구 추가
- 1.2.1에서 갤럭시 앱의 워치 응답 상태 표시, 알림 재시도와 블루투스 재연결 개선

[Poignet](https://github.com/Avimuller1102/poignet)의 음악 제어 동작과 보조 알림 방식을 참고했습니다. Poignet 소스나 리소스를 복사하지 않았습니다.

- Schibsted Grotesk · [SIL Open Font License](docs/licenses/SchibstedGrotesk-OFL.txt)
- [Gradle 8.13 wrapper](https://github.com/gradle/gradle/tree/v8.13.0/gradle/wrapper) · [License](docs/licenses/Gradle-LICENSE.txt) · [Notice](docs/licenses/Gradle-NOTICE.txt)
- AndroidX, Kotlin, kotlinx.coroutines, OkHttp 및 Okio 등 빌드 의존성의 버전은 Gradle 파일에 기록했습니다. Linux 검사에 쓰는 Swift Crypto와 OpenSSL은 앱에 포함하지 않습니다.
