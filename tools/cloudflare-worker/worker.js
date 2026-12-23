// 매크로 번호 공유용 Cloudflare Worker.
//  POST /        본문 = 매크로 코드(텍스트)  → 6자리 번호(텍스트) 응답. 7일 뒤 자동 삭제.
//  GET  /<번호>  → 저장된 매크로 코드(텍스트), 없거나 만료되면 404.
// KV 네임스페이스를 변수 이름 MACROS 로 연결해야 한다 (README 참고).
// 번호 서버를 쓸 수 있는 기기 ID. 앱의 승인 목록(allowlist.json)과는 별개로 관리한다.
// 관리 방법 1) Cloudflare Worker → Settings → Variables 에 ALLOWED_IDS = "id1,id2,id3" 를 넣으면 그 목록을 쓴다 (코드 수정 불필요).
// 관리 방법 2) 변수를 안 넣으면 아래 기본 목록을 쓴다.
const DEFAULT_ALLOWED = new Set([
  "fe9a48b2bf8e95c9",
  "274c26728bb3f437",
  "afaae1595ec32345",
  "ebbca103673817fd",
]);
const TTL_SEC = 7 * 24 * 3600;
const MAX_BYTES = 512 * 1024;

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const headers = { "content-type": "text/plain; charset=utf-8", "access-control-allow-origin": "*", "access-control-allow-headers": "X-Device-Id" };

    // 승인된 기기만 사용 (앱이 X-Device-Id 헤더로 보낸다)
    const id = request.headers.get("X-Device-Id") || "";
    const allowed = env.ALLOWED_IDS
      ? new Set(env.ALLOWED_IDS.split(",").map((x) => x.trim()).filter(Boolean))
      : DEFAULT_ALLOWED;
    if (!allowed.has(id)) return new Response("forbidden", { status: 403, headers });

    if (request.method === "GET") {
      const key = url.pathname.slice(1);
      if (!/^\d{6}$/.test(key)) return new Response("not found", { status: 404, headers });
      const value = await env.MACROS.get(key);
      return value === null
        ? new Response("not found", { status: 404, headers })
        : new Response(value, { status: 200, headers });
    }

    if (request.method === "POST") {
      const body = await request.text();
      if (!body.trim() || body.length > MAX_BYTES) return new Response("bad request", { status: 400, headers });
      // 안 겹치는 6자리 번호를 뽑는다
      for (let i = 0; i < 20; i++) {
        const n = String(100000 + Math.floor(Math.random() * 900000));
        if ((await env.MACROS.get(n)) === null) {
          await env.MACROS.put(n, body, { expirationTtl: TTL_SEC });
          return new Response(n, { status: 200, headers });
        }
      }
      return new Response("busy", { status: 503, headers });
    }

    return new Response("method not allowed", { status: 405, headers });
  },
};
