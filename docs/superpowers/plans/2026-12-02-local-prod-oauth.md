# 로컬·운영 프론트의 운영 API 공동 사용 계획

로컬 프론트는 `https://localhost:5173`에서 Vite를 통해 운영 API를 호출한다. 운영 프론트는 `https://momentlink.org`에서 같은 API를 직접 호출한다. 두 환경에서 참가자 기능을 쓰고, 호스트 로그인과 Google Drive 연결을 마치면 시작한 프론트로 돌아오는 것이 목표다.

## 1. API와 S3 CORS

- [x] 작업 트리의 `SecurityConfig.kt`와 `infra/terraform/variables.tf` 변경을 사용한다. 둘 다 기존 로컬 주소를 유지하고 `https://momentlink.org`를 추가한 상태다. S3는 기존 서명 URL과 PUT/GET 규칙을 사용한다.

## 2. 로그인과 Drive 연결에 공통으로 쓸 주소 선택

프론트 저장소의 `vite.config.ts`는 개발 서버의 모든 `/api` 요청에 고정된 로컬 Origin을 붙인다. Google이 브라우저를 localhost의 `/api/...`로 돌려보낼 때도 Vite가 같은 값을 붙여 Spring에 전달한다. 운영 브라우저에서 API로 직접 이동하는 GET에는 Origin이 없을 수 있다.

- [x] 배포 Compose가 사용하는 `application-dev.yaml`에 `oauth.local-proxy-origin: https://localhost:5173`을 설정한다. 속성이 없는 프로필은 기존 리디렉션 설정을 그대로 사용한다.
- [x] 공통 주소 선택 함수 하나를 추가한다. 요청의 Origin과 설정한 로컬 Origin이 정확히 일치할 때만 로컬을 선택한다. 그 밖에는 각 기능의 기존 설정 URL을 사용한다. 로컬일 때는 URI 빌더로 **설정된 URL의 경로와 쿼리를 보존하고** scheme·host·port만 **설정된 로컬 Origin**의 값으로 교체한다. 요청 헤더를 URL에 삽입하지 않는다.
- [x] 이 선택은 응답 목적지 결정에만 사용한다. 콜백에서 코드 교환 전 수행하는 기존 `state`·쿠키 일치 검사, 만료 검사, 일회 소비는 계속 적용한다. 저장하는 값과 쿠키 경로가 같으므로 테이블 변경이 필요 없다.

| 브라우저에서 시작한 곳 | Google 로그인 콜백 | 로그인 완료 화면 |
|---|---|---|
| 로컬 Vite | `https://localhost:5173/api/v1/auth/callback/google` | `https://localhost:5173/oauth/callback` |
| 운영 프론트 | `https://api.momentlink.org/api/v1/auth/callback/google` | `https://momentlink.org/oauth/callback` |

## 3. 코드 연결

| 기능 | 변경 지점 | 적용할 동작 |
|---|---|---|
| 호스트 로그인 | `AuthController` → `AuthService` → `OAuthLoginClient` / `GoogleOAuthLoginClient` | 시작 요청과 콜백 요청에서 각각 환경을 판별한다. 인가 URL 생성과 코드 교환에 같은 환경의 `redirect_uri`를 사용한다. 컨트롤러는 성공과 실패 모두 해당 프론트의 `/oauth/callback`으로 보낸다. |
| Drive 연결 | `StorageController` / `StorageCallbackController` → `StorageService` → `GoogleDriveOAuthClient` | 연결 URL 발급과 코드 교환에 같은 환경의 `/api/v1/storage/callback/google-drive` 주소를 사용한다. 유효한 state를 확인한 뒤에는 해당 프론트의 결과 화면에 기존 `eventId`, `result`, `error`를 전달한다. 잘못된 state는 기존처럼 400으로 처리한다. |

컨트롤러에서 요청마다 Origin을 한 번 읽고, 선택한 환경을 서비스와 Google 클라이언트에 전달한다. Google 클라이언트는 현재 읽고 있는 콜백 설정값에 공통 주소 선택 함수를 적용한다.

## 4. 배포 설정과 완료 기준

- [ ] Google Cloud에 위 표의 로그인 콜백 두 개를 등록하고 Drive 콜백도 같은 두 호스트로 등록한다. 해당 OAuth 클라이언트에서 등록값을 확인한다.
- [ ] GitHub `production` 환경의 `APP_ENV`에서 `GOOGLE_REDIRECT_URI`와 `GOOGLE_DRIVE_REDIRECT_URI`는 운영 API 주소로, `FRONTEND_REDIRECT_URL`은 `https://momentlink.org/oauth/callback`으로 설정한다. `FRONTEND_STORAGE_REDIRECT_URL`은 운영에 존재하는 경로를 사용한다. 현재 프론트에는 Drive 연결 전용 화면이 없어 이 계획에서는 `https://momentlink.org/host/events`를 복귀 경로로 가정한다. `FRONTEND_URL`은 공유 링크용이며 별도로 운영 프론트 주소를 사용한다. 이 값들은 이미 Compose가 전달한다.
- [x] `./gradlew --offline :moment-link-api:test` 24개 통과. 두 기능에서 인가 요청과 코드 교환의 콜백 주소 일치, 성공·동의 거부 시 복귀 주소, state 검증 실패 시 코드 교환 중단을 확인했다. 기존 로그인 state 저장소 테스트에서 쿠키 누락·불일치 및 재사용 거부도 확인했다. 모의 AWS provider를 사용한 Terraform 테스트 3개도 통과했다.
- [ ] API 배포와 Terraform plan 확인·S3 CORS 적용 후 두 Origin으로 API와 S3의 preflight를 확인한다. 브라우저에서는 각 환경에서 참가자 세션·사진 업로드·다운로드, 호스트 로그인 직후 토큰 갱신까지 확인한다. Drive는 각 환경의 인증된 브라우저에서 연결 API가 돌려준 `authorizationUrl`로 이동한 뒤 복귀 주소와 연결 상태 조회 결과를 확인한다.
