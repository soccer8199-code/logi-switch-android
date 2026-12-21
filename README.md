# LogiSwitch for Android

Logitech MX Master 4 및 로지텍 기기·외부 블루투스 키보드(한무무 등)를 안드로이드에서 **Logi Options+ 스타일의 직관적인 한국어 UI**로 제어하는 비루팅 앱입니다. (`minSdk 24 / targetSdk 34`)

## 주요 기능 (v0.3.0)
1. **Logi Options+ 스타일 다크 모던 UI (Jetpack Compose)**
   - **기기 (Devices):** `InputManager` + Bluetooth GATT/ACL/`isConnected()` 기반 **실시간 연결 마우스·키보드 자동 감지** (비입력 BT 기기 자동 필터링, 연결됨/미연결 명확 구분), MX Master 4 히어로 카드 + 1·2·3 Easy-Switch 원탭 전환, 한무무 키보드 따라가기 & 로지텍 키보드 동시 전환 토글
   - **버튼 (Buttons):** MX Master 4 인터랙티브 도식 핫스팟 핀 + ModalBottomSheet 원탭 리매핑 + 기타 버튼 자동 감지
   - **설정 · 진단 (Settings & Diagnostics):** GitHub Releases 기반 인앱 1탭 자동 업데이트(SHA-256 검증), 채널 이름 편집, 고급 진단(BLE GATT / USB-C Bolt / 실시간 버튼 코드 모니터 / 1탭 복사) 아코디언
2. **HID++ 2.0 프로토콜 엔진 (`:engine`)**
   - Short(0x10) / Long(0x11) 패킷 코덱 및 `CHANGE_HOST (0x1814)` / `HOSTS_INFO (0x1815)` 동적 탐색
   - BLE 직결 & USB-C Logi Bolt / Unifying 수신기 듀얼 트랜스포트 지원

## 빌드 및 테스트
```bash
gradle :engine:test :app:testDebugUnitTest :app:assembleDebug --no-daemon
```
릴리즈 서명은 로컬 `keystore.properties` (Git 추적 제외)를 통해 적용됩니다.
