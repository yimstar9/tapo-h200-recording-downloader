# H200 녹화 Android 앱

Android 앱이 실행 중일 때 H200/D230에 직접 연결해 녹화 목록을 조회하고, 영상을 휴대폰에 저장·재생하는 앱입니다. PC의 `172.25.6.11:8092` Web UI를 상시 실행할 필요가 없습니다.

## 현재 진행 상태

2026-07-21 기준으로 다음 단계까지 구현되어 있습니다.

- Gradle Android application 모듈 골격
- H200 직접 연결 설정 창에서 주소·계정·비밀번호 입력 및 저장
- 날짜 선택과 H200 `searchVideoWithUTC` 녹화 목록 조회
- H200 media stream에서 MPEG-TS 영상과 G.711 오디오 수신
- MPEG-TS의 PAT/PMT에서 G.711 오디오 PID를 찾아 모든 오디오 PES 수신
- G.711 오디오 WAV 변환과 H.264/AAC MP4 생성
- G.711을 Android MediaCodec AAC로 인코딩하고 MediaMuxer로 H.264와 합성
- 오디오 mux 실패 시 Media3 변환 및 비디오 전용 remux fallback
- 생성된 MP4를 앱 내부 cache에서 재생하고 MediaStore `Movies/H200`에 저장
- 이미 받은 영상은 영상 목록에 표시하고, 같은 파일의 기기 저장 요청은 기존 파일을 재사용
- 반응형 플레이어 영역과 전체화면 전환
- 직접 받은 MP4를 앱 내부 cache에서 재생하고, 필요할 때 기기에 저장하는 기능
- AndroidX Media3 ExoPlayer 기반 로컬 MP4 재생
- 화면 회전 시 Activity와 재생 상태 유지
- YouTube 스타일 플레이어 오버레이 타임라인, 재생/일시정지, 볼륨, 재생 속도 설정, 기기 저장, 전체화면 버튼
- 서버 오류와 연결 실패를 화면 상태로 표시
- Chaquopy에 `pytapo`를 포함해 Android에서 H200 인증·카메라 선택·날짜별 목록을 직접 조회
- Python·Kotlin 직접 연결 경계를 분리해 H200 통신과 Android 미디어 처리를 앱 안에서 수행
- Android 호출 중 이미 실행 중인 asyncio 이벤트 루프와 충돌하지 않도록 다운로드 루프를 분리
- 설정 창에서 H200 계정·cloud 비밀번호 연결 확인
- 직접 입력한 H200 주소의 연결 확인과 paired camera 조회를 한 번에 수행
- H200 paired camera 목록에서 D230/doorbell과 `device_id` 자동 선택·저장
- Tailscale 환경에서 자동 검색이 제한되는 경우를 안내하고 직접 주소 연결 지원

현재 2차 목표는 단계별로 진행 중입니다.

- 2차 1단계 완료: H200 직접 연결 설정 화면과 날짜별 녹화 목록 조회 경로
- 2차 2단계 구현: 직접 MPEG-TS/G.711 수신과 Android MP4 변환 경로
- 2차 3단계 구현: 직접 주소 연결 확인과 D230 `device_id` 자동 선택
- 남은 검증: 실제 H200/D230 및 Android 기기에서 연결 설정·목록·다운로드 확인

## 재생과 기기 저장

영상 목록에서 영상을 선택하면 H200에서 직접 녹화 스트림을 받아 MP4로 변환한 뒤 앱 내부 cache에서 재생합니다. 같은 영상은 cache를 재사용하며 `Movies/H200` 갤러리 폴더에는 자동 저장하지 않습니다.

휴대폰에 보관하려면 플레이어 오버레이의 `기기 저장` 버튼을 눌러야 합니다. 저장 위치는 Android MediaStore의 `Movies/H200`입니다.

확인 완료:

- JDK 17과 Android SDK를 구성한 뒤 `./gradlew :android:assembleDebug` 성공
- Python 직접 목록·다운로드 브리지 스모크 테스트 성공
- 생성된 Debug APK: `android/build/outputs/apk/debug/android-debug.apk`

아직 확인하지 못한 항목:

- 실제 Android 기기 설치 및 화면 동작 확인
- 실제 H200/D230 연결 상태에서 목록 조회·다운로드·오디오·재생 확인

## 개발환경 구성

이 프로젝트의 Android 모듈은 JDK 17, Android SDK Platform 35, Android SDK Build-Tools 35, Android SDK Platform-Tools, Python 3.13이 필요합니다. Python 3.13은 Android용 `pycryptodome` wheel과 호환되며 Chaquopy가 H200 통신 모듈을 APK에 포함할 때 사용합니다. Gradle은 저장소에 포함된 `./gradlew` Wrapper를 사용하므로 별도 Gradle 설치는 필요하지 않습니다.

### Ubuntu 패키지

```bash
sudo apt update
sudo apt install -y openjdk-17-jdk wget unzip
```

확인:

```bash
java -version
```

### Android용 Python 3.13

Chaquopy가 `pytapo`의 암호화 의존성을 Android APK에 넣을 수 있도록 Python 3.13을 사용합니다. `uv`가 없다면 먼저 설치합니다.

```bash
curl -LsSf https://astral.sh/uv/install.sh | sh
source "$HOME/.local/bin/env"
uv python install 3.13
python3.13 --version
```

이미 `uv`가 설치되어 있으면 다음만 실행해도 됩니다.

```bash
uv python install 3.13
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

직접 연결이나 MP4 변환에 실패하면 다음 명령으로 앱 오류 로그를 확인합니다.

```bash
adb logcat -s H200
```

현재 모듈 설정은 `compileSdk 35`, `minSdk 29`, `targetSdk 35`, Java/Kotlin 17입니다.

## Android 앱에서 H200 직접 연결

상단에는 H200 주소를 노출하지 않습니다. 상단 ⚙ 버튼의 `H200 직접 연결 설정` 창에서 다음 값을 입력합니다.

- H200 주소: LAN IP 또는 Tailscale을 통해 접근 가능한 주소. `http://`와 포트 번호는 붙이지 않습니다.

예:

```text
172.25.0.6
```

- Tapo 사용자 이름: 보통 `admin`
- H200/카메라 계정 비밀번호: Tapo 앱에서 설정한 Camera Account 비밀번호
- Tapo cloud 비밀번호: cloud 계정 비밀번호. H200 계정 비밀번호와 같으면 비워도 됩니다.

`연결 확인 및 조회`를 누르면 앱이 다음 작업을 한 번에 수행합니다.

1. 입력한 주소로 H200 인증
2. H200에 페어링된 카메라 조회
3. D230/doorbell 카메라 선택 및 `device_id` 자동 저장
4. 선택한 날짜의 녹화 목록 조회

Tailscale은 일반 LAN 브로드캐스트가 전달되지 않으므로 자동 H200 검색이 동작하지 않을 수 있습니다. 이 경우 H200이 있는 LAN 주소 또는 subnet router를 통해 접근 가능한 주소를 직접 입력해야 합니다. Android 기기에서 해당 주소의 H200 포트에 연결할 수 있어야 합니다.

연결이 성공하면 앱 상단에는 주소 대신 연결 상태와 선택된 카메라 정보만 표시합니다.

- `device_id`는 직접 입력하지 않습니다. 연결 확인 과정에서 paired camera 목록을 읽어 자동 선택·저장합니다.

목록 항목을 누르면 H200 media stream을 받아 MP4로 변환한 뒤 재생합니다.

앱은 설정값을 Android 앱 전용 내부 설정에 저장합니다. APK나 설정 백업을 다른 사람과 공유하지 마세요.

## 현재 직접 연결 경계

현재 Android 앱은 PC Web API 대신 Chaquopy Python 브리지와 `pytapo`를 사용합니다.

| 동작 | 요청 | 응답/용도 |
| --- | --- | --- |
| H200 로그인 | `pytapo.Tapo(host, user, password, cloud_password)` | H200 세션 생성 |
| 연결 확인·카메라 자동 선택 | H200 paired camera API | 인증 성공 여부, 카메라 수, 선택된 D230 `device_id` 반환 |
| 카메라 선택 | H200 paired camera API | D230 `device_id` 또는 D230/doorbell 우선 선택 |
| 날짜 조회 | `searchDateWithVideo` | 녹화가 존재하는 날짜 확인 |
| 영상 목록 | `searchVideoWithUTC` | 시작 시각·종료 시각·재생 길이 반환 |
| 녹화 수신 | H200 media stream port 8800 | window size 100으로 MPEG-TS 영상과 G.711 오디오를 앱 내부 cache에 임시 저장 |
| MP4 변환 | Android MediaCodec/MediaMuxer + Media3 fallback | G.711 오디오를 AAC로 인코딩해 H.264와 MP4로 합성하고, 실패 시 Media3·비디오 전용 fallback |

직접 다운로드와 MP4 변환 코드는 추가했지만, 실제 H200/D230 장비와 Android 기기에서의 코덱·네트워크 동작은 아직 확인하지 못했습니다.

## 다음 작업

1. JDK 17, Android SDK, Python 3.13을 준비하고 `assembleDebug`로 APK 생성
2. APK를 Android 기기에 설치하고 H200 주소·계정을 입력해 직접 목록 조회 확인
3. 실제 H200/D230에서 직접 다운로드와 오디오 포함 MP4 생성 확인
4. 실제 기기에서 캐시 재생·MediaStore 저장·화면 회전 확인
5. H200 계정·cloud 비밀번호의 연결 확인 버튼 추가
6. 같은 네트워크에서 H200 주소 자동 검색
7. H200에 연결된 카메라 목록을 조회해 D230 카메라 자동 선택
8. 선택된 D230 `device_id` 자동 저장 및 재연결 시 재사용

## 작업 체크포인트

### 1차 목표 완료

1차 목표 당시 서버 연결본은 `85aedcb` 커밋으로 고정해 보관했습니다.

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

현재는 직접 목록 조회와 다운로드·MP4 변환 경로까지 구현했습니다. 실제 H200/D230에서 네트워크·오디오·재생을 확인한 뒤, 남은 오류와 중복 저장 처리를 보강합니다.

실제 H200 연결 테스트는 Android 기기와 H200이 같은 LAN에 있을 때 먼저 진행하세요. 현재 직접 연결 경로에는 PC Web UI가 필요하지 않습니다.
