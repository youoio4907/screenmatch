# ScreenMatch Lab — Android code, models and datasets

화면 캡처 → 이미지 검색 → 한국어·영어 OCR → 브랜드·도메인 비교를 수행하는 안드로이드 실험용 앱입니다. 공개한 **v0.8.0 APK에 대응하는 코드·모델·학습 데이터**를 제공합니다.

## 다운로드

- [v0.8.0 APK](https://github.com/youoio4907/screenmatch/releases/download/v0.8.0/ScreenMatch-0.8.0.apk)
- [전체 소스 묶음](https://github.com/youoio4907/screenmatch/releases/download/v0.8.0/ScreenMatch-0.8.0-source.zip)
- [모델·체크포인트 묶음](https://github.com/youoio4907/screenmatch/releases/download/v0.8.0/ScreenMatch-0.8.0-models.zip)
- [데이터셋·로고 주석 묶음](https://github.com/youoio4907/screenmatch/releases/download/v0.8.0/ScreenMatch-0.8.0-datasets.zip)
- [모든 릴리스 파일](https://github.com/youoio4907/screenmatch/releases/tag/v0.8.0)

## 공개 자료

| 자료 | 위치 |
|---|---|
| Android 앱·테스트·Gradle 빌드 | [android-screenmatch](android-screenmatch) |
| ONNX 모델 3개·검색 DB·기준 이미지 | [앱 assets](android-screenmatch/app/src/main/assets) |
| 모델 설명·원본 체크포인트 위치 | [models](models) |
| 학습·검증·테스트 이미지와 메타데이터 | [datasets](datasets) |
| 로고 바운딩박스 주석 | [logo_annotations.json](outputs/yolo_logo_comparison_2026-11-29/package/logo_annotations.json) |
| 학습·증류·내보내기 코드 안내 | [training](training) |
| 소스 복원·빌드·데이터 검증 기록 | [publication](publication) |

큰 학습 체크포인트는 공개 릴리스의 전체 소스 ZIP에 포함됩니다. `tools/fetch_release_files.py`가 해시를 확인해 복원합니다. 앱 빌드에 필요한 ONNX·검색 DB·이미지는 저장소에 포함됩니다. 선택 사항인 VisualPhishNet 교사 모델은 분할 파일로 공개했으며 `python3 tools/fetch_visualphishnet_teacher.py`로 다운로드·검증·복원할 수 있습니다.

데이터는 70장 기본 묶음과 이를 포함한 140장 확장 묶음입니다. **중복을 제외한 원본 이미지는 140장**이며, 학습·검증·테스트 구분과 이미지 바이트는 보존했습니다. 웹페이지 메타데이터의 임시 세션 값은 공개본에서 정리했습니다. 웹사이트 이미지·문구·상표의 기존 권리와 구성요소별 라이선스는 그대로 유지합니다.

## 빌드

JDK 17 이상과 Android SDK Platform 35를 설치하고 SDK 위치를 `ANDROID_HOME` 또는 `android-screenmatch/local.properties`에 지정하세요.

```bash
git clone https://github.com/youoio4907/screenmatch.git
cd screenmatch
python3 tools/fetch_release_files.py  # 학습 체크포인트 복원 (앱 빌드만 할 때는 생략 가능)
python3 tools/verify_publication.py
cd android-screenmatch
./gradlew assembleDebug testDebugUnitTest
```

APK는 `android-screenmatch/app/build/outputs/apk/debug/app-debug.apk`에 생성됩니다. ONNX 모델·검색 DB·OCR 의존성이 포함되며 분석 서버나 API 키가 필요하지 않습니다. 최초 Gradle 빌드에는 의존성 다운로드가 필요합니다. 직접 빌드한 앱은 본인 환경의 debug 키로 서명되므로 배포 APK와 서명이 다를 수 있습니다. 서명키는 저장소에 포함하지 않습니다.

## 앱 기능

- YOLO 로고 탐지 + 로고 검색 / VisualPhishNet 증류 학생 모델 선택.
- OCR 범위: 전체, 상·하단, 주소창 예시, 직접 조절. 설정 변경은 다음 검사부터 적용.
- 수동 검사, 앱 내 브라우저 페이지 이동 후 자동 검사, Chrome·삼성 인터넷의 백그라운드 주기 검사.
- 4초 무음 결과 말풍선. 모델 세션·DB는 같은 앱 프로세스에서 재사용.

Android 8.0(API 26) 이상, ARM64 / x86_64. APK는 개발용 서명이며 기존 0.7.0과 같은 앱 ID·서명입니다. 외부 브라우저 검사는 사용정보 접근·다른 앱 위 표시·화면 공유 동의가 필요합니다. 5초마다 검사 가능 여부를 확인하고 분석·말풍선 표시 중이면 건너뜁니다. 화면을 끄거나 잠그면 다시 시작해야 합니다.

## 검증과 범위

공개용 소스를 다시 빌드하고 JVM 테스트 26개를 통과했습니다. 공개 APK의 모델·DB·리소스를 비교했고, 앱 DEX의 디코딩된 코드도 일치했습니다. 재빌드 DEX의 클래스별 체크섬 메타데이터 차이는 [검증 기록](publication/build-verification.json)에 남겼습니다. 기존 v0.8.0 검증 기록은 Android 테스트 15개 통과를 포함합니다. 이번 공개 작업에서 모델을 재학습하거나 APK를 교체하지 않았습니다.

데이터는 공개 정상 웹사이트의 브랜드 식별용 화면이며 실제 피싱 데이터가 아닙니다. ‘등록 도메인 일치’가 사이트 안전성을 보장하지 않습니다. 실물 휴대폰·삼성 인터넷 실앱은 미검증입니다. 상세 사용법은 [앱 설명](android-screenmatch/README.md), 데이터 한계는 [데이터 설명](datasets/README.md), 외부 구성요소 고지는 [NOTICE.txt](NOTICE.txt)를 참고하세요.
