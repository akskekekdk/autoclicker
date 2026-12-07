// 매크로 번호 공유용 Cloudflare Worker.
//  POST /        본문 = 매크로 코드(텍스트)  → 6자리 번호(텍스트) 응답. 7일 뒤 자동 삭제.
//  GET  /<번호>  → 저장된 매크로 코드(텍스트), 없거나 만료되면 404.
// KV 네임스페이스를 변수 이름 MACROS 로 연결해야 한다 (README 참고).
const TTL_SEC = 7 * 24 * 3600;
const MAX_BYTES = 512 * 1024;

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const headers = { "content-type": "text/plain; charset=utf-8", "access-control-allow-origin": "*" };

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
