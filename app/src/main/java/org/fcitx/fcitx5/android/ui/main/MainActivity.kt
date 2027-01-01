/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.core.view.updateLayoutParams
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.fragment.NavHostFragment
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.databinding.ActivityMainBinding
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.showWarm
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.ui.main.settings.category.SettingsCategory
import org.fcitx.fcitx5.android.ui.main.settings.category.TryKeyboardBar
import org.fcitx.fcitx5.android.ui.setup.SetupActivity
import org.fcitx.fcitx5.android.utils.InputMethodUtil
import org.fcitx.fcitx5.android.utils.navigateWithAnim
import org.fcitx.fcitx5.android.utils.parcelable
import org.fcitx.fcitx5.android.utils.startActivity
import splitties.views.topPadding

open class MainActivity : AppCompatActivity() {

    private val viewModel: MainViewModel by viewModels()

    private lateinit var navController: NavController

    private lateinit var toolbarView: androidx.appcompat.widget.Toolbar

    /** 横屏：左边分类、右边内容 */
    private var twoPane = false

    /** 右边打开的是哪个分类 */
    var openCategory: SettingsCategory? = null
        private set

    /** 右边那一页是自动打开的，不是用户点的：转回竖屏时照旧停在首页 */
    private var autoOpened = false

    private val sidebar: MainFragment?
        get() = supportFragmentManager.findFragmentById(R.id.sidebar) as? MainFragment

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WarmPaperUi.enableEdgeToEdge(this)
        val binding = ActivityMainBinding.inflate(layoutInflater)
        toolbarView = binding.toolbar
        twoPane = WarmPaperUi.isTwoPane(this)
        savedInstanceState?.let { s ->
            openCategory = s.getString(STATE_CATEGORY)?.let { name -> SettingsCategory.entries.firstOrNull { it.name == name } }
            autoOpened = s.getBoolean(STATE_AUTO_OPENED)
            routeFromKeyboard = s.getBoolean(STATE_FROM_KEYBOARD)
        }
        if (twoPane) {
            binding.sidebar.visibility = View.VISIBLE
            binding.sidebar.updateLayoutParams { width = WarmPaperUi.sidebarWidth(this@MainActivity) }
            binding.sidebarLine.visibility = View.VISIBLE
            binding.sidebarLine.setBackgroundColor(WarmPaperUi.palette(this).divider)
        }
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, windowInsets ->
            val statusBars = windowInsets.getInsets(WindowInsetsCompat.Type.statusBars())
            val navBars = windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars())
            // 横屏时摄像头在左边或右边，也要让开
            val cutout = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val left = maxOf(navBars.left, cutout.left)
            val right = maxOf(navBars.right, cutout.right)
            val contentLeft = if (twoPane) 0 else left
            // 左栏的底色和选中的色条铺到屏幕边，只有图标和文字让开摄像头
            if (twoPane) binding.sidebar.updateLayoutParams { width = WarmPaperUi.sidebarWidth(this@MainActivity) + left }
            binding.navHostFragment.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                leftMargin = contentLeft
                rightMargin = right
            }
            binding.toolbar.setPadding(contentLeft, statusBars.top, right, 0)
            windowInsets
        }
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        val oldSidebar = sidebar
        if (twoPane && oldSidebar == null) {
            supportFragmentManager.beginTransaction().replace(R.id.sidebar, MainFragment.sidebar()).commitNow()
        } else if (!twoPane && oldSidebar != null) {
            supportFragmentManager.beginTransaction().remove(oldSidebar).commitNow()
        }
        WarmPaperUi.styleGlassToolbar(binding.toolbar)
        // always show toolbar back arrow icon
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        val navHost = binding.navHostFragment.getFragment<NavHostFragment>()
        navController = navHost.navController
        navHost.childFragmentManager.registerFragmentLifecycleCallbacks(
            object : FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentViewCreated(
                    fm: FragmentManager,
                    f: Fragment,
                    v: View,
                    savedInstanceState: Bundle?
                ) {
                    // 切换时两页叠在一起，都要有底色才不会透出对方的字
                    if (f.parentFragment === navHost && (v.background == null || (v.background as? ColorDrawable)?.color == Color.TRANSPARENT)) {
                        v.setBackgroundColor(WarmPaperUi.palette(v.context).canvas)
                    }
                    if (f !is PaddingPreferenceFragment && f !is MainFragment && f.parentFragment === navHost) {
                        // 这类页面没有大标题，顶栏上的标题一直显示
                        toolbarView.setTag(R.id.ifb_toolbar_owner, null)
                        WarmPaperUi.setToolbarScroll(toolbarView, 0)
                        val applyTop = {
                            val h = toolbarView.height
                            if (h > 0) v.topPadding = h
                        }
                        if (toolbarView.height > 0) applyTop() else toolbarView.doOnLayout { applyTop() }
                    }
                }
            },
            false
        )
        navController.graph = SettingsRoute.createGraph(navController)
        viewModel.toolbarTitle.observe(this) {
            supportActionBar!!.title = it
        }
        viewModel.toolbarShadow.observe(this) {
            binding.toolbar.elevation = 0f // Material 3: flat top app bar
        }
        navController.addOnDestinationChangedListener { _, dest, _ ->
            val isHome = dest.hasRoute<SettingsRoute.Index>()
            // 回首页时顶栏正在淡出，这时改字会看到它跳一下
            val underHome = navController.previousBackStackEntry?.destination?.hasRoute<SettingsRoute.Index>() == true
            // 自己点进了更深的一页，转屏时就该留在那里
            if (!isHome && !underHome) autoOpened = false
            if (!isHome) {
                dest.label?.let { viewModel.setToolbarTitle(it.toString()) }
                // 左边就有分类列表，右边第一层不用再返回
                supportActionBar?.setDisplayHomeAsUpEnabled(!(twoPane && underHome))
                val category = SettingsCategory.entries.firstOrNull { dest.hasRoute(it.route()::class) }
                    ?: if (dest.hasRoute<SettingsRoute.KeyboardLanguageDetail>()) SettingsCategory.Languages else null
                if (category != null || underHome) openCategory = category
                sidebar?.showSelected(openCategory)
            }
            // 首页的大标题跟着内容一起滚动，不占一条顶栏
            fadeToolbar(!isHome || twoPane)
            if (isHome && twoPane) toolbarView.post { fillDetail() }
            if (dest.hasRoute<SettingsRoute.Theme>()) {
                viewModel.disableToolbarShadow()
            } else {
                viewModel.enableToolbarShadow()
            }
        }
        // 转屏重建时不能再处理一遍，否则会跳回刚打开时的那一页
        if (savedInstanceState == null) processIntent(intent)
        if (twoPane) {
            fillDetail()
        } else if (autoOpened) {
            autoOpened = false
            navController.popBackStack(SettingsRoute.Index, false)
        }
        // Ifboard: a page opened from the keyboard menu goes straight back to the app being typed in
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val underHome = navController.previousBackStackEntry?.destination?.hasRoute<SettingsRoute.Index>() == true
                if (routeFromKeyboard && underHome) {
                    finish()
                } else if (twoPane && underHome) {
                    // 右边已经是第一层，再返回就是离开
                    if (!moveTaskToBack(false)) finish()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })
    }

    /** 双栏时右边不能空着：接着上次看的分类，没有就打开第一个 */
    private fun fillDetail() {
        if (!twoPane || isDestroyed) return
        if (navController.currentDestination?.hasRoute<SettingsRoute.Index>() != true) return
        val category = openCategory ?: if (InputMethodUtil.isEnabled() && InputMethodUtil.isSelected()) {
            SettingsCategory.Languages
        } else SettingsCategory.Common
        showInDetail(category)
        autoOpened = true
    }

    /** 点了左边的分类或搜索结果：换掉右边整页，不带滑动动画 */
    fun showInDetail(category: SettingsCategory, highlightKey: String? = null) {
        autoOpened = false
        val here = navController.currentDestination
        if (highlightKey == null && here?.hasRoute(category.route()::class) == true) return
        navController.navigate(category.route(highlightKey)) {
            popUpTo<SettingsRoute.Index> { inclusive = false }
        }
    }

    /** 双栏下从搜索结果直接打开指定二级路由，同时保持左侧分类高亮 */
    fun showRouteInDetail(category: SettingsCategory, route: SettingsRoute) {
        autoOpened = false
        openCategory = category
        sidebar?.showSelected(category)
        navController.navigate(route) {
            popUpTo<SettingsRoute.Index> { inclusive = false }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (TryKeyboardBar.dispatchOutsideTouch(this, ev)) return true
        return super.dispatchTouchEvent(ev)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_CATEGORY, openCategory?.name)
        outState.putBoolean(STATE_AUTO_OPENED, autoOpened)
        outState.putBoolean(STATE_FROM_KEYBOARD, routeFromKeyboard)
    }

    private var toolbarShown: Boolean? = null

    /** 顶栏跟着页面一起淡入淡出 */
    private fun fadeToolbar(show: Boolean) {
        if (toolbarShown == show) return
        val first = toolbarShown == null
        toolbarShown = show
        toolbarView.animate().cancel()
        if (first || AppPrefs.getInstance().advanced.disableAnimation.getValue()) {
            toolbarView.alpha = 1f
            toolbarView.visibility = if (show) View.VISIBLE else View.INVISIBLE
            return
        }
        if (show) {
            if (toolbarView.visibility != View.VISIBLE) toolbarView.alpha = 0f
            toolbarView.visibility = View.VISIBLE
            toolbarView.animate().alpha(1f).setDuration(180).withEndAction(null)
        } else {
            toolbarView.animate().alpha(0f).setDuration(180).withEndAction {
                toolbarView.visibility = View.INVISIBLE
                toolbarView.alpha = 1f
            }
        }
    }

    private var routeFromKeyboard = false

    /** 从新手引导里打开的：不弹那几个首次询问，引导后面会问到 */
    protected open val fromGuide = false

    /** 引导页刚要打开：这些弹窗等走完引导回来再问，免得压在下面，引导里还会重复问 */
    private var setupOpening = false
    private var notificationAsked = false

    override fun onResume() {
        super.onResume()
        if (fromGuide) return
        if (setupOpening) {
            setupOpening = false
            return
        }
        if (!notificationAsked) {
            notificationAsked = true
            checkNotificationPermission()
        }
        promptBackgroundStart()
        if (bgStartDialog?.isShowing != true && !promptHalfway() && !promptJoinLogin() && !promptRedownload()) promptGrammarModel()
        org.fcitx.fcitx5.android.ifboard.IfboardSync.maybeAutoSync(applicationContext)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        val navHost = supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as? NavHostFragment
        val current = navHost?.childFragmentManager?.primaryNavigationFragment
        (sidebar ?: current as? MainFragment)?.takeIf { it.view != null }?.refreshDynamicState()
    }

    private var halfwayDialog: androidx.appcompat.app.AlertDialog? = null
    private var halfwayAsked = false

    /** 上次恢复换到一半被关掉了：词库可能新旧混着，带去换回来。返回要不要由它先问 */
    private fun promptHalfway(): Boolean {
        if (halfwayDialog?.isShowing == true) return true
        if (halfwayAsked || !org.fcitx.fcitx5.android.data.UserDataManager.halfway) return false
        halfwayAsked = true
        halfwayDialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("上次恢复没有做完")
            .setMessage("词库和剪贴板可能未完全恢复。请撤销上次恢复或重新恢复备份。")
            .setPositiveButton("去处理") { _, _ ->
                val host = supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as? NavHostFragment
                host?.navController?.navigate(org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute.CategoryBackup("ifb_adv_undo_restore"))
            }
            .setNegativeButton("以后再说", null)
            .create()
            .also { it.showWarm() }
        return true
    }

    private var redownloadDialog: androidx.appcompat.app.AlertDialog? = null

    /** 恢复备份后第一次打开：列出还缺的词库和模型。返回要不要由它先问 */
    private fun promptRedownload(): Boolean {
        val rd = org.fcitx.fcitx5.android.ifboard.Redownload
        if (redownloadDialog?.isShowing == true) return true
        if (!rd.shouldAsk(this)) return false
        lifecycleScope.launch {
            val left = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { rd.missing(applicationContext) }
            if (redownloadDialog?.isShowing == true || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@launch
            if (left.isEmpty()) return@launch rd.asked(applicationContext)
            redownloadDialog = org.fcitx.fcitx5.android.ui.main.settings.category.BackupDialogs
                .offerDownloads(this@MainActivity, left) { rd.asked(applicationContext) }
        }
        return true
    }

    private var gramDialog: androidx.appcompat.app.AlertDialog? = null

    /** Ifboard: the grammar model is not in the APK; offer it once, the settings page has it afterwards */
    private fun promptGrammarModel() {
        val gm = org.fcitx.fcitx5.android.ifboard.GrammarModel
        val sp = androidx.preference.PreferenceManager.getDefaultSharedPreferences(this)
        if (gramDialog?.isShowing == true || sp.getBoolean(gm.PREF_ASKED, false)) return
        if (gm.installed(this) || gm.busy) {
            sp.edit().putBoolean(gm.PREF_ASKED, true).apply(); return
        }
        fun download(kind: org.fcitx.fcitx5.android.ifboard.GrammarModel.Kind) {
            gm.start(this, kind)
            android.widget.Toast.makeText(this, "已开始下载，进度可在「词库与联想」里查看", android.widget.Toast.LENGTH_LONG).show()
        }
        gramDialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("下载语法模型？")
            .setMessage(
                "语法模型用于优化整句候选。万象模型约 366 MB，Qwen 小模型约 20 MB。\n\n" +
                        "下载后自动配置，应用升级时保留。" +
                        "语法模型为可选项，可稍后在「词库与联想」中下载。"
            )
            .setPositiveButton("小模型") { _, _ -> download(org.fcitx.fcitx5.android.ifboard.GrammarModel.Kind.QWEN) }
            .setNeutralButton("万象") { _, _ -> download(org.fcitx.fcitx5.android.ifboard.GrammarModel.Kind.WANXIANG) }
            .setNegativeButton("暂不") { _, _ -> }
            .setOnDismissListener { sp.edit().putBoolean(gm.PREF_ASKED, true).apply() }
            .create()
            .showWarm()
    }

    private var joinLoginDialog: androidx.appcompat.app.AlertDialog? = null

    /** 扫码配对后整份搬了设置：密码和登录不会搬过来，提醒在这台上登录 */
    private fun promptJoinLogin(): Boolean {
        if (joinLoginDialog?.isShowing == true) return true
        val join = org.fcitx.fcitx5.android.ui.setup.JoinActivity
        val m = join.takeLogin(this) ?: return false
        joinLoginDialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("还要登录 ${m.label}")
            .setMessage("设置已经搬过来了。" + join.loginHint(m))
            .setPositiveButton("去登录") { _, _ -> startActivity(join.loginIntent(this, m)) }
            .setNegativeButton("以后再说", null)
            .create()
            .showWarm()
        return true
    }

    private var bgStartDialog: androidx.appcompat.app.AlertDialog? = null

    /** Ifboard: vivo / Xiaomi block pages opened from the keyboard until "后台弹出界面" is allowed */
    private fun promptBackgroundStart() {
        val bg = org.fcitx.fcitx5.android.ifboard.BackgroundStart
        val version = org.fcitx.fcitx5.android.BuildConfig.VERSION_NAME
        if (bgStartDialog?.isShowing == true || !bg.shouldPrompt(this, version)) return
        val brand = if (bg.vendor == org.fcitx.fcitx5.android.ifboard.BackgroundStart.Vendor.Vivo) "vivo" else "小米"
        bgStartDialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("允许从键盘打开页面")
            .setMessage(
                "$brand 系统默认禁止新装的应用「后台弹出界面」，所以键盘上的设置按钮、菜单里的选项、" +
                        "剪贴板编辑和语音的麦克风授权都打不开。\n\n" +
                        "点「去开启」，在权限页里打开「后台弹出界面」即可，只需要设置一次。"
            )
            .setPositiveButton("去开启") { _, _ -> bg.openPermissionPage(this) }
            .setNegativeButton("以后再说") { _, _ -> bg.snooze(this, version) }
            .create()
            .showWarm()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        processIntent(intent)
    }

    override fun onSupportNavigateUp(): Boolean {
        // prevent navigate up when child fragment has enabled `OnBackPressedCallback`
        if (onBackPressedDispatcher.hasEnabledCallbacks()) {
            onBackPressedDispatcher.onBackPressed()
            return true
        }
        // "minimize" the activity if we can't go back
        return navController.navigateUp() || super.onSupportNavigateUp() || moveTaskToBack(false)
    }

    private fun processIntent(intent: Intent?) {
        val action = intent?.action ?: return
        when (action) {
            Intent.ACTION_MAIN -> if (SetupActivity.shouldShowUp(this)) {
                setupOpening = true
                startActivity<SetupActivity>()
            }
            Intent.ACTION_VIEW -> intent.data?.let {
                AlertDialog.Builder(this)
                    .setTitle(R.string.pinyin_dict)
                    .setMessage(R.string.whether_import_dict)
                    .setNegativeButton(android.R.string.cancel) { _, _ -> }
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        navController.popBackStack(SettingsRoute.Index, false)
                        navController.navigateWithAnim(SettingsRoute.PinyinDict(it))
                    }
                    .create()
                    .showWarm()
            }
            Intent.ACTION_RUN -> {
                val route = intent.parcelable<SettingsRoute>(EXTRA_SETTINGS_ROUTE) ?: return
                routeFromKeyboard = true
                navController.popBackStack(SettingsRoute.Index, false)
                navController.navigateWithAnim(route)
            }
        }
    }

    private var needNotifications by AppPrefs.getInstance().internal.needNotifications

    private fun checkNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                needNotifications = true
                return
            }
            // do not ask again if user denied the request
            if (!needNotifications) return
            // always show a dialog to explain why we need notification permission,
            // regardless of `shouldShowRequestPermissionRationale(...)`
            AlertDialog.Builder(this)
                .setIconAttribute(android.R.attr.alertDialogIcon)
                .setTitle(R.string.notification_permission_title)
                .setMessage(R.string.notification_permission_message)
                .setNegativeButton(R.string.i_do_not_need_it) { _, _ ->
                    // do not ask again if user denied the request
                    needNotifications = false
                }
                .setPositiveButton(R.string.grant_permission) { _, _ ->
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
                }
                .create()
                .showWarm()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 0) return
        // do not ask again if user denied the request
        needNotifications = grantResults.getOrNull(0) == PackageManager.PERMISSION_GRANTED
    }

    override fun onStop() {
        // 连接已断开（引擎在别处被停止等）时跳过保存，不能让整个应用崩溃
        runCatching {
            viewModel.fcitx.runIfReady {
                save()
            }
        }.onFailure { timber.log.Timber.w(it, "skip save on stop") }
        super.onStop()
    }

    companion object {
        private const val STATE_CATEGORY = "ifb_open_category"
        private const val STATE_AUTO_OPENED = "ifb_auto_opened"
        private const val STATE_FROM_KEYBOARD = "ifb_from_keyboard"
        const val EXTRA_SETTINGS_ROUTE = "${BuildConfig.APPLICATION_ID}.EXTRA_SETTINGS_ROUTE"
    }

}
