/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 把云中转（cloudflare/relay）部署到用户自己的 Cloudflare 账号，省掉命令行。
 *
 * 用户在 Cloudflare 网页上建一个只能管理 Workers 的令牌粘贴进来；令牌只在这次部署里用，不写进任何文件。
 * 同名的中转已经存在时是更新，里面保存的数据不动。
 */
package org.fcitx.fcitx5.android.ifboard.clipsync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.addJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.SecureRandom

internal class RelayDeployer(
    token: String,
    private val script: ByteArray,
    private val http: OkHttpClient,
    private val api: String = "https://api.cloudflare.com/client/v4"
) {
    data class Account(val id: String, val name: String)

    private class ApiError(val status: Int, val code: Int, message: String) : IllegalStateException(message)

    private val auth = "Bearer " + token.trim()

    private fun call(method: String, path: String, body: RequestBody? = null): JsonElement? {
        val req = Request.Builder().url(api + path).header("Authorization", auth).method(method, body).build()
        val (status, text) = try {
            http.newCall(req).execute().use { it.code to it.body?.string().orEmpty() }
        } catch (e: java.io.IOException) {
            throw IllegalStateException("无法连接 Cloudflare，请检查网络后重试", e)
        }
        val json = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
        if (status in 200..299 && json != null) return json["result"]
        val err = (json?.get("errors") as? JsonArray)?.firstOrNull() as? JsonObject
        val code = err?.get("code")?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
        throw ApiError(
            status, code,
            if (status == 400 && code == 6003 || status == 401 || status == 403) "令牌不对或权限不够，请按步骤重新创建一个"
            else "Cloudflare 返回错误：${err?.get("message")?.jsonPrimitive?.contentOrNull ?: "HTTP $status"}"
        )
    }

    fun accounts(): List<Account> {
        val list = (call("GET", "/accounts?per_page=50") as? JsonArray).orEmpty().mapNotNull {
            val o = it.jsonObject
            Account(o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null, o["name"]?.jsonPrimitive?.contentOrNull.orEmpty())
        }
        check(list.isNotEmpty()) { "这个令牌看不到任何账号，请按步骤重新创建一个" }
        return list
    }

    /** 上传中转并打开 workers.dev 地址。@return https://ifboard-relay.<子域名>.workers.dev */
    fun deploy(account: Account, progress: (String) -> Unit): String {
        val base = "/accounts/${account.id}/workers"
        progress("正在检查账号…")
        val existing = (call("GET", "$base/scripts") as? JsonArray).orEmpty()
            .firstOrNull { it.jsonObject["id"]?.jsonPrimitive?.contentOrNull == NAME }?.jsonObject
        val tag = existing?.get("migration_tag")?.jsonPrimitive?.contentOrNull
        val sub = subdomain(base)

        progress("正在上传中转程序…")
        call("PUT", "$base/scripts/$NAME", uploadBody(withMigration = tag.isNullOrEmpty()))

        progress("正在打开访问地址…")
        call("POST", "$base/scripts/$NAME/subdomain", json(buildJsonObject { put("enabled", true); put("previews_enabled", false) }))
        return "https://$NAME.$sub.workers.dev"
    }

    private fun subdomain(base: String): String {
        val current = try {
            (call("GET", "$base/subdomain") as? JsonObject)?.get("subdomain")?.jsonPrimitive?.contentOrNull
        } catch (e: ApiError) {
            // 新账号还没有 workers.dev 子域名
            if (e.status == 404 || e.code == 10007) null else throw e
        }
        if (!current.isNullOrEmpty()) return current
        val random = SecureRandom()
        val name = "ifb-" + (1..10).map { "abcdefghijkmnpqrstuvwxyz23456789"[random.nextInt(32)] }.joinToString("")
        call("PUT", "$base/subdomain", json(buildJsonObject { put("subdomain", name) }))
        return name
    }

    private fun json(o: JsonObject) = o.toString().toRequestBody("application/json".toMediaType())

    private fun uploadBody(withMigration: Boolean): RequestBody {
        val meta = buildJsonObject {
            put("main_module", "index.js")
            put("compatibility_date", COMPAT_DATE)
            putJsonArray("bindings") {
                addJsonObject {
                    put("type", "durable_object_namespace")
                    put("name", "ROOMS")
                    put("class_name", "Room")
                }
            }
            // 迁移只能做一次：已经部署过的更新时不再带
            if (withMigration) putJsonObject("migrations") {
                put("new_tag", "v1")
                putJsonArray("new_sqlite_classes") { add("Room") }
            }
        }
        return MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("metadata", null, json(meta))
            .addFormDataPart("index.js", "index.js", script.toRequestBody("application/javascript+module".toMediaType()))
            .build()
    }

    /** 自建中继的公开标识和通过密钥验证后的响应不同。 */
    fun isUp(url: String, serverOnly: Boolean = false): Boolean = runCatching {
        val endpoint = if (serverOnly) "$url/ifboard/health" else "$url/health"
        val client = if (serverOnly || SyncInvite.isSelfHosted(url)) http.newBuilder().followRedirects(false).build() else http
        client.newCall(Request.Builder().url(endpoint).build()).execute().use {
            if (!it.isSuccessful) return false
            val body = it.body?.string().orEmpty().trim()
            if (serverOnly) body == "ifboard relay ready" else body.startsWith("ifboard relay ok")
        }
    }.getOrDefault(false)

    companion object {
        const val NAME = "ifboard-relay"
        const val ASSET = "ifboard/relay.js"
        // 与 cloudflare/relay/wrangler.toml 保持一致
        private const val COMPAT_DATE = "2026-11-01"
        const val SIGN_UP_URL = "https://dash.cloudflare.com/sign-up"
        /** 打开就是填好权限的「创建令牌」页：编辑 Workers、读取账号名 */
        const val TOKEN_URL = "https://dash.cloudflare.com/profile/api-tokens?permissionGroupKeys=" +
            "%5B%7B%22key%22%3A%22workers_scripts%22%2C%22type%22%3A%22edit%22%7D%2C" +
            "%7B%22key%22%3A%22account_settings%22%2C%22type%22%3A%22read%22%7D%5D" +
            "&accountId=*&zoneId=all&name=Ifboard"
    }
}
