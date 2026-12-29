#!/bin/bash
# Optional macOS preflight. Does not access a device, sign or install anything.
set -euo pipefail
cd "$(dirname "$0")"
tempdir="$(mktemp -d -t ZavisRelay)"
trap 'rm -rf -- "$tempdir"' EXIT
xcodebuild -version
xcrun --sdk watchos --show-sdk-version
plutil -lint -- 'WatchRelay Watch App/Info.plist'
plutil -lint -- 'WatchRelay.xcodeproj/project.pbxproj'
cp Tests/Fixtures/android.txt "$tempdir/android.txt"
xcrun --sdk macosx swiftc 'WatchRelay Watch App/Protocol.swift' \
    'WatchRelay Watch App/LinkSession.swift' Tests/main.swift -o "$tempdir/interop"
"$tempdir/interop" "$tempdir"
xcodebuild -project WatchRelay.xcodeproj -scheme WatchRelay \
    -destination 'generic/platform=watchOS' -configuration Debug \
    -derivedDataPath "$tempdir/derived" CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO build
echo 'ZAVIS Relay · watchOS 서명 전 빌드와 통신 형식 검사 통과. 실제 워치 설치는 Xcode에서 진행하세요.'
