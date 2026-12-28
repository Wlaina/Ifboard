/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 可选的浏览器地址栏网址识别服务。
 * 仅在主流浏览器前台时读取顶部地址栏（url_bar / address_bar 等）文本，用于密码库网址匹配；
 * 不读取密码框、不记录按键、不上传任何数据。
 */
package org.fcitx.fcitx5.android.ifboard.vault

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class VaultUrlAccessibilityService : AccessibilityService() {
    private var lastScanAt = 0L
    private var lastPkg = ""
    private var lastUrl = ""

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!VaultSettings.isEnabled(this)) return
        event ?: return
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg !in BROWSER_PACKAGES) return
        val now = System.currentTimeMillis()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            if (pkg == lastPkg && now - lastScanAt < 1500) return
        }
        lastScanAt = now
        lastPkg = pkg
        val rootNode = runCatching { rootInActiveWindow }.getOrNull() ?: return
        val text = findAddressBarText(rootNode)
        if (!text.isNullOrBlank() && (text.contains("http") || '.' in text)) {
            val host = VaultCore.extractHost(text)
            if (host.isNotBlank()) {
                val cleanUrl = "https://$host"
                if (cleanUrl != lastUrl || pkg != lastPkg) {
                    lastUrl = cleanUrl
                }
                VaultSettings.setDetectedUrl(applicationContext, cleanUrl, pkg)
            }
        }
    }

    private fun findAddressBarText(root: AccessibilityNodeInfo): String? {
        val ids = listOf(
            "com.android.chrome:id/url_bar",
            "org.mozilla.firefox:id/mozac_browser_toolbar_url_view",
            "org.mozilla.firefox:id/url_bar",
            "com.brave.browser:id/url_bar",
            "com.microsoft.emmx:id/url_bar",
            "mark.via:id/url",
            "mark.via:id/search_bar",
            "com.quark.browser:id/url_bar",
            "com.UCMobile:id/url_bar",
            "url_bar", "address_bar", "search_bar", "omnibox_text_view"
        )
        for (id in ids) {
            val fullId = if (id.contains(":")) id else {
                val pkg = root.packageName?.toString().orEmpty()
                if (pkg.isBlank()) continue else "$pkg:id/$id"
            }
            val nodes = runCatching { root.findAccessibilityNodeInfosByViewId(fullId) }.getOrNull() ?: continue
            for (n in nodes) {
                val t = nodeText(n)
                if (!t.isNullOrBlank() && VaultCore.extractHost(t).isNotEmpty()) return t
            }
        }
        // 兜底：在屏幕上方 18% 高度内找第一个像网址的 EditText/TextView 文本
        return findTopAddressText(root)
    }

    private fun findTopAddressText(node: AccessibilityNodeInfo): String? {
        runCatching {
            val rect = android.graphics.Rect()
            node.getBoundsInScreen(rect)
            val screenH = resources.displayMetrics.heightPixels
            if (rect.bottom in 1..(screenH * 0.18f).toInt() && node.text != null) {
                val s = node.text.toString()
                val host = VaultCore.extractHost(s)
                if (host.isNotEmpty() && host.contains('.')) return s
            }
        }
        for (i in 0 until node.childCount) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            val found = findTopAddressText(child)
            if (!found.isNullOrBlank()) return found
        }
        return null
    }

    private fun nodeText(n: AccessibilityNodeInfo): String? = runCatching {
        n.text?.toString() ?: n.contentDescription?.toString()
    }.getOrNull()

    override fun onInterrupt() {}

    companion object {
        val BROWSER_PACKAGES = setOf(
            "com.android.chrome", "com.chrome.beta", "com.chrome.dev", "com.chrome.canary",
            "org.mozilla.firefox", "org.mozilla.firefox_beta", "org.mozilla.focus", "org.mozilla.fennec_fdroid",
            "com.brave.browser", "com.microsoft.emmx", "com.opera.browser", "com.opera.mini.native",
            "mark.via", "mark.via.gp", "com.quark.browser", "com.UCMobile", "com.UCMobile.intl",
            "com.android.browser", "com.miui.browser", "com.vivo.browser", "com.bbk.browser",
            "com.huawei.browser", "com.heytap.browser", "com.coloros.browser", "app.vanadium.browser"
        )

        fun isAccessibilityServiceEnabled(ctx: Context): Boolean {
            val enabled = runCatching {
                Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            }.getOrNull().orEmpty()
            val fullClassName = VaultUrlAccessibilityService::class.java.name
            val expected = "${ctx.packageName}/$fullClassName"
            for (part in enabled.split(':')) {
                if (part.equals(expected, ignoreCase = true)) return true
            }
            return false
        }
    }
}
