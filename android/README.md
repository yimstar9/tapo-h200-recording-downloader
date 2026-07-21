# H200 녹화 Android 앱

루트 Python Web UI(`h200_web.py`)에 연결해 H200/D230 녹화 목록을 조회하고, 영상을 서버에서 준비한 뒤 Android의 `Movies/H200`에 저장·재생하는 Kotlin 앱입니다.

## 현재 진행 상태

2026-07-21 기준으로 다음 단계까지 구현되어 있습니다.

- Gradle Android application 모듈 골격
- 서버 주소 입력 및 로컬 저장
- 날짜 선택과 `/api/list` 녹화 목록 조회
- 녹화 선택 시 `/api/download_clip` 작업 생성 및 `/api/job` 완료 대기
- `/media/...` MP4를 MediaStore `Movies/H200`에 저장
- 반응형 플레이어 영역과 전체화면 전환
- 서버 MP4를 앱 내부 캐시에 받아 재생하고, 필요할 때 기기에 저장하는 기능
- AndroidX Media3 ExoPlayer 기반 로컬 MP4 재생
- 화면 회전 시 Activity와 재생 상태 유지
- YouTube 스타일 플레이어 오버레이 타임라인, 재생/일시정지, 볼륨, 재생 속도 설정, 기기 저장, 전체화면 버튼
- 서버 오류와 연결 실패를 화면 상태로 표시

## 재생과 기기 저장

영상 목록에서 영상을 선택하면 서버 MP4를 앱 내부 캐시에 한 번 받아 재생합니다. 같은 영상은 캐시를 재사용하며 `Movies/H200` 갤러리 폴더에는 자동 저장하지 않습니다.

휴대폰에 보관하려면 플레이어 오버레이의 `기기 저장` 버튼을 눌러야 합니다. 저장 위치는 Android MediaStore의 `Movies/H200`입니다.

확인 완료:

- JDK 17과 Android SDK를 구성한 뒤 `./gradlew :android:assembleDebug` 성공
- 생성된 Debug APK: `android/build/outputs/apk/debug/android-debug.apk`

아직 확인하지 못한 항목:

- 실제 Android 기기 설치 및 화면 동작 확인
- 실제 H200/D230 연결 상태에서 목록 조회·다운로드·재생 확인

## 개발환경 구성

이 프로젝트의 Android 모듈은 JDK 17, Android SDK Platform 35, Android SDK Build-Tools 35, Android SDK Platform-Tools가 필요합니다. Gradle은 저장소에 포함된 `./gradlew` Wrapper를 사용하므로 별도 Gradle 설치는 필요하지 않습니다.

### Ubuntu 패키지

```bash
sudo apt update
sudo apt install -y openjdk-17-jdk wget unzip
```

확인:

```bash
java -version
```

### Android SDK Command-line Tools

Android Studio를 설치하지 않고 SDK만 구성할 때 사용하는 방법입니다. 아래 명령은 Android SDK를 `/home/yimstar9/Android/Sdk`에 설치합니다.

```bash
export SDK_ROOT=/home/yimstar9/Android/Sdk
mkdir -p $SDK_ROOT/cmdline-tools
SDK_TMP_DIR=$(mktemp -d)
wget -O $SDK_TMP_DIR/commandlinetools.zip \
  https://dl.google.com/android/repository/commandlinetools-linux-15859902_latest.zip
unzip -q $SDK_TMP_DIR/commandlinetools.zip -d $SDK_TMP_DIR
mv $SDK_TMP_DIR/cmdline-tools $SDK_ROOT/cmdline-tools/latest
```

Command-line Tools 버전이 변경되어 다운로드 URL이 없어지면 Android 공식 다운로드 페이지에서 Linux용 최신 버전 번호로 URL의 숫자를 바꿉니다.

### 필요한 SDK 패키지 설치와 라이선스 승인

```bash
$SDK_ROOT/cmdline-tools/latest/bin/sdkmanager --sdk_root=$SDK_ROOT \
  'platform-tools' \
  'platforms;android-35' \
  'build-tools;35.0.0'

yes | $SDK_ROOT/cmdline-tools/latest/bin/sdkmanager --sdk_root=$SDK_ROOT --licenses
```

### PATH와 Gradle SDK 경로

현재 터미널에서 SDK 명령을 사용하려면:

```bash
export ANDROID_SDK_ROOT=/home/yimstar9/Android/Sdk
export PATH=$ANDROID_SDK_ROOT/platform-tools:$ANDROID_SDK_ROOT/cmdline-tools/latest/bin:$PATH
```

zsh를 새로 열어도 적용하려면 위 두 `export` 줄을 `/home/yimstar9/.zshrc`에 추가합니다.

저장소 루트에서 Gradle이 SDK 위치를 찾도록 `local.properties`를 생성합니다. 이 파일은 `.gitignore`에 포함되어 커밋되지 않습니다.

```bash
cd /home/yimstar9/git/tapo-h200-recording-downloader
printf '%s\n' 'sdk.dir=/home/yimstar9/Android/Sdk' > local.properties
```

### 구성 확인

```bash
java -version
sdkmanager --version
adb version
./gradlew :android:assembleDebug
```

JDK 17, SDK Platform 35, Build-Tools, Platform-Tools가 설치되면 위 빌드 명령으로 APK를 만들 수 있습니다.

## 빌드

개발환경을 준비한 뒤 저장소 루트에서 실행합니다.

```bash
./gradlew :android:assembleDebug
```

생성 APK:

```
android/build/outputs/apk/debug/android-debug.apk
```

기기에 USB 디버깅이 연결되어 있으면:

```bash
./gradlew :android:installDebug
```

현재 모듈 설정은 `compileSdk 35`, `minSdk 29`, `targetSdk 35`, Java/Kotlin 17입니다.

## 서버 준비

먼저 PC 또는 Termux에서 Web UI를 실행합니다.

```bash
.venv/bin/python h200_web.py --bind 0.0.0.0 --port 8092
```

앱의 서버 주소에는 Android 기기에서 접근 가능한 주소를 입력합니다.

- 같은 Wi-Fi: `http://PC_IP:8092`
- Tailscale/WireGuard: 해당 VPN 주소와 포트
- Termux에서 서버와 앱을 같은 휴대폰에서 실행: `http://127.0.0.1:8092`

앱의 기본 주소는 개발 중인 로컬 환경의 `http://172.25.6.11:8092`입니다. 다른 네트워크에서는 화면에서 반드시 주소를 바꿔야 합니다. 서버가 HTTP이므로 앱은 cleartext 통신을 허용합니다.

## Android 앱과 Web API

앱은 다음 기존 Web API만 사용합니다.

| 동작 | 요청 | 응답/용도 |
| --- | --- | --- |
| 목록 조회 | `GET /api/list?date=YYYY-MM-DD` | 날짜별 `clips`와 `playUrl` |
| 개별 다운로드 시작 | `POST /api/download_clip` | `jobId` 반환 |
| 작업 상태 조회 | `GET /api/job?id=JOB_ID` | `done`까지 대기 |
| MP4 받기 | `GET /media/...` | HTTP Range를 지원하는 MP4 |

앱은 H200 인증 정보를 직접 다루지 않습니다. 인증과 녹화 변환은 Web UI 서버가 담당합니다.

## 다음 작업

1. JDK 17과 Android SDK를 준비하고 `assembleDebug`로 APK 생성
2. APK를 Android 기기에 설치해 서버 주소·날짜 조회 확인
3. H200 녹화를 선택해 서버 다운로드, 휴대폰 저장, 재생 확인
4. 기기 확인 후 중복 저장 방지와 백그라운드 수명주기를 보강

## 작업 체크포인트

### 1차 목표 완료

현재 1차 목표는 여기서 고정합니다.

- Android 앱에서 서버 주소 입력, 날짜별 녹화 목록 조회
- 앱 내부 캐시 기반 MP4 재생
- 유튜브 스타일 플레이어 타임라인과 재생·볼륨·설정·다운로드·전체화면 UI
- 긴 다운로드 상태 메시지 3줄 표시와 세로 스크롤
- 화면 회전 시 재생 상태 유지

### 2차 목표

PC의 `172.25.6.11:8092`에 의존하지 않고, 앱이 실행 중일 때 Android 기기에서 H200에 직접 연결하도록 변경합니다. 상시 실행되는 서버는 만들지 않습니다.

- 앱 실행 중 H200/D230 연결과 녹화 목록 조회
- 앱 실행 중 녹화 다운로드와 MP4 변환
- PC 서버 주소 입력과 HTTP API 의존성 제거
- 다운로드 완료 후 앱 내부 캐시·MediaStore에 저장

실제 H200 연결 테스트 전에는 Web UI를 신뢰하는 LAN/VPN에만 노출하세요. Web UI 자체 인증은 없습니다.
