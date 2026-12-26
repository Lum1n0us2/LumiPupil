# LumiPupil

[Pupil 6.1.3](https://codeberg.org/pupil/Pupil/src/commit/de60ad2b862d624bb34ffbcd94111fadd1715508) 기반의 Android용 Hitomi.la 뷰어입니다.

[최신 APK 다운로드](https://github.com/Lum1n0us2/LumiPupil/releases/latest) · [변경 내역](release-notes/1.1.1.md)

## 설치

공개 릴리즈에서 LumiPupil APK를 받아 설치합니다. GitHub 계정 없이도 다운로드할 수 있습니다. 기존 Pupil과 설치 ID가 다르므로 두 앱을 함께 사용할 수 있습니다. 앱 데이터는 자동으로 이전되지 않습니다.

- Android 5.0(API 21) 이상을 지원합니다.
- 앱 ID는 `io.github.lum1n0us2.lumipupil`입니다.
- 설정에서 시스템, 밝게, 어둡게 중 하나를 선택할 수 있습니다.

## 업데이트

1.1.1부터 **설정 → GitHub에서 업데이트 확인**을 누르면 앱 안에서 새 버전과 변경 내역을 확인할 수 있습니다. 다운로드를 누른 뒤 Android 설치 안내를 따르세요. 1.1.0 이하에서는 [최신 릴리즈](https://github.com/Lum1n0us2/LumiPupil/releases/latest)에서 APK를 받아 기존 앱 위에 설치할 수 있습니다.

## 태그 색상

목록과 상세 화면, 검색에서 여성 태그는 로즈, 남성 태그는 블루로 표시됩니다. 별을 누르면 즐겨찾기에 추가되어 앰버색으로 바뀝니다. 여성·남성 기호는 원래 색을 유지합니다.

## 종이 넘김

**설정 → 뷰어 설정 → 종이 넘김**을 켜세요. 작품을 읽는 중에는 화면 중앙을 탭하고 하단의 **⋮ → 리더 설정**에서 바꿀 수 있습니다.

- 가로 보기에서 화면 가장자리를 탭하거나 좌우로 끌면 종이가 휘며 넘어갑니다. 짧게 끌었다가 천천히 놓으면 원래 페이지로 돌아옵니다.
- 한 페이지, 두 페이지, 역방향 읽기를 지원합니다. 켜져 있는 동안에는 화면에 맞춰 한 장씩 보여줍니다.
- 기본값은 꺼짐입니다. 세로 스크롤에는 영향을 주지 않으며, 끄면 기존 페이지 맞춤 및 넘김 설정이 다시 적용됩니다.

## 빌드

JDK 17, Android SDK Platform 37.0, Build Tools 36.0.0을 준비합니다. SDK 경로는 `ANDROID_HOME` 또는 `local.properties`의 `sdk.dir`에서 읽습니다. Firebase 설정 파일은 선택 사항입니다.

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug
```

Windows에서는 `gradlew.bat`을 사용합니다. 디버그 APK는 `app/build/outputs/apk/debug/`에 생성됩니다.

## 릴리즈

1. `app/build.gradle.kts`에서 버전 이름과 버전 코드를 올리고 `release-notes/<버전>.md`를 작성합니다.
2. GitHub Actions에서 `main`의 **Android release**를 실행하고 버전 이름을 입력합니다.
3. 테스트, Lint, 최적화 빌드가 끝나면 별도 작업에서 APK를 서명하고 검증합니다. APK와 SHA-256 체크섬이 릴리즈에 첨부됩니다.

서명 작업은 저장소의 `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`를 사용합니다. 키 파일과 비밀번호는 저장소에 커밋하지 마세요.

## 원본과 라이선스

Pupil © 2019 tom5079 및 기여자. 원본 코드와 저작권 고지는 [app/LICENSE](app/LICENSE)에 따른 GPL v3 조건을 유지합니다. 2026-12-26 LumiPupil 1.0.0에서 테마, 탐색, 갤러리 UI, 앱 식별자, 업데이트 경로와 릴리즈 절차를 변경했습니다. 저장소 객체 형식 변환으로 커밋 ID가 달라졌으며 원본은 위 Codeberg 링크에서 확인할 수 있습니다.

1.1.0의 종이 넘김은 [LumiViewer의 페이지 전환](https://github.com/Lum1n0us2/LumiViewer/tree/714e500de95981bf294c066f4eace54e6214d263/app/src/main/java/io/github/lumi/viewer)을 참고해 Jetpack Compose로 구현했습니다.
