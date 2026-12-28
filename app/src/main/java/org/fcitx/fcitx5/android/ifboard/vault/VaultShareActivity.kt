/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 接收浏览器/应用分享的网页链接，作为密码库自动匹配的网址上下文。
 */
package org.fcitx.fcitx5.android.ifboard.vault

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import org.fcitx.fcitx5.android.R

class VaultShareActivity : Activity() {

    companion object {
        const val ACTION_OPEN_VAULT = "org.fcitx.fcitx5.android.vault.OPEN_PANEL"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sharedText = when {
            intent?.action == Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            else -> intent?.dataString
        }.orEmpty()
        val url = VaultCore.firstHttpUrl(sharedText) ?: ""
        if (url.isNotBlank()) {
            VaultSettings.setSharedUrl(this, url)
            VaultSettings.pendingOpenOverlay = true
            val openIntent = Intent(ACTION_OPEN_VAULT).setPackage(packageName)
            sendBroadcast(openIntent)
            Toast.makeText(this, getString(R.string.ifb_vault_share_matched, VaultCore.extractHost(url)), Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(this, getString(R.string.ifb_vault_share_no_url), Toast.LENGTH_LONG).show()
        }
        finish()
        overridePendingTransition(0, 0)
    }
}
