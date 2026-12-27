# Android 설치 및 업데이트

> Simo Android 0.1.5 Beta 6 · `0.1.5-android.10-dev`(versionCode 10) · [릴리스 태그 `v0.1.5-android-beta.6`](https://github.com/Reyanna0o0/Simo-soundplayer/releases/tag/v0.1.5-android-beta.6)

**[APK 다운로드](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/Simo-0.1.5-android.10-dev.apk)** · [해당 소스 ZIP](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/simo-0.1.5-android-beta.6-source.zip) · [SHA256SUMS.txt](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/SHA256SUMS.txt)

[简体中文](../../INSTALL.md) · [繁體中文](../zh-Hant/INSTALL.md) · [English](../en/INSTALL.md) · [日本語](../ja/INSTALL.md)

기기 및 NAS의 트랙별 이어 듣기, 작품 개별·일괄 업데이트, 자막과 대본 자동 연결을 지원합니다. 작품 목록에 즐겨찾기 폴더 표지와 수동 정렬을 추가했습니다. **덮어쓰기 전에 백업하세요. Android 실기기 재생, 실제 NAS 및 계정 동기화는 아직 검증하지 않았습니다.**

전체 새로 고침은 변경 사항만 표시합니다. 작품 목록 → 작품 → 작품 파일 업데이트에서 확인한 뒤 적용하세요. 데이터베이스 업그레이드 후 만든 백업은 이전 버전에서 복원할 수 없습니다.

하단의 작품 목록에서 목록 설정을 엽니다. 구매 내역을 동기화하거나 SMB 또는 WebDAV 폴더만 선택할 수 있습니다. 전체 새로고침은 하위 폴더도 확인합니다. 로그인 세션과 구매 목록 및 색인은 백업에 포함되지 않으므로 복원 후 다시 연결하세요.

Android 10 이상의 ARM64 또는 ARMv7 휴대폰이 필요합니다. 설치 파일은 **APK**입니다. iOS IPA나 소스 ZIP은 Android에 직접 설치할 수 없습니다.

1. [Simo-0.1.5-android.10-dev.apk](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/Simo-0.1.5-android.10-dev.apk)를 다운로드하고 [SHA256SUMS.txt](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/SHA256SUMS.txt)에 있는 같은 파일명의 SHA-256과 대조합니다. 소스 ZIP은 앱 빌드용이며 휴대폰에 직접 설치하는 파일이 아닙니다.
2. 휴대폰 파일 관리자나 다운로드 목록에서 APK를 엽니다. 요청이 표시되면 해당 브라우저 또는 파일 관리자에 ‘알 수 없는 앱 설치’를 허용한 뒤 설치로 돌아갑니다.
3. 같은 서명의 Simo Android 개발 버전이 설치되어 있다면 덮어써서 업데이트합니다. **먼저 삭제하지 마세요.** 앱을 삭제하면 앱 내부 데이터도 삭제됩니다. 서명이 다르거나 업데이트가 거부되면 기존 앱과 오류 메시지 전체를 보존하고 패키지 출처와 서명을 확인하세요.
4. Simo를 열고 원본을 보관할 수 있는 테스트 오디오로 가져오기, 재생, 자막, 클립을 확인합니다. 파일 접근 권한은 Android 선택 화면에서 부여하고 네트워크 소스는 설정에서 별도로 추가합니다.

이 테스트 APK는 개발용 디버그 서명을 사용하며 바로 설치할 수 있습니다. Apple 계정, IPA 자체 서명, Android Studio, PC 빌드 환경은 필요하지 않습니다. 소스 빌드는 [별도 안내](../../BUILD.md)를 참고하세요.

## 데이터와 플랫폼 차이

복원은 **Android 라이브러리 전체를 교체하며 병합하지 않습니다.** 현재 기기에만 있는 자료를 먼저 별도로 백업하세요. Android 백업에는 앱 자체 미디어, 이미지, 자막, 목록, 클립, 청취 기록 및 지원 설정이 포함됩니다. 외부 폴더와 NAS 원본 오디오는 별도로 보관하고 파일 권한과 비밀번호를 다시 연결해야 합니다. **iOS `.simobackup`을 직접 가져오거나 복원할 수 없습니다.**

시스템 파일 선택, 권한, 알림 및 화면 속 화면은 Android 방식을 따릅니다. 글꼴, 아이콘, 유리 효과는 승인된 유사 표현을 사용합니다. AirPlay는 제공하지 않으며 Android Bluetooth, 유선 및 시스템 출력을 사용합니다. 공간 효과는 같은 계열의 Depth Anything V2 Small 모델로 기기에서 처리합니다. DOC/DOCX/MOBI는 휴대폰의 호환 앱으로 열며 첨부 파일을 업로드하지 않습니다. PDF는 기존 내장 읽기 기능을 사용하며 확대와 페이지 안의 읽기 위치 복원을 유지합니다. 텍스트 선택·복사는 제공하지 않습니다. RTF 본문, 기본 서식 및 일반적인 PNG/JPEG 이미지는 앱 안에서 표시합니다. 특수 Office 개체나 Windows 메타파일이 있으면 명확히 안내하고, 휴대폰의 호환 앱에서 전체 원본 파일을 열 수 있습니다. 파일은 업로드하지 않습니다.

[빌드 및 검증 기록](../../BUILD_REPORT.md)에 자동 검사, 체크섬과 서명 정보를 기록하고 [릴리스 노트](../../RELEASE_NOTES.md)에 기능과 제한을 설명합니다. Android 실기기의 재생, 백그라운드/잠금 화면, Bluetooth/NAS, 시스템 화면 속 화면 및 공간 효과 인수 검증은 아직 완료되지 않았습니다. 문제를 보고할 때 휴대폰 모델, Android 및 APK 버전, 재현 단계, 합성 테스트 파일에서도 재현되는지 알려주세요.
