/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: OneDrive（Microsoft Graph）跨网络通道，手机端。与 windows/IfboardWin/Services/OneDriveService.cs 对应：
 *  · 只用「应用/Ifboard」文件夹（Files.ReadWrite.AppFolder），碰不到用户的其他文件；
 *  · 设备代码登录：在浏览器打开 microsoft.com/devicelogin 输入验证码，电脑和手机登录同一个微软账号；
 *  · 刷新令牌保存在应用私有设置里；云端只存端到端加密后的密文。
 */
package org.fcitx.fcitx5.android.ifboard.clipsync

import android.content.Context
import androidx.preference.PreferenceManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.ifboard.IfboardHttp
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

object CloudDrive {
    /** Ifboard 在 Azure 注册的公共客户端 ID（与电脑端相同；不是密码） */
    const val DEFAULT_CLIENT_ID = "824c62da-264e-4801-a499-44c524e5b8eb"

    private const val AUTHORITY = "https://login.microsoftonline.com/consumers/oauth2/v2.0"
    private const val SCOPES = "Files.ReadWrite.AppFolder offline_access openid profile"
    private const val GRAPH = "https://graph.microsoft.com/v1.0/me/drive"
    private const val APPROOT = "$GRAPH/special/approot"
    private const val UPLOAD_CHUNK = 327_680 * 8 // 2.5 MiB（必须是 320 KiB 的整数倍；手机上小一点，失败重传少）

    const val PREF_CLIENT_ID = "ifb_od_client_id"
    private const val PREF_REFRESH = "ifb_od_refresh"
    private const val PREF_ACCOUNT = "ifb_od_account"
    private const val PREF_CID_USED = "ifb_od_cid_used"

    private val app: Context get() = FcitxApplication.getInstance()
    private val sp get() = PreferenceManager.getDefaultSharedPreferences(app)

    private val http by lazy {
        IfboardHttp.shared.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    private val tokenMutex = Mutex()

    @Volatile
    private var access: String? = null

    @Volatile
    private var accessExp = 0L

    /** 登录状态变化（主线程外回调） */
    var onStateChanged: (() -> Unit)? = null

    fun clientId(): String = sp.getString(PREF_CLIENT_ID, null)?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_CLIENT_ID

    fun isLoggedIn(): Boolean = !sp.getString(PREF_REFRESH, null).isNullOrEmpty()

    fun account(): String? = sp.getString(PREF_ACCOUNT, null)

    fun logout() {
        sp.edit().remove(PREF_REFRESH).remove(PREF_ACCOUNT).remove(PREF_CID_USED).apply()
        access = null
        onStateChanged?.invoke()
    }

    /** 网络错误带中文说明；仍是 IOException，调用方靠它判断能不能重试 */
    private fun send(req: Request): Response = try {
        http.newCall(req).execute()
    } catch (e: IOException) {
        throw IOException(org.fcitx.fcitx5.android.ifboard.IfboardSync.friendly(e), e)
    }

    /** 校园网、酒店的登录页也会回 200，内容却不是微软的 */
    private fun JsonObject.must(k: String): String =
        str(k) ?: throw IOException("OneDrive 返回的内容不对，可能要先在浏览器里登录这个 Wi-Fi")

    private fun json(res: Response): JsonObject =
        runCatching { Json.parseToJsonElement(res.body?.string().orEmpty()) as JsonObject }.getOrElse { JsonObject(emptyMap()) }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.content

    data class DeviceCode(val userCode: String, val deviceCode: String, val uri: String, val interval: Int, val expiresAt: Long)

    /** 第一步：申请验证码（在 IO 线程调用） */
    fun beginLogin(): DeviceCode {
        val cid = clientId()
        if (cid.isEmpty()) throw IOException("未填写 OneDrive 应用 ID")
        send(
            Request.Builder().url("$AUTHORITY/devicecode")
                .post(FormBody.Builder().add("client_id", cid).add("scope", SCOPES).build()).build()
        ).use { res ->
            val j = json(res)
            if (!res.isSuccessful) throw IOException(j.str("error_description")?.lineSequence()?.firstOrNull() ?: "HTTP ${res.code}")
            return DeviceCode(
                j.must("user_code"), j.must("device_code"), j.str("verification_uri") ?: "https://microsoft.com/devicelogin",
                (j.str("interval")?.toIntOrNull() ?: 5).coerceAtLeast(2),
                System.currentTimeMillis() + (j.str("expires_in")?.toLongOrNull() ?: 900L) * 1000
            )
        }
    }

    /** 第二步：轮询直到用户在网页上完成登录；返回账号名 */
    suspend fun completeLogin(dc: DeviceCode): String {
        val cid = clientId()
        var interval = dc.interval
        while (System.currentTimeMillis() < dc.expiresAt) {
            delay(interval * 1000L)
            // 切到浏览器登录时网络可能断一下，等下一轮再问
            val (ok, j) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching {
                send(
                    Request.Builder().url("$AUTHORITY/token").post(
                        FormBody.Builder()
                            .add("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
                            .add("client_id", cid)
                            .add("device_code", dc.deviceCode).build()
                    ).build()
                ).use { it.isSuccessful to json(it) }
            }.getOrNull() } ?: continue
            if (ok) {
                val acct = accountFromIdToken(j.str("id_token"))
                access = j.str("access_token")
                accessExp = System.currentTimeMillis() + ((j.str("expires_in")?.toLongOrNull() ?: 3600L) - 120) * 1000
                sp.edit().putString(PREF_REFRESH, j.str("refresh_token")).putString(PREF_ACCOUNT, acct)
                    .putString(PREF_CID_USED, cid).apply()
                onStateChanged?.invoke()
                return acct
            }
            when (j.str("error")) {
                "authorization_pending" -> continue
                "slow_down" -> interval += 5
                "authorization_declined" -> throw IOException("登录被取消")
                "expired_token" -> throw IOException("验证码已过期，请重新登录")
                else -> throw IOException(j.str("error_description")?.lineSequence()?.firstOrNull() ?: "登录失败")
            }
        }
        throw IOException("验证码已过期，请重新登录")
    }

    private fun accountFromIdToken(idToken: String?): String = runCatching {
        val part = idToken!!.split('.')[1]
        val payload = String(java.util.Base64.getUrlDecoder().decode(part.padEnd(part.length + (4 - part.length % 4) % 4, '=')))
        val j = Json.parseToJsonElement(payload) as JsonObject
        j.str("email") ?: j.str("preferred_username") ?: j.str("name") ?: "OneDrive"
    }.getOrDefault("OneDrive")

    private suspend fun token(): String {
        access?.let { if (System.currentTimeMillis() < accessExp) return it }
        return tokenMutex.withLock {
            access?.let { if (System.currentTimeMillis() < accessExp) return@withLock it }
            val refresh = sp.getString(PREF_REFRESH, null) ?: throw IOException("未登录 OneDrive")
            val cid = sp.getString(PREF_CID_USED, null) ?: clientId()
            send(
                Request.Builder().url("$AUTHORITY/token").post(
                    FormBody.Builder().add("grant_type", "refresh_token").add("client_id", cid)
                        .add("refresh_token", refresh).add("scope", SCOPES).build()
                ).build()
            ).use { res ->
                val j = json(res)
                if (!res.isSuccessful) {
                    if (j.str("error") == "invalid_grant") {
                        logout()
                        throw IOException("OneDrive 登录已失效，请重新登录")
                    }
                    throw IOException("OneDrive 令牌刷新失败：${j.str("error") ?: res.code}")
                }
                val fresh = j.must("access_token")
                access = fresh
                accessExp = System.currentTimeMillis() + ((j.str("expires_in")?.toLongOrNull() ?: 3600L) - 120) * 1000
                j.str("refresh_token")?.takeIf { it.isNotEmpty() && it != refresh }?.let { sp.edit().putString(PREF_REFRESH, it).apply() }
                fresh
            }
        }
    }

    /** 带令牌请求：401 刷新重试一次，429 / 503 按 Retry-After 挂起等待重试（放在 IO 线程调用） */
    private suspend fun call(build: () -> Request.Builder): Response {
        var attempt = 0
        while (true) {
            val res = send(build().header("Authorization", "Bearer ${token()}").build())
            if (res.code == 401 && attempt == 0) {
                res.close(); access = null; attempt++; continue
            }
            if ((res.code == 429 || res.code == 503) && attempt < 3) {
                val wait = res.header("Retry-After")?.toLongOrNull()?.coerceIn(1, 60) ?: (5L * (attempt + 1))
                res.close(); delay(wait * 1000); attempt++; continue
            }
            return res
        }
    }

    private fun ensureOk(res: Response, what: String) {
        if (res.isSuccessful) return
        throw IOException(
            when (res.code) {
                401, 403 -> "OneDrive 拒绝访问，请重新登录"
                429, 502, 503, 504 -> "OneDrive 太忙，请稍后再试"
                507 -> "OneDrive 空间满了"
                else -> "OneDrive ${what}失败（${res.code}）"
            }
        )
    }

    private fun esc(path: String) = path.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

    data class Item(val id: String, val name: String, val size: Long)

    suspend fun list(folder: String): List<Item> {
        val out = mutableListOf<Item>()
        var url: String? = "$APPROOT:/${esc(folder)}:/children?\$select=id,name,size,file&\$top=500"
        while (url != null) {
            val u = url
            call { Request.Builder().url(u) }.use { res ->
                if (res.code == 404) return out
                ensureOk(res, "列目录")
                val j = json(res)
                (j["value"] as? JsonArray)?.forEach { el ->
                    val o = el as? JsonObject ?: return@forEach
                    if (o["file"] == null) return@forEach
                    out += Item(o.must("id"), o.must("name"), o.str("size")?.toLongOrNull() ?: 0L)
                }
                url = j.str("@odata.nextLink")
            }
        }
        return out
    }

    /** 直接子项的名字，文件夹以 / 结尾；目录不存在时为空 */
    suspend fun children(folder: String): List<String> {
        val out = mutableListOf<String>()
        var url: String? = "$APPROOT:/${esc(folder.trim('/'))}:/children?\$select=name,folder&\$top=500"
        while (url != null) {
            val u = url
            call { Request.Builder().url(u) }.use { res ->
                if (res.code == 404) return out
                ensureOk(res, "列目录")
                val j = json(res)
                (j["value"] as? JsonArray)?.forEach { el ->
                    val o = el as? JsonObject ?: return@forEach
                    val name = o.str("name") ?: return@forEach
                    out += if (o["folder"] != null) "$name/" else name
                }
                url = j.str("@odata.nextLink")
            }
        }
        return out
    }

    /** 按路径取文件：内容和修改时间；没有这个文件时为 null */
    suspend fun downloadPath(path: String): Pair<ByteArray, Long>? =
        call { Request.Builder().url("$APPROOT:/${esc(path.trim('/'))}:/content") }.use { res ->
            if (res.code == 404) return null
            ensureOk(res, "下载")
            res.body!!.bytes() to (res.headers.getDate("Last-Modified")?.time ?: 0L)
        }

    suspend fun deletePath(path: String) {
        call { Request.Builder().url("$APPROOT:/${esc(path.trim('/'))}").delete() }.use { if (it.code != 404) ensureOk(it, "删除") }
    }

    suspend fun download(id: String): ByteArray = call { Request.Builder().url("$GRAPH/items/$id/content") }.use { res ->
        ensureOk(res, "下载")
        res.body!!.bytes()
    }

    suspend fun downloadToFile(id: String, file: File, progress: (Long, Long) -> Unit) {
        call { Request.Builder().url("$GRAPH/items/$id/content") }.use { res ->
            ensureOk(res, "下载")
            val total = res.body!!.contentLength()
            var got = 0L
            var last = 0L
            res.body!!.byteStream().use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        got += n
                        val now = System.currentTimeMillis()
                        if (now - last > 500) { last = now; progress(got, total) }
                    }
                }
            }
        }
    }

    private val octet = "application/octet-stream".toMediaType()

    /** 小文件（≤ 4 MB）直接 PUT；更大的走上传会话 */
    suspend fun upload(path: String, data: ByteArray) {
        if (data.size > 4_000_000) {
            val tmp = File.createTempFile("ifb-up", ".bin", app.cacheDir)
            try {
                tmp.writeBytes(data)
                uploadFile(path, tmp) { _, _ -> }
            } finally {
                tmp.delete()
            }
            return
        }
        call { Request.Builder().url("$APPROOT:/${esc(path)}:/content").put(data.toRequestBody(octet)) }.use { ensureOk(it, "上传") }
    }

    suspend fun uploadFile(path: String, file: File, progress: (Long, Long) -> Unit) {
        val size = file.length()
        if (size == 0L) {
            // 空文件没有分片可传，走上传会话会什么都没存下
            upload(path, ByteArray(0))
            progress(0L, 0L)
            return
        }
        val uploadUrl = call {
            Request.Builder().url("$APPROOT:/${esc(path)}:/createUploadSession")
                .post("{\"item\":{\"@microsoft.graph.conflictBehavior\":\"replace\"}}".toRequestBody("application/json".toMediaType()))
        }.use { res ->
            ensureOk(res, "创建上传")
            json(res).must("uploadUrl")
        }
        val buf = ByteArray(UPLOAD_CHUNK)
        java.io.RandomAccessFile(file, "r").use { raf ->
            var off = 0L
            while (off < size) {
                val len = minOf(UPLOAD_CHUNK.toLong(), size - off).toInt()
                raf.seek(off)
                raf.readFully(buf, 0, len)
                var attempt = 1
                while (true) {
                    try {
                        // 上传地址自带授权，不能再带 Bearer 令牌
                        send(
                            Request.Builder().url(uploadUrl)
                                .header("Content-Range", "bytes $off-${off + len - 1}/$size")
                                .put(buf.toRequestBody(octet, 0, len)).build()
                        ).use { if (!it.isSuccessful) throw IOException("分片上传失败（${it.code}）") }
                        break
                    } catch (e: IOException) {
                        if (attempt >= 3) throw e
                        delay(2000L * attempt)
                        attempt++
                    }
                }
                off += len
                progress(off, size)
            }
        }
    }

    suspend fun delete(id: String) {
        call { Request.Builder().url("$GRAPH/items/$id").delete() }.use { if (it.code != 404) ensureOk(it, "删除") }
    }
}
