/**
 * Ifboard 云中转（Cloudflare Workers + Durable Objects）
 *
 * 只经手密文：客户端用配对码派生的钥匙在本机加密，这里既看不到内容，也拿不到钥匙。
 *
 *   room = hex(HMAC(root, "room"))        64 位十六进制，同一配对码的设备进同一个房间
 *
 * 一、剪贴板（WebSocket）  GET /v1/<room>?dev=<设备 id>   (Upgrade: websocket)
 *   · 二进制帧：一条加密后的剪贴板消息。转发给房间里的其他设备，并按发送设备保存最后一条，
 *     新连上的设备会先收到各设备 30 分钟内的最后一条（iPhone 键盘弹出时靠这个补收）。
 *   · 补发完毕后发一个文本帧 "replayed"，客户端据此区分「旧内容补发」和「实时内容」。
 *   · 客户端发文本 "sync"：重新补发一遍并以 "replayed" 结束（弹出键盘时用来补收，顺带检验连接是否还活着）。
 *   · 文本帧 "ping" → "pong"：保活，由运行时直接应答，不唤醒 Durable Object、不计费。
 *   · 文本帧 "files"：由服务端发出，表示有设备刚写入了文件存储，在线设备可以立刻拉一次。
 *
 * 二、文件存储（HTTPS，词库 / 设置同步用）
 *   请求头 Authorization: Bearer <token>，token = hex(HMAC(root, "token"))。
 *   房间第一次被访问时登记 SHA-256(token)，之后不符一律 401（服务端只存哈希）。
 *
 *   GET    /v1/<room>/f          → {files:[{id, ver, ts, size, meta}], used, quota}
 *   GET    /v1/<room>/f/<id>     → 内容；ETag: "<ver>"，X-Ifb-Ts，X-Ifb-Meta；If-None-Match 命中 → 304
 *   PUT    /v1/<room>/f/<id>     请求头 X-Ifb-Meta（必填）、If-Match（可选，"0" 表示必须不存在）→ {ver, ts}
 *   DELETE /v1/<room>/f/<id>     → 204
 *   DELETE /v1/<room>/f          清空本房间的全部文件 → 204
 *   可选请求头 X-Ifb-Dev：写入后通知 "files" 时跳过这台设备自己的连接。
 *
 *   id   = HMAC(store, 路径) 的前 32 位十六进制；meta = 加密后的 {路径, sha256, mtime, 设备}（base64）。
 *   内容 = 客户端 gzip 后再 AES-GCM 加密的密文。服务端看不到路径，也看不到内容。
 *
 * 三、跨网络传文件（HTTPS，鉴权同上；每个请求都要带 X-Ifb-Dev）
 *   PUT    /v1/<room>/x/<xid>/<n>   上传第 n 块密文（n 从 0 起，≤ 4 MiB + 64 字节；重传同一块会覆盖）
 *   GET    /v1/<room>/x/<xid>/p     发送方断点续传：{have:[已上传的块号]}
 *   POST   /v1/<room>/x/<xid>       上传完成。body = 加密清单；X-Ifb-To = 目标设备号（逗号分隔），
 *                                   X-Ifb-Chunks = 块数。缺块 409 {have}。之后向在线的目标设备发文本 "xfer <xid>"
 *   GET    /v1/<room>/x             本机待收：{xfers:[{xid, ts, chunks, size}], used, quota}
 *   GET    /v1/<room>/x/<xid>       取清单；GET …/<xid>/<n> 取第 n 块
 *   DELETE /v1/<room>/x/<xid>       目标设备：收完确认（所有目标都确认后删除）；发送方：撤回
 *   清理：上传完成后 7 天没人收完就删除；没传完的 24 小时后删除。
 *   xid = 32 位十六进制随机数；清单、块的加密格式见客户端（AAD "IFBX0" / "IFBX1:<xid>:<n>"），服务端看不到文件名和内容。
 */

const ROOM_RE = /^[0-9a-f]{64}$/;
const DEV_RE = /^[0-9A-Za-z_-]{1,64}$/;
const FILE_ID_RE = /^[0-9a-f]{32}$/;
const TOKEN_RE = /^Bearer ([0-9a-f]{64})$/;
const META_RE = /^[A-Za-z0-9+/=]{1,4096}$/;

const MAX_MSG = 1024 * 1024;        // 剪贴板单条上限 1 MiB；更大的内容走局域网或网盘
const KEEP_MS = 30 * 60 * 1000;     // 与客户端 FRESH_MS 一致
const MAX_PEERS = 16;               // 一个房间最多同时在线的连接数

const CHUNK = 1024 * 1024;          // 文件分块大小（DO 单行上限 8 MB，留足余量）
const MAX_FILE = 16 * 1024 * 1024;  // 单个文件上限
const QUOTA = 50 * 1024 * 1024;     // 每个房间文件合计上限
const DAY_MS = 24 * 60 * 60 * 1000;
const IDLE_MS = 180 * DAY_MS;       // 房间 180 天无人访问就整体删除

const XID_RE = /^[0-9a-f]{32}$/;
const X_CHUNK = 4 * 1024 * 1024 + 64;   // 传文件：一块密文上限（明文 4 MiB + 加密开销）
const X_MAX_CHUNKS = 25;                // 单个文件 ≤ 100 MiB
const X_QUOTA = 300 * 1024 * 1024;      // 房间里待收的传输合计上限
const X_MANIFEST = 64 * 1024;
const X_MAX_TO = 16;
const X_KEEP_MS = 7 * DAY_MS;           // 上传完成后最多保留 7 天
const X_PARTIAL_MS = DAY_MS;            // 没传完的最多保留 1 天

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname === "/" || url.pathname === "/health") {
      return new Response("ifboard relay ok\n", { headers: { "content-type": "text/plain" } });
    }
    const x = url.pathname.match(/^\/v1\/([0-9a-f]{64})\/x(?:\/([^/]+)(?:\/([^/]+))?)?$/);
    if (x) {
      if (x[2] !== undefined && !XID_RE.test(x[2])) return new Response("bad xid", { status: 400 });
      if (x[3] !== undefined && x[3] !== "p" && !/^\d{1,2}$/.test(x[3])) return new Response("bad chunk", { status: 400 });
      if (!TOKEN_RE.test(request.headers.get("Authorization") ?? "")) return new Response("unauthorized", { status: 401 });
      if (!DEV_RE.test(request.headers.get("X-Ifb-Dev") ?? "")) return new Response("bad dev", { status: 400 });
      const len = Number(request.headers.get("Content-Length") ?? "0");
      if (len > X_CHUNK) return new Response("too large", { status: 413 });
      return env.ROOMS.get(env.ROOMS.idFromName(x[1])).fetch(request);
    }

    const m = url.pathname.match(/^\/v1\/([^/]+)(\/f(?:\/([^/]+))?)?$/);
    if (!m || !ROOM_RE.test(m[1])) return new Response("not found", { status: 404 });
    const stub = env.ROOMS.get(env.ROOMS.idFromName(m[1]));

    if (m[2]) {
      if (m[3] !== undefined && !FILE_ID_RE.test(m[3])) return new Response("bad id", { status: 400 });
      if (!TOKEN_RE.test(request.headers.get("Authorization") ?? "")) {
        return new Response("unauthorized", { status: 401 });
      }
      const len = Number(request.headers.get("Content-Length") ?? "0");
      if (len > MAX_FILE) return new Response("too large", { status: 413 });
      return stub.fetch(request);
    }

    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return new Response("expected websocket", { status: 426 });
    }
    const dev = url.searchParams.get("dev") ?? "";
    if (!DEV_RE.test(dev)) return new Response("bad dev", { status: 400 });
    return stub.fetch(request);
  },
};

const json = (obj, status = 200) =>
  new Response(JSON.stringify(obj), { status, headers: { "content-type": "application/json" } });

async function sha256Hex(text) {
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  return [...new Uint8Array(d)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

/** 比较两个等长十六进制串，耗时与内容无关 */
function sameHex(a, b) {
  if (a.length !== b.length) return false;
  let x = 0;
  for (let i = 0; i < a.length; i++) x |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return x === 0;
}

export class Room {
  constructor(ctx, env) {
    this.ctx = ctx;
    this.sql = ctx.storage.sql;
    this.sql.exec(`
      CREATE TABLE IF NOT EXISTS last (dev TEXT PRIMARY KEY, ts INTEGER NOT NULL, data BLOB NOT NULL);
      CREATE TABLE IF NOT EXISTS kv (k TEXT PRIMARY KEY, v TEXT NOT NULL);
      CREATE TABLE IF NOT EXISTS files (
        id TEXT PRIMARY KEY, ver INTEGER NOT NULL, ts INTEGER NOT NULL,
        size INTEGER NOT NULL, meta TEXT NOT NULL, chunks INTEGER NOT NULL);
      CREATE TABLE IF NOT EXISTS chunks (id TEXT NOT NULL, n INTEGER NOT NULL, data BLOB NOT NULL, PRIMARY KEY (id, n));
      CREATE TABLE IF NOT EXISTS xfers (
        xid TEXT PRIMARY KEY, created INTEGER NOT NULL, sender TEXT NOT NULL, done INTEGER NOT NULL DEFAULT 0,
        finished INTEGER NOT NULL DEFAULT 0, chunks INTEGER NOT NULL DEFAULT 0, targets TEXT NOT NULL DEFAULT '',
        acked TEXT NOT NULL DEFAULT '', manifest BLOB);
      CREATE TABLE IF NOT EXISTS xparts (xid TEXT NOT NULL, n INTEGER NOT NULL, k INTEGER NOT NULL, data BLOB NOT NULL,
        PRIMARY KEY (xid, n, k));
    `);
    // 保活由运行时直接应答，不唤醒对象
    ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair("ping", "pong"));
  }

  async fetch(request) {
    const url = new URL(request.url);
    if (/^\/v1\/[0-9a-f]{64}\/f(\/|$)/.test(url.pathname)) return this.files(request, url);
    if (/^\/v1\/[0-9a-f]{64}\/x(\/|$)/.test(url.pathname)) return this.xfers(request, url);
    return this.connect(request, url);
  }

  // ───────────── 剪贴板 ─────────────

  connect(request, url) {
    const dev = url.searchParams.get("dev");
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

  // ───────────── 文件存储 ─────────────

  kvGet(k) {
    return this.sql.exec("SELECT v FROM kv WHERE k = ?", k).toArray()[0]?.v ?? null;
  }

  kvSet(k, v) {
    this.sql.exec("INSERT INTO kv (k, v) VALUES (?, ?) ON CONFLICT(k) DO UPDATE SET v = excluded.v", k, v);
  }

  /** 首次访问登记口令哈希；之后必须一致 */
  async authorize(request) {
    const token = (request.headers.get("Authorization") ?? "").match(TOKEN_RE)?.[1];
    if (!token) return false;
    const hash = await sha256Hex(token);
    const known = this.kvGet("token_hash");
    if (known === null) {
      this.kvSet("token_hash", hash);
      this.kvSet("created", String(Date.now()));
    } else if (!sameHex(known, hash)) {
      return false;
    }
    // 活动时间一天最多记一次，顺便把清理定时器往后推（都算写入，省着用）
    const now = Date.now();
    if (now - Number(this.kvGet("active") ?? "0") > DAY_MS) {
      this.kvSet("active", String(now));
      await this.scheduleAlarm();
    }
    return true;
  }

  /** 定时器取最近的一件事：房间闲置到期，或某个传输到期 */
  async scheduleAlarm() {
    const active = Number(this.kvGet("active") ?? String(Date.now()));
    let at = active + IDLE_MS;
    const r = this.sql.exec(
      "SELECT MIN(CASE WHEN done = 1 THEN finished + ? ELSE created + ? END) AS t FROM xfers", X_KEEP_MS, X_PARTIAL_MS
    ).one();
    if (r.t !== null && r.t < at) at = r.t;
    const cur = await this.ctx.storage.getAlarm();
    if (cur === null || cur > at || cur < Date.now()) await this.ctx.storage.setAlarm(Math.max(at, Date.now() + 1000));
  }

  async alarm() {
    this.purgeXfers();
    const active = Number(this.kvGet("active") ?? "0");
    if (Date.now() - active < IDLE_MS) {
      await this.ctx.storage.setAlarm(active + IDLE_MS); // 先占位，再按最近的传输到期时间提前
      await this.scheduleAlarm();
      return;
    }
    for (const ws of this.ctx.getWebSockets()) {
      try { ws.close(4001, "expired"); } catch {}
    }
    await this.ctx.storage.deleteAll();
  }

  notify(exceptDev) {
    for (const ws of this.ctx.getWebSockets()) {
      const { dev } = ws.deserializeAttachment() ?? {};
      if (exceptDev && dev === exceptDev) continue;
      try { ws.send("files"); } catch {}
    }
  }

  used() {
    return this.sql.exec("SELECT COALESCE(SUM(size), 0) AS s FROM files").one().s;
  }

  async files(request, url) {
    if (!(await this.authorize(request))) return new Response("unauthorized", { status: 401 });
    const id = url.pathname.match(/\/f\/([0-9a-f]{32})$/)?.[1] ?? null;
    const dev = request.headers.get("X-Ifb-Dev");
    const method = request.method;

    if (id === null) {
      if (method === "GET") {
        const files = this.sql.exec("SELECT id, ver, ts, size, meta FROM files ORDER BY id").toArray();
        return json({ files, used: this.used(), quota: QUOTA });
      }
      if (method === "DELETE") {
        this.ctx.storage.transactionSync(() => {
          this.sql.exec("DELETE FROM chunks");
          this.sql.exec("DELETE FROM files");
        });
        this.notify(dev);
        return new Response(null, { status: 204 });
      }
      return new Response("method not allowed", { status: 405 });
    }

    const row = this.sql.exec("SELECT ver, ts, size, meta, chunks FROM files WHERE id = ?", id).toArray()[0];

    if (method === "GET") {
      if (!row) return new Response("not found", { status: 404 });
      const etag = `"${row.ver}"`;
      const headers = { ETag: etag, "X-Ifb-Ts": String(row.ts), "X-Ifb-Meta": row.meta };
      if (request.headers.get("If-None-Match") === etag) return new Response(null, { status: 304, headers });
      const out = new Uint8Array(row.size);
      let off = 0;
      for (const c of this.sql.exec("SELECT data FROM chunks WHERE id = ? ORDER BY n", id)) {
        const b = new Uint8Array(c.data);
        out.set(b, off);
        off += b.byteLength;
      }
      if (off !== row.size) return new Response("corrupt", { status: 500 });
      return new Response(out, { headers: { ...headers, "content-type": "application/octet-stream" } });
    }

    if (method === "PUT") {
      const meta = request.headers.get("X-Ifb-Meta") ?? "";
      if (!META_RE.test(meta)) return new Response("bad meta", { status: 400 });
      const ifMatch = request.headers.get("If-Match");
      if (ifMatch !== null && ifMatch !== `"${row?.ver ?? 0}"`) {
        return json({ ver: row?.ver ?? 0 }, 412);
      }
      const body = new Uint8Array(await request.arrayBuffer());
      if (body.byteLength === 0) return new Response("empty", { status: 400 });
      if (body.byteLength > MAX_FILE) return new Response("too large", { status: 413 });
      if (this.used() - (row?.size ?? 0) + body.byteLength > QUOTA) {
        return new Response("quota exceeded", { status: 413 });
      }
      const ver = (row?.ver ?? 0) + 1;
      const ts = Date.now();
      const n = Math.ceil(body.byteLength / CHUNK);
      // 一个事务里换掉全部分块，读的一方不会读到半个文件
      this.ctx.storage.transactionSync(() => {
        this.sql.exec("DELETE FROM chunks WHERE id = ?", id);
        for (let i = 0; i < n; i++) {
          this.sql.exec("INSERT INTO chunks (id, n, data) VALUES (?, ?, ?)", id, i,
            body.slice(i * CHUNK, Math.min((i + 1) * CHUNK, body.byteLength)).buffer);
        }
        this.sql.exec(
          `INSERT INTO files (id, ver, ts, size, meta, chunks) VALUES (?, ?, ?, ?, ?, ?)
           ON CONFLICT(id) DO UPDATE SET ver = excluded.ver, ts = excluded.ts, size = excluded.size,
             meta = excluded.meta, chunks = excluded.chunks`,
          id, ver, ts, body.byteLength, meta, n);
      });
      this.notify(dev);
      return json({ ver, ts });
    }

    if (method === "DELETE") {
      if (row) {
        this.ctx.storage.transactionSync(() => {
          this.sql.exec("DELETE FROM chunks WHERE id = ?", id);
          this.sql.exec("DELETE FROM files WHERE id = ?", id);
        });
        this.notify(dev);
      }
      return new Response(null, { status: 204 });
    }

    return new Response("method not allowed", { status: 405 });
  }

  // ───────────── 跨网络传文件 ─────────────

  purgeXfers() {
    const now = Date.now();
    const old = this.sql.exec(
      "SELECT xid FROM xfers WHERE (done = 1 AND finished < ?) OR (done = 0 AND created < ?)",
      now - X_KEEP_MS, now - X_PARTIAL_MS
    ).toArray();
    for (const r of old) this.dropXfer(r.xid);
  }

  dropXfer(xid) {
    this.ctx.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM xparts WHERE xid = ?", xid);
      this.sql.exec("DELETE FROM xfers WHERE xid = ?", xid);
    });
  }

  xUsed() {
    return this.sql.exec("SELECT COALESCE(SUM(length(data)), 0) AS s FROM xparts").one().s;
  }

  xHave(xid) {
    return this.sql.exec("SELECT DISTINCT n FROM xparts WHERE xid = ? ORDER BY n", xid).toArray().map((r) => r.n);
  }

  async xfers(request, url) {
    if (!(await this.authorize(request))) return new Response("unauthorized", { status: 401 });
    this.purgeXfers();
    const dev = request.headers.get("X-Ifb-Dev");
    const parts = url.pathname.split("/"); // ["", "v1", room, "x", xid?, n?]
    const xid = parts[4] ?? null;
    const sub = parts[5] ?? null;
    const method = request.method;
    const row = xid ? this.sql.exec("SELECT * FROM xfers WHERE xid = ?", xid).toArray()[0] : undefined;
    const targets = row ? row.targets.split(",").filter(Boolean) : [];
    const acked = row ? row.acked.split(",").filter(Boolean) : [];

    // 待收列表
    if (xid === null) {
      if (method !== "GET") return new Response("method not allowed", { status: 405 });
      const rows = this.sql.exec(
        "SELECT xid, finished, chunks, targets, acked FROM xfers WHERE done = 1 ORDER BY finished"
      ).toArray();
      const list = [];
      for (const r of rows) {
        if (!r.targets.split(",").includes(dev) || r.acked.split(",").includes(dev)) continue;
        const size = this.sql.exec("SELECT COALESCE(SUM(length(data)), 0) AS s FROM xparts WHERE xid = ?", r.xid).one().s;
        list.push({ xid: r.xid, ts: r.finished, chunks: r.chunks, size });
      }
      return json({ xfers: list, used: this.xUsed(), quota: X_QUOTA });
    }

    // 上传一块
    if (sub !== null && sub !== "p" && method === "PUT") {
      const n = Number(sub);
      if (n >= X_MAX_CHUNKS) return new Response("too many chunks", { status: 413 });
      if (row && row.sender !== dev) return new Response("forbidden", { status: 403 });
      if (row && row.done) return new Response("already finished", { status: 409 });
      const body = new Uint8Array(await request.arrayBuffer());
      if (body.byteLength === 0) return new Response("empty", { status: 400 });
      if (body.byteLength > X_CHUNK) return new Response("too large", { status: 413 });
      const prev = this.sql.exec("SELECT COALESCE(SUM(length(data)), 0) AS s FROM xparts WHERE xid = ? AND n = ?", xid, n).one().s;
      if (this.xUsed() - prev + body.byteLength > X_QUOTA) return new Response("quota exceeded", { status: 413 });
      const isNew = !row;
      this.ctx.storage.transactionSync(() => {
        if (isNew) this.sql.exec("INSERT INTO xfers (xid, created, sender) VALUES (?, ?, ?)", xid, Date.now(), dev);
        this.sql.exec("DELETE FROM xparts WHERE xid = ? AND n = ?", xid, n);
        for (let k = 0, off = 0; off < body.byteLength; k++, off += CHUNK) {
          this.sql.exec("INSERT INTO xparts (xid, n, k, data) VALUES (?, ?, ?, ?)", xid, n, k,
            body.slice(off, Math.min(off + CHUNK, body.byteLength)).buffer);
        }
      });
      if (isNew) await this.scheduleAlarm();
      return new Response(null, { status: 204 });
    }

    if (!row) return new Response("not found", { status: 404 });

    // 断点续传：已上传的块
    if (sub === "p") {
      if (method !== "GET") return new Response("method not allowed", { status: 405 });
      if (row.sender !== dev) return new Response("forbidden", { status: 403 });
      return json({ have: this.xHave(xid), done: !!row.done });
    }

    // 上传完成
    if (sub === null && method === "POST") {
      if (row.sender !== dev) return new Response("forbidden", { status: 403 });
      if (row.done) return new Response(null, { status: 204 });
      const count = Number(request.headers.get("X-Ifb-Chunks") ?? "");
      if (!Number.isInteger(count) || count < 1 || count > X_MAX_CHUNKS) return new Response("bad chunks", { status: 400 });
      const to = (request.headers.get("X-Ifb-To") ?? "").split(",").map((t) => t.trim()).filter(Boolean);
      if (to.length === 0 || to.length > X_MAX_TO || !to.every((t) => DEV_RE.test(t))) {
        return new Response("bad targets", { status: 400 });
      }
      const have = this.xHave(xid);
      if (have.length !== count || have.some((n, i) => n !== i)) return json({ have }, 409);
      const manifest = new Uint8Array(await request.arrayBuffer());
      if (manifest.byteLength === 0 || manifest.byteLength > X_MANIFEST) return new Response("bad manifest", { status: 400 });
      this.sql.exec(
        "UPDATE xfers SET done = 1, finished = ?, chunks = ?, targets = ?, manifest = ? WHERE xid = ?",
        Date.now(), count, [...new Set(to)].join(","), manifest.buffer, xid
      );
      await this.scheduleAlarm();
      for (const ws of this.ctx.getWebSockets()) {
        const { dev: d } = ws.deserializeAttachment() ?? {};
        if (d && to.includes(d)) try { ws.send(`xfer ${xid}`); } catch {}
      }
      return new Response(null, { status: 204 });
    }

    // 撤回 / 收完确认
    if (sub === null && method === "DELETE") {
      if (dev === row.sender) {
        this.dropXfer(xid);
      } else if (targets.includes(dev)) {
        const now = [...new Set([...acked, dev])];
        if (targets.every((t) => now.includes(t))) this.dropXfer(xid);
        else this.sql.exec("UPDATE xfers SET acked = ? WHERE xid = ?", now.join(","), xid);
      } else {
        return new Response("forbidden", { status: 403 });
      }
      return new Response(null, { status: 204 });
    }

    // 取清单 / 取块（只给目标设备和发送方）
    if (method === "GET") {
      if (!row.done) return new Response("not finished", { status: 409 });
      if (dev !== row.sender && !targets.includes(dev)) return new Response("forbidden", { status: 403 });
      if (sub === null) {
        return new Response(row.manifest, { headers: { "content-type": "application/octet-stream" } });
      }
      const n = Number(sub);
      const rows = this.sql.exec("SELECT data FROM xparts WHERE xid = ? AND n = ? ORDER BY k", xid, n).toArray();
      if (rows.length === 0) return new Response("not found", { status: 404 });
      const total = rows.reduce((a, r) => a + r.data.byteLength, 0);
      const out = new Uint8Array(total);
      let off = 0;
      for (const r of rows) { out.set(new Uint8Array(r.data), off); off += r.data.byteLength; }
      return new Response(out, { headers: { "content-type": "application/octet-stream" } });
    }

    return new Response("method not allowed", { status: 405 });
  }
}
