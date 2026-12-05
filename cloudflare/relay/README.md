# Ifboard 云中转（Cloudflare Workers）

让不在同一局域网的设备实时同步剪贴板，并存放词库、词频、个人设置和触摸习惯（取代 WebDAV）。中转**只经手密文**：内容和文件名都用配对码派生的钥匙在设备上加密，Cloudflare 看不到内容，也拿不到钥匙。

## 部署（免费方案即可）

1. 注册 Cloudflare 账号（免费方案，不用绑卡）。
2. 在本目录执行：

   ```sh
   npm install
   npx wrangler login     # 浏览器里点 Allow
   npx wrangler deploy
   ```

3. 把输出的地址（`https://ifboard-relay.<你的子域>.workers.dev`）填进各设备：
   - 安卓：Ifboard 设置 → 同步与更新 → 剪贴板同步配对 → 云中转地址
   - 电脑：控制中心 → 剪贴板与文件 → 云中转地址

## 协议

- `wss://<地址>/v1/<room>?dev=<设备号>`，`room = hex(HMAC(root, "room"))`，同一配对码的设备进同一个房间。
- 二进制帧：一条加密消息（与 WebDAV 中转同一个信封）。转发给房间里的其他设备，并按设备保存最后一条（30 分钟）。
- 连上后先补发其他设备的最后一条，再发文本 `replayed`；客户端发 `sync` 可以要求重新补发。
- 文本 `ping` → `pong` 保活，由运行时直接应答，不计费。
- 单条上限 1 MiB；更大的内容走局域网或网盘。

## 文件存储（词库 / 设置同步）

填了中转地址并完成剪贴板配对后，「立即同步」和每日自动同步就改走这里；第一次会先从 WebDAV 拉旧数据合并，再整体写进来。

- 钥匙：`store = HMAC(root, "store")`（加密内容与文件名），`token = hex(HMAC(root, "token"))`（访问口令）。
- 鉴权：`Authorization: Bearer <token>`。房间第一次被访问时登记 `SHA-256(token)`，之后不符一律 401；服务端只存哈希。
- 接口：

  | 请求 | 说明 |
  |---|---|
  | `GET /v1/<room>/f` | 列表 `{files:[{id, ver, ts, size, meta}], used, quota}` |
  | `GET /v1/<room>/f/<id>` | 取内容；`ETag`、`X-Ifb-Ts`、`X-Ifb-Meta`；`If-None-Match` 命中返回 304 |
  | `PUT /v1/<room>/f/<id>` | 写入；`X-Ifb-Meta` 必填，`If-Match` 可选（不符 412） |
  | `DELETE /v1/<room>/f/<id>`、`DELETE /v1/<room>/f` | 删除一个 / 清空本房间 |

- 格式：`id = hex(HMAC(store, "f:" + 路径))` 前 32 位；内容 = `AES-256-GCM(store, AAD "IFBF1", 标志 + raw DEFLATE)`；meta = `AES-256-GCM(store, AAD "IFBM1", {p, s, m, d, z})` 的 base64。
- 写入后中转向房间里其他在线设备发文本 `files`，对方稍后自动同步（两次至少隔 30 分钟，防止互相触发）。
- 上限：单个文件 16 MiB，每个房间合计 50 MiB；按 1 MiB 分块存在 Durable Object 的 SQLite 里。房间 180 天无人访问自动删除。

### 免费额度够不够

Cloudflare 免费方案（2026-12 官方文档）：Worker 和 Durable Object 请求各 10 万次/天，SQLite 写入 10 万行/天、读取 500 万行/天，存储合计 5 GB。

一次完整同步（三台设备）：列表 1 次 + 取其他设备词库 0–2 次（内容没变就跳过）+ 上传本机 0–1 次 + 设置和触摸习惯约 10 次，约 **5–15 个请求、写入不到 30 行**。词库快照每份约 0.5 MB，压缩加密后约 0.15 MB。三台设备每 30 分钟各同步一次，一天约 2,200 个请求、几百行写入，存储不到 5 MB，都在额度的 3% 以内。剪贴板 WebSocket 消息按 20 条算 1 次请求。

## 测试

```sh
npx wrangler dev          # 另开一个终端
node test/relay-test.mjs  # 或 node test/relay-test.mjs https://<你的地址>
```

测试覆盖剪贴板转发、补发，以及文件存储的鉴权、分块读写、304 / 412 / 413、删除和 `files` 通知（共 22 项）。
