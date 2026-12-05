// 本地测试：先 `npx wrangler dev`，再 `node test/relay-test.mjs [基址]`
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

c.close();
process.exit(fail ? 1 : 0);
