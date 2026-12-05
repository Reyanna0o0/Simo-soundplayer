# Simo 다운로드

[简体中文](../../DOWNLOAD.md) · [繁體中文](../zh-Hant/DOWNLOAD.md) · [English](../en/DOWNLOAD.md) · [日本語](../ja/DOWNLOAD.md) · **한국어**

| 안정판 · v0.1.4 (build 43) | 베타판 · v0.1.5 (build 44) |
| --- | --- |
| 일반판·SEなし 등 버전별 트랙 누락과 재연결 후 선택이 이전 경로로 돌아가는 문제 수정. | 같은 수정과 기존 NAS 연결 및 전체 라이브러리 백업·복원. NAS는 실제 기기에서 아직 테스트하지 않았습니다. |
| **[안정판 IPA 다운로드](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.4-build43/simo-0.1.4-build43-unsigned.ipa)** | **[베타판 IPA 다운로드](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-beta.4/simo-0.1.5-build44-unsigned.ipa)** |
| [소스 ZIP](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.4-build43/simo-0.1.4-build43-source.zip) · [변경 내용 — 중국어 간체](../../RELEASE_BUILD43.md) | [소스 ZIP](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-beta.4/simo-0.1.5-build44-source.zip) · [변경 내용 — 중국어 간체](../../RELEASE_BUILD44.md) |

두 파일 모두 서명되지 않은 IPA이므로 직접 서명해야 합니다. 같은 앱의 두 릴리스 중 하나를 선택할 수 있습니다.

**베타판은 테스트 버전입니다. 백업 복원은 현재 라이브러리 전체를 교체하며, 병합하지 않습니다. 실제 기기에서의 전체 복원과 가정용 NAS 사용은 아직 인수 검증을 마치지 않았습니다.** 중요한 원본 파일과 기존 앱을 보관하세요. [베타판 지원 범위와 제한 — 중국어 간체](../../RELEASE_BUILD44.md)

베타판에서 안정판으로 돌아갈 때의 데이터 호환성은 검증되지 않았습니다. 안정판 build 42에서는 베타판의 전체 라이브러리 백업을 복원할 수 없습니다.

**iOS / iPadOS 18 이상**이 필요합니다. Windows PC 또는 Mac에서 다운로드하세요. GitHub 계정은 필요하지 않습니다.

## 세 단계로 진행하세요

1. **위에서 버전을 선택하고 해당 IPA 링크를 클릭**한 뒤 다운로드가 완료될 때까지 기다립니다.
2. **선택한 버전의 `.ipa` 파일을 찾습니다**. 다운로드 폴더를 열거나 브라우저 다운로드 목록에서 「폴더에 표시」 또는 「Finder에서 보기」를 선택하세요.
3. **서명한 뒤 설치합니다**. IPA를 Sideloadly로 드래그하고 [설치 안내](INSTALL.md)를 따라 주세요. `unsigned`는 아직 서명되지 않았다는 뜻이며, 설치 도구가 서명을 처리합니다.

**기존 앱을 업데이트할 때**는 동일한 Apple 계정, 서명 도구와 앱 식별자로 덮어쓰세요. **기존 앱을 먼저 삭제하지 마세요.**

## 문제가 생겼을 때

| 상황 | 해결 방법 |
| --- | --- |
| 링크가 반응하지 않거나 다운로드에 실패함 | 브라우저 다운로드 목록을 확인하고 다시 시도하세요. [버전 페이지](https://github.com/Reyanna0o0/Simo-soundplayer/releases)의 `Assets`에서 `.ipa`로 끝나는 파일을 선택해도 됩니다 |
| 다운로드한 파일을 찾을 수 없음 | 브라우저 다운로드 목록에서 「폴더에 표시」 또는 「Finder에서 보기」를 선택하세요 |
| IPA를 두 번 클릭해도 설치되지 않음 | Sideloadly로 드래그한 뒤 [설치 안내](INSTALL.md)를 따라 주세요 |
| 휴대전화에 다운로드함 | 이 Sideloadly 설치 절차에는 컴퓨터가 필요합니다. 컴퓨터에서 같은 링크를 열어 다운로드하세요 |

추가 도움이 필요하면 기기와 오류 메시지를 적어 [문제를 보고](https://github.com/Reyanna0o0/Simo-soundplayer/issues/new?template=bug-report.yml)해 주세요. 보고 양식은 중국어 간체입니다.

<details>
<summary>선택 사항: 파일 검증 또는 소스 받기</summary>

선택한 [안정판](https://github.com/Reyanna0o0/Simo-soundplayer/releases/tag/v0.1.4-build43) 또는 [베타판](https://github.com/Reyanna0o0/Simo-soundplayer/releases/tag/v0.1.5-beta.4) 페이지에서 IPA와 이름이 같은 `.ipa.sha256`을 받아 [파일 검증 안내](INSTALL.md#verify)를 따르세요. 소스 ZIP도 같은 버전을 선택해야 합니다. 일반 설치에는 IPA만 필요합니다.

</details>

## 이전 버전에서 누락된 트랙 추가하기

**작품을 먼저 삭제하지 마세요.** 업데이트 후 **같은 라이브러리에 원래의 동일한 상위 폴더를 다시 가져오고**, 폴더 전체를 하나의 작품으로 처리하는 옵션을 유지하세요. 다시 스캔하여 누락된 트랙을 추가하므로 원래 폴더와 파일을 보관하세요. 재연결은 기존 트랙의 경로만 바꾸며 누락된 트랙을 추가하지 않습니다. 파일을 선택한 뒤 새 경로를 확인하고 마지막에 재연결을 확정해야 저장됩니다. [자세한 안내 — 중국어 간체](../../FIXES_FOLDER_VARIANTS_RELINK.md)
