// 本地测试：先 `npx wrangler dev`，再 `node test/relay-test.mjs [基址]`
import { randomBytes as require_random } from "node:crypto";
const base = (process.argv[2] ?? "ws://127.0.0.1:8787").replace(/^http/, "ws");
const room = [...crypto.getRandomValues(new Uint8Array(32))].map((b) => b.toString(16).padStart(2, "0")).join(""); // 每次新房间，避免上次残留
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

function connect(dev) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(`${base}/v1/${room}?dev=${dev}`);
    ws.binaryType = "arraybuffer";
    ws.got = [];
    ws.onmessage = (e) => ws.got.push(typeof e.data === "string" ? e.data : Buffer.from(e.data).toString());
    ws.onopen = () => resolve(ws);
    ws.onerror = (e) => reject(new Error(`${dev}: ${e.message ?? "ws error"}`));
  });
}

let fail = 0;
const check = (name, ok, extra = "") => { console.log(`${ok ? "PASS" : "FAIL"} ${name} ${extra}`); if (!ok) fail++; };

const a = await connect("pc");
const b = await connect("phone");
const t0 = performance.now();
a.send(new TextEncoder().encode("hello-from-pc"));
while (!b.got.includes("hello-from-pc") && performance.now() - t0 < 3000) await sleep(5);
check("实时转发", b.got.includes("hello-from-pc"), `${(performance.now() - t0).toFixed(1)} ms`);
check("不回发给自己", a.got.filter((x) => x !== "replayed").length === 0);

a.send("ping");
await sleep(200);
check("ping/pong", a.got.includes("pong"));

b.close();
await sleep(200);
const c = await connect("iphone");
await sleep(300);
check("新连接补收最后一条", c.got.includes("hello-from-pc"), JSON.stringify(c.got));
check("补发后发出 replayed", c.got.at(-1) === "replayed");
c.got.length = 0;
c.send("sync");
await sleep(400);
check("sync 重新补发", c.got.includes("hello-from-pc") && c.got.at(-1) === "replayed", JSON.stringify(c.got));

const big = new Uint8Array(1024 * 1024 + 1);
const closed = new Promise((r) => (a.onclose = (e) => r(e.code)));
a.send(big);
check("超过 1 MiB 被拒", (await Promise.race([closed, sleep(2000).then(() => -1)])) === 1009);

const bad = await fetch(`${base.replace(/^ws/, "http")}/v1/xyz`);
check("非法房间号 404", bad.status === 404);


// ───────────── 文件存储 ─────────────
const http = base.replace(/^ws/, "http");
const hex = (n) => [...crypto.getRandomValues(new Uint8Array(n))].map((b) => b.toString(16).padStart(2, "0")).join("");
const token = hex(32);
const auth = (t = token) => ({ Authorization: `Bearer ${t}` });
const fid = hex(16);
const furl = `${http}/v1/${room}/f/${fid}`;
const meta = Buffer.from("encrypted-meta").toString("base64");

check("无口令 401", (await fetch(`${http}/v1/${room}/f`)).status === 401);
let r = await fetch(`${http}/v1/${room}/f`, { headers: auth() });
check("首次访问登记口令、列表为空", r.status === 200 && (await r.json()).files.length === 0);
check("口令不符 401", (await fetch(`${http}/v1/${room}/f`, { headers: auth(hex(32)) })).status === 401);

// 写入时在线设备收到 "files"，写入方自己不收
const w1 = await connect("watcher");
const w2 = await connect("writer");
await sleep(200);
w1.got.length = 0; w2.got.length = 0;
const body = new Uint8Array(require_random(2.5 * 1024 * 1024)); // 跨 3 块
r = await fetch(furl, { method: "PUT", headers: { ...auth(), "X-Ifb-Meta": meta, "X-Ifb-Dev": "writer" }, body });
const put1 = await r.json();
check("PUT 分块写入", r.status === 200 && put1.ver === 1, JSON.stringify(put1));
await sleep(300);
check("写入后通知其他设备", w1.got.includes("files") && !w2.got.includes("files"), JSON.stringify([w1.got, w2.got]));
w1.close(); w2.close();

r = await fetch(furl, { headers: auth() });
const got = new Uint8Array(await r.arrayBuffer());
check("GET 取回内容一致", r.status === 200 && got.length === body.length && Buffer.compare(Buffer.from(got), Buffer.from(body)) === 0
  && r.headers.get("X-Ifb-Meta") === meta && r.headers.get("ETag") === '"1"');
check("If-None-Match 命中 304", (await fetch(furl, { headers: { ...auth(), "If-None-Match": '"1"' } })).status === 304);
check("If-Match 不符 412", (await fetch(furl, { method: "PUT", headers: { ...auth(), "X-Ifb-Meta": meta, "If-Match": '"0"' }, body: "x" })).status === 412);
r = await fetch(furl, { method: "PUT", headers: { ...auth(), "X-Ifb-Meta": meta, "If-Match": '"1"' }, body: "small" });
check("If-Match 相符覆盖写入", r.status === 200 && (await r.json()).ver === 2);
r = await fetch(`${http}/v1/${room}/f`, { headers: auth() });
const list = await r.json();
check("列表包含文件信息", list.files.length === 1 && list.files[0].id === fid && list.files[0].size === 5 && list.used === 5, JSON.stringify(list));
check("缺 meta 400", (await fetch(`${http}/v1/${room}/f/${hex(16)}`, { method: "PUT", headers: auth(), body: "x" })).status === 400);
check("超过单文件上限 413", (await fetch(`${http}/v1/${room}/f/${hex(16)}`, { method: "PUT", headers: { ...auth(), "X-Ifb-Meta": meta }, body: new Uint8Array(16 * 1024 * 1024 + 1) })).status === 413);
check("DELETE 204", (await fetch(furl, { method: "DELETE", headers: auth() })).status === 204);
check("删除后 404", (await fetch(furl, { headers: auth() })).status === 404);

// ───────────── 跨网络传文件 ─────────────
const xid = hex(16);
const xurl = `${http}/v1/${room}/x/${xid}`;
const H = (dev, extra = {}) => ({ ...auth(), "X-Ifb-Dev": dev, ...extra });
const c0 = new Uint8Array(require_random(4 * 1024 * 1024 + 28)); // 一整块（跨多个 1 MiB 行）
const c1 = new Uint8Array(require_random(1000));
check("传输：缺设备号 400", (await fetch(`${http}/v1/${room}/x`, { headers: auth() })).status === 400);
check("传输：上传第 0 块", (await fetch(`${xurl}/0`, { method: "PUT", headers: H("sender"), body: c0 })).status === 204);
check("传输：别人不能往里写", (await fetch(`${xurl}/1`, { method: "PUT", headers: H("intruder"), body: c1 })).status === 403);
check("传输：块超过上限 413", (await fetch(`${http}/v1/${room}/x/${hex(16)}/0`, { method: "PUT", headers: H("sender"), body: new Uint8Array(4 * 1024 * 1024 + 65) })).status === 413);
check("传输：块号超过上限 413", (await fetch(`${http}/v1/${room}/x/${hex(16)}/25`, { method: "PUT", headers: H("sender"), body: c1 })).status === 413);
r = await fetch(xurl, { method: "POST", headers: H("sender", { "X-Ifb-To": "rx1,rx2", "X-Ifb-Chunks": "2" }), body: "manifest" });
check("传输：缺块时完成 409", r.status === 409 && JSON.stringify((await r.json()).have) === "[0]");
r = await fetch(`${xurl}/p`, { headers: H("sender") });
check("传输：断点续传列表", r.status === 200 && JSON.stringify((await r.json()).have) === "[0]");
check("传输：上传第 1 块", (await fetch(`${xurl}/1`, { method: "PUT", headers: H("sender"), body: c1 })).status === 204);
check("传输：未完成时不能取", (await fetch(xurl, { headers: H("rx1") })).status === 409);
const rx1 = await connect("rx1");
const other = await connect("other");
await sleep(200);
rx1.got.length = 0; other.got.length = 0;
r = await fetch(xurl, { method: "POST", headers: H("sender", { "X-Ifb-To": "rx1,rx2", "X-Ifb-Chunks": "2" }), body: "manifest" });
check("传输：完成 204", r.status === 204);
await sleep(300);
check("传输：只通知目标设备", rx1.got.includes(`xfer ${xid}`) && !other.got.some((g) => g.startsWith("xfer")), JSON.stringify([rx1.got, other.got]));
rx1.close(); other.close();
r = await fetch(`${http}/v1/${room}/x`, { headers: H("rx1") });
let xl = await r.json();
check("传输：目标设备的待收列表", xl.xfers.length === 1 && xl.xfers[0].xid === xid && xl.xfers[0].chunks === 2 && xl.xfers[0].size === c0.length + c1.length, JSON.stringify(xl));
xl = await (await fetch(`${http}/v1/${room}/x`, { headers: H("other") })).json();
check("传输：非目标设备看不到", xl.xfers.length === 0);
check("传输：非目标设备取不到", (await fetch(`${xurl}/0`, { headers: H("other") })).status === 403);
check("传输：取清单", (await (await fetch(xurl, { headers: H("rx1") })).text()) === "manifest");
const g0 = new Uint8Array(await (await fetch(`${xurl}/0`, { headers: H("rx1") })).arrayBuffer());
check("传输：取回大块一致", Buffer.compare(Buffer.from(g0), Buffer.from(c0)) === 0, `${g0.length}`);
check("传输：rx1 确认收完", (await fetch(xurl, { method: "DELETE", headers: H("rx1") })).status === 204);
xl = await (await fetch(`${http}/v1/${room}/x`, { headers: H("rx1") })).json();
check("传输：确认后 rx1 不再列出", xl.xfers.length === 0);
check("传输：rx2 仍可取", (await fetch(`${xurl}/1`, { headers: H("rx2") })).status === 200);
check("传输：rx2 确认收完", (await fetch(xurl, { method: "DELETE", headers: H("rx2") })).status === 204);
check("传输：所有目标收完后删除", (await fetch(xurl, { headers: H("rx2") })).status === 404);
const xid2 = hex(16);
await fetch(`${http}/v1/${room}/x/${xid2}/0`, { method: "PUT", headers: H("sender"), body: c1 });
check("传输：发送方撤回", (await fetch(`${http}/v1/${room}/x/${xid2}`, { method: "DELETE", headers: H("sender") })).status === 204
  && (await fetch(`${http}/v1/${room}/x/${xid2}/p`, { headers: H("sender") })).status === 404);
xl = await (await fetch(`${http}/v1/${room}/x`, { headers: H("rx1") })).json();
check("传输：全部删除后用量归零", xl.used === 0, JSON.stringify(xl));

c.close();
process.exit(fail ? 1 : 0);
