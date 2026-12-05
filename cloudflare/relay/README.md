# Ifboard 云中转（Cloudflare Workers）

让不在同一局域网的设备实时同步剪贴板。中转**只转发密文**：内容用配对码派生的钥匙在设备上加密，Cloudflare 看不到内容，也拿不到钥匙。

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

## 测试

```sh
npx wrangler dev          # 另开一个终端
node test/relay-test.mjs  # 或 node test/relay-test.mjs https://<你的地址>
```
