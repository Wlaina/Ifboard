/**
 * Ifboard 剪贴板中转（Cloudflare Workers + Durable Objects）
 *
 * 只转发密文：客户端用配对码派生的 enc 钥匙加密（与 WebDAV 中转同一个信封格式），
 * 这里既看不到内容，也拿不到钥匙。
 *
 *   room = hex(HMAC(root, "room"))        64 位十六进制，同一配对码的设备进同一个房间
 *   GET /v1/<room>?dev=<设备 id>   (Upgrade: websocket)
 *
 * 协议（WebSocket）：
 *   · 二进制帧：一条加密后的剪贴板消息。转发给房间里的其他设备，并按发送设备保存最后一条，
 *     新连上的设备会先收到各设备 30 分钟内的最后一条（iPhone 键盘弹出时靠这个补收）。
 *   · 补发完毕后发一个文本帧 "replayed"，客户端据此区分「旧内容补发」和「实时内容」。
 *   · 客户端发文本 "sync"：重新补发一遍并以 "replayed" 结束（弹出键盘时用来补收，顺带检验连接是否还活着）。
 *   · 文本帧 "ping" → "pong"：保活，由运行时直接应答，不唤醒 Durable Object、不计费。
 */

const ROOM_RE = /^[0-9a-f]{64}$/;
const DEV_RE = /^[0-9A-Za-z_-]{1,64}$/;
const MAX_MSG = 1024 * 1024;        // 单条上限 1 MiB；更大的内容走局域网或 WebDAV
const KEEP_MS = 30 * 60 * 1000;     // 与客户端 FRESH_MS 一致
const MAX_PEERS = 16;               // 一个房间最多同时在线的连接数

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname === "/" || url.pathname === "/health") {
      return new Response("ifboard relay ok\n", { headers: { "content-type": "text/plain" } });
    }
    const m = url.pathname.match(/^\/v1\/([^/]+)$/);
    if (!m || !ROOM_RE.test(m[1])) return new Response("not found", { status: 404 });
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return new Response("expected websocket", { status: 426 });
    }
    const dev = url.searchParams.get("dev") ?? "";
    if (!DEV_RE.test(dev)) return new Response("bad dev", { status: 400 });

    const stub = env.ROOMS.get(env.ROOMS.idFromName(m[1]));
    return stub.fetch(request);
  },
};

export class Room {
  constructor(ctx, env) {
    this.ctx = ctx;
    this.sql = ctx.storage.sql;
    this.sql.exec(
      "CREATE TABLE IF NOT EXISTS last (dev TEXT PRIMARY KEY, ts INTEGER NOT NULL, data BLOB NOT NULL)"
    );
    // 保活由运行时直接应答，不唤醒对象
    ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair("ping", "pong"));
  }

  async fetch(request) {
    const dev = new URL(request.url).searchParams.get("dev");
    const open = this.ctx.getWebSockets();
    // 同一设备重连时，踢掉旧连接
    for (const ws of this.ctx.getWebSockets(dev)) {
      try { ws.close(4000, "replaced"); } catch {}
    }
    if (open.length >= MAX_PEERS) return new Response("room full", { status: 429 });

    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    this.ctx.acceptWebSocket(server, [dev]);
    server.serializeAttachment({ dev });

    this.replay(server, dev);
    return new Response(null, { status: 101, webSocket: client });
  }

  /** 补发其他设备 30 分钟内的最后一条，以 "replayed" 结束：之后收到的都是实时内容 */
  replay(ws, dev) {
    const cutoff = Date.now() - KEEP_MS;
    this.sql.exec("DELETE FROM last WHERE ts < ?", cutoff);
    const rows = this.sql.exec("SELECT data FROM last WHERE dev != ? ORDER BY ts", dev).toArray();
    for (const r of rows) ws.send(r.data);
    ws.send("replayed");
  }

  async webSocketMessage(ws, msg) {
    if (typeof msg === "string") {
      // ping 已由运行时直接应答；这里只处理 "sync"
      if (msg === "sync") {
        const { dev } = ws.deserializeAttachment() ?? {};
        if (dev) this.replay(ws, dev);
      }
      return;
    }
    if (msg.byteLength === 0 || msg.byteLength > MAX_MSG) {
      ws.close(1009, "too big");
      return;
    }
    const { dev } = ws.deserializeAttachment() ?? {};
    if (!dev) return;
    this.sql.exec(
      "INSERT INTO last (dev, ts, data) VALUES (?, ?, ?) ON CONFLICT(dev) DO UPDATE SET ts = excluded.ts, data = excluded.data",
      dev, Date.now(), msg
    );
    for (const peer of this.ctx.getWebSockets()) {
      if (peer === ws) continue;
      try { peer.send(msg); } catch {}
    }
  }

  async webSocketClose(ws, code, reason) {
    try { ws.close(code === 1005 ? 1000 : code, reason); } catch {}
  }

  async webSocketError(ws) {
    try { ws.close(1011, "error"); } catch {}
  }
}
