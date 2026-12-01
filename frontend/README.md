# FileInNOut Frontend

FileInNOut Frontend는 FileInNOut Drive의 Vue 3/Vite 기반 웹 클라이언트입니다. 파일 드라이브, 비밀 폴더/비밀 공간, 미디어/사진첩, 공유 저장소, 실시간 팀 채팅, 관리자 화면을 제공합니다.

## 주요 화면

- 로그인, 회원가입, OAuth 콜백 처리
- 파일 드라이브, 즐겨찾기, 최근 파일, 휴지통, 공유 파일 화면
- 파일 업로드, 다운로드, 이동, 이름 변경, 잠금, 다운로드 링크 및 그룹 공유 관리
- 비밀 폴더/비밀 공간, 미디어 스트리밍, 사진첩 라이브러리
- 공유 저장소, 실시간 팀 채팅 및 SSE 알림
- 관리자 대시보드, 사용자 관리, 저장소/전송량/암호화 마이그레이션 화면
- Legup 미니게임과 정적 public asset

## 기술 스택

| 영역 | 기술 |
| --- | --- |
| App | Vue 3, Vite, Vue Router, Pinia |
| Test | Vitest, Playwright, happy-dom |
| Realtime | STOMP, SockJS |
| Network | Axios interceptor, SSE/EventSource |
| Style | Tailwind CSS, feature CSS files, Font Awesome classes |
| Format | Prettier (`npm run format` / `npm run format:check`) |

## 로컬 실행

```powershell
cd frontend
npm install
npm.cmd run dev
```

기본 개발 서버는 Vite 설정을 따릅니다. 백엔드 API 주소는 환경 변수 또는 `src/utils/backendUrl.js` 경로의 설정을 확인합니다.

## 빌드

```powershell
cd frontend
npm.cmd run build
```

빌드 결과는 `frontend/dist`에 생성됩니다. 운영 배포 이미지는 현재 프로젝트 코드 기준으로 다시 빌드해야 하며, 예전 `lumisia/frontend:latest` 이미지를 재사용하지 않습니다.

## 테스트 및 포맷 검사

전체 unit test:

```powershell
cd frontend
npm.cmd run test:unit
```

핵심 정적 검증 및 포맷 검사:

```powershell
cd frontend
npm.cmd run format:check
npm.cmd run test:public-assets
npm.cmd run test:chat-room-ui
```

E2E test:

```powershell
cd frontend
npm.cmd run test:e2e
```

Playwright는 실제 backend 또는 mock 가능한 테스트 환경이 필요합니다. 로그인, 업로드, 다운로드, 공유, 관리자 화면은 별도 fixture와 테스트 계정 준비가 필요합니다.

## 디렉터리 구조

```text
frontend/
|-- src/api/                    backend API wrapper
|-- src/components/             shared UI components
|-- src/stores/                 Pinia state stores
|-- src/views/dashboard/        drive/media/photos/admin dashboard views
|-- src/legup/                  game views and sockets
|-- public/                     static assets served as-is
|-- scripts/                    local verification scripts
```

## 개발 규칙

- Vue 컴포넌트는 `<script setup>`(Composition API)을 사용합니다.
- 새 composable 또는 pure service를 추가하면 같은 폴더에 `*.test.js`를 함께 추가합니다.
- 코드 포맷은 `frontend/.prettierrc.json` 및 루트 `.editorconfig` 기준(`LF`, UTF-8)을 따릅니다.

## public asset 주의사항

`frontend/public` 아래 파일은 Vite 번들 분석 밖에서 그대로 배포됩니다. Next.js 빌드 산출물, 중복 정적 파일, 출처가 불명확한 asset은 직접 넣지 말고 소스 기반 재빌드 또는 별도 asset package로 관리합니다.

## 운영 배포 주의사항

- Kubernetes 배포 source of truth는 `devops/Helm`입니다.
- frontend image tag는 `latest`가 아니라 명시 tag 또는 digest를 사용합니다.
- API, WebSocket, SSE origin은 운영 환경 변수로 명시합니다.
- CORS origin은 backend의 `APP_CORS_ALLOWED_ORIGIN_PATTERNS` allowlist와 맞춰야 합니다.
