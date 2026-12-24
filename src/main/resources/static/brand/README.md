# CSLetter 로고

인디고 둥근 사각형 안에 흰 `c`와 연보라 점을 둔 "c." 마크입니다. 기존 사이트·메일 헤더의 텍스트 마크를 도형으로 다시 그렸습니다.

| 색 | 값 | 쓰임 |
|---|---|---|
| 인디고 | `#5754df` | 배경 (`--accent`, `theme-color`) |
| 흰색 | `#ffffff` | `c` |
| 연보라 | `#c1bfff` | 점 |
| 잉크 | `#202332` | 워드마크 글자 (`--ink`) |

## 파일

| 파일 | 크기 | 용도 |
|---|---|---|
| `logo-mark.svg` | 64×64 원본 | 마크 원본. 사이트 헤더, 문서 |
| `logo-mark-square.svg` | 64×64 원본 | 모서리 없는 정사각형. 운영체제·서비스가 모서리를 자르는 곳(앱 아이콘, SNS 프로필) |
| `logo-lockup.svg` | 134×36 원본 | 마크 + "CSLetter" 워드마크 |
| `../favicon.ico` | 16·32·48 | 브라우저 기본 파비콘. 브라우저가 `/favicon.ico`로 찾으므로 `static/` 바로 아래에 둡니다 |
| `favicon-16.png`, `favicon-32.png` | 16, 32 | `<link rel="icon">` |
| `apple-touch-icon.png` | 180 | iOS 홈 화면 |
| `logo-mark-192.png`, `logo-mark-512.png` | 192, 512 | 웹 앱 매니페스트, OG·프로필 이미지 |
| `og-image.png` | 1200×630 | 링크 미리보기(카카오톡, 슬랙 등) |
| `logo-lockup@2x.png`, `@3x.png` | 268×72, 402×108 | 메일 헤더 (`width="134" height="36"`로 표시) |

`logo-lockup.svg`의 글자는 시스템 폰트(-apple-system 등)로 그립니다. 환경마다 모양이 조금 다를 수 있으니 메일·외부 공유에는 PNG를 쓰세요. PNG는 macOS의 Chrome 헤드리스로 SVG를 렌더링해 만들었습니다.

## 쓰는 곳

- 모든 공개 페이지 `<head>`: 파비콘(`/favicon.ico`, `logo-mark.svg`)과 `apple-touch-icon.png`
- 사이트 헤더 `.brand-symbol`: `logo-mark.svg`
- 메일 헤더 `email/layout.html`: `https://csletter.hyungyu.dev/brand/logo-lockup@2x.png`. 메일 앱이 이미지를 막으면 `alt`의 "CSLetter" 글자가 보입니다.
- 로그인 없이 열리도록 `SecurityConfig`에서 `/favicon.ico`, `/brand/**`를 허용합니다.
