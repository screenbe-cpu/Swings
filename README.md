# Swings Lab — 골프 스윙 자동 슬로모션 검증용 테스트 앱

갤럭시(Android) 스마트폰 후면(Down-the-Line) 촬영 환경에서 아래 3가지 핵심 기술이 실제로 동작하는지 검증하기 위한 테스트 앱입니다.

1. **카메라 고속촬영 진단 (`진단` 버튼)**
   - 서드파티 앱(Camera2 API)에 실제로 열려 있는 `120fps / 240fps` 고속 촬영 해상도·FPS 범위, 수동 셔터스피드/ISO 지원 여부를 스캔하고 복사 가능한 리포트로 보여줍니다.
2. **수동 고속 셔터 + 슬로모션 링 버퍼 녹화**
   - `Auto / 1/500 / 1/1000 / 1/2000 / 1/4000` 셔터스피드를 실시간 전환하며 클럽 헤드 모션 블러를 비교할 수 있습니다.
   - 최근 ~5초 영상을 인메모리 H.264 링 버퍼에 상시 유지하다가 저장 시 **슬로모션 MP4 (`DCIM/SwingsTest/`)** 로 갤러리에 저장합니다.
3. **빈스윙 vs 본스윙 자동 감지 & 분리 저장**
   - 프리뷰 모션 상태머신(`IDLE -> READY -> SWING -> COOLDOWN`)과 마이크 타구음 임펄스 검출을 결합해:
     - 타구음 동반 시: `SHOT_...mp4` (본스윙)
     - 타구음 미검출 시: `PRACTICE_...mp4` (빈스윙)
   - 화면 하단 모션/타구음 실시간 게이지와 슬라이더로 연습장 소음에 맞춰 민감도를 즉시 튜닝할 수 있습니다.
4. **인앱 자동 업데이트 (`진단 → 업데이트 확인` / 실행 시 자동 확인)**
   - 앱 실행 시 GitHub Releases의 `version.json`을 확인해 새 빌드가 있으면 앱 안에서 바로 APK를 다운로드·설치할 수 있습니다. (동일 서명 키 캐싱 적용)

---

## GitHub에 올리고 APK 자동 빌드받기

현재 PC에 JDK/Android SDK가 없어도, 포함된 GitHub Actions 워크플로우(`.github/workflows/build-apk.yml`)가 `main` 브랜치 푸시 시 자동으로 테스트 실행 및 Debug APK를 빌드합니다.

```bash
# 1. Git 사용자 정보 설정 (최초 1회)
git config user.name "Your Name"
git config user.email "you@example.com"

# 2. 커밋 및 GitHub 원격 저장소 연결
git add .
git commit -m "Initial Swings Lab test app"
git remote add origin https://github.com/<아이디>/<저장소>.git
git push -u origin main
```

푸시 후 GitHub 저장소의 **Actions** 탭 → **Build SwingsLab APK** 워크플로우 완료 → 하단 **Artifacts**에서 `SwingsLab-debug-apk`를 다운로드해 갤럭시 폰에 설치하세요.

---

## 갤럭시 현장 테스트 체크리스트

1. **지원 FPS 확인**: 앱 실행 후 우측 상단 `진단` 버튼을 눌러 `High-Speed Video Sizes`에 `120` / `240`fps가 잡히는지 확인합니다. (`리포트 복사`로 공유 가능)
2. **모션 블러 테스트**: 밝은 실외/조명에서 셔터를 `Auto` → `1/1000` → `1/2000`으로 바꿔가며 `수동 5초 저장` 후 갤러리(`DCIM/SwingsTest`)에서 클럽 헤드 선명도를 비교합니다.
3. **빈스윙/본스윙 분리 테스트**: 삼각대에 뒤쪽 각도로 거치하고, 먼저 빈스윙 2회 → 실제 샷 2회를 친 뒤 `본 N | 빈 M` 카운터와 저장된 파일명(`SHOT_` / `PRACTICE_`)이 맞는지 확인합니다.
   - 빈스윙이 감지가 안 되면 **모션 슬라이더**를 낮추고,
   - 빈스윙 바람소리가 본스윙으로 잡히면 **타구음 슬라이더**를 높여 보세요.
