# 매크로 번호 서버 (Cloudflare Worker) 설치

무료 계정으로 충분합니다. 한 번만 하면 됩니다.

1. https://dash.cloudflare.com 에 가입/로그인.
2. 왼쪽 메뉴 **Workers & Pages → KV → Create a namespace** → 이름 `macros` 로 만든다.
3. **Workers & Pages → Create → Create Worker** → 이름 예: `uvm-macros` → Deploy.
4. 만든 Worker → **Edit code** → 안의 내용을 모두 지우고 `worker.js` 내용을 붙여 넣고 **Deploy**.
5. Worker → **Settings → Bindings → Add → KV namespace**
   - Variable name: `MACROS`  (대문자 그대로)
   - KV namespace: 2번에서 만든 `macros` → Save/Deploy.
6. Worker 주소(예: `https://uvm-macros.<계정>.workers.dev`)를 복사해 개발자(Claude)에게 알려주면 앱에 연결합니다.

동작 확인:
```
curl -X POST --data 'hello' https://uvm-macros.<계정>.workers.dev      # → 123456
curl https://uvm-macros.<계정>.workers.dev/123456                      # → hello
```
번호는 7일 뒤 자동으로 지워집니다.

허용 기기: `worker.js` 맨 위 `ALLOWED` 목록의 기기 ID만 사용할 수 있습니다(앱이 `X-Device-Id` 헤더로 보냄). 위 curl 테스트는 `-H "X-Device-Id: <허용된 ID>"` 를 붙여야 합니다. 고친 뒤에는 Worker를 다시 Deploy 하세요.
