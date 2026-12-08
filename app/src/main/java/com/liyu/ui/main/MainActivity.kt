/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.main

import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.forEach
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.fragment.NavHostFragment
import com.hjq.permissions.Permission
import com.hjq.permissions.XXPermissions
import com.liyu.ime.BuildConfig
import com.liyu.ime.R
import com.liyu.core.data.UserDataManager
import com.liyu.data.prefs.AppPrefs
import com.liyu.data.soundeffect.SoundEffectManager
import com.liyu.ime.databinding.ActivityMainBinding
import com.liyu.ui.setup.SetupActivity
import com.liyu.ui.settingskit.BackPillDrawable
import com.liyu.ui.settingskit.GlassDialog
import com.liyu.ui.settingskit.Palette
import com.liyu.ui.settingskit.SettingsPalette
import com.liyu.util.item
import com.liyu.util.parcelable
import com.liyu.util.startActivity
import com.liyu.worker.BackgroundSyncWork
import splitties.views.topPadding

class MainActivity : AppCompatActivity() {
    private val viewModel: MainViewModel by viewModels()

    private val uiMode by AppPrefs.defaultInstance().advanced.uiMode

    private lateinit var navController: NavController
    private lateinit var headerPalette: Palette
    private var testInputPanel: TestInputPanel? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        val uiMode =
            when (uiMode) {
                AppPrefs.Advanced.UiMode.AUTO -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                AppPrefs.Advanced.UiMode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                AppPrefs.Advanced.UiMode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
            }
        AppCompatDelegate.setDefaultNightMode(uiMode)
        super.onCreate(savedInstanceState)
        // 设置页不是输入页：窗口一律不自动升起系统输入法（清单里同样声明，双保险），
        // 否则下半屏的动效预览会被键盘挡住。真正的输入框（试用面板、对话框）会显式
        // 调 show(Type.ime())，仍能正常弹。
        window.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
        )
        if (SetupActivity.shouldShowUp()) {
            startActivity<SetupActivity>()
            finish()
            return
        }
        enableEdgeToEdge()
        val binding = ActivityMainBinding.inflate(layoutInflater)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, windowInsets ->
            val systemBars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = windowInsets.getInsets(WindowInsetsCompat.Type.ime())
            binding.root.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                leftMargin = systemBars.left
                rightMargin = systemBars.right
                bottomMargin = maxOf(systemBars.bottom, ime.bottom)
            }
            binding.mainToolbar.root.topPadding = systemBars.top
            windowInsets
        }
        ViewCompat.setWindowInsetsAnimationCallback(
            binding.root,
            object : WindowInsetsAnimationCompat.Callback(DISPATCH_MODE_STOP) {
                override fun onProgress(
                    insets: WindowInsetsCompat,
                    runningAnimations: List<WindowInsetsAnimationCompat?>,
                ): WindowInsetsCompat {
                    val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
                    val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
                    binding.root.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                        bottomMargin = maxOf(systemBars.bottom, ime.bottom)
                    }
                    return insets
                }
            },
        )
        setContentView(binding.root)
        // 主页/设置页没有任何「打开就该输入」的编辑框：把初始焦点留在根容器上，
        // 避免列表项或隐藏的试用面板先抢焦点、顺带把系统键盘顶起来。
        binding.root.isFocusableInTouchMode = true
        binding.root.requestFocus()
        // Same light bar + centred title + 「‹ 返回」 capsule as the redesigned settings pages.
        headerPalette = Palette.of(resolveDarkTheme())
        applyHeaderStyle(binding)
        // show menu icon and other action icons on toolbar
        // don't use `setSupportActionBar(binding.toolbar)` here,
        // because navController would change toolbar title, we need to control it by ourselves
        setupToolbarMenu(binding.mainToolbar.toolbar.menu)
        navController = binding.navHostFragment.getFragment<NavHostFragment>().navController
        navController.graph = NavigationRoute.createGraph(navController)
        binding.mainToolbar.toolbar.setNavigationOnClickListener {
            // prevent navigate up when child fragment has enabled `OnBackPressedCallback`
            if (onBackPressedDispatcher.hasEnabledCallbacks()) {
                onBackPressedDispatcher.onBackPressed()
                return@setNavigationOnClickListener
            }
            // "minimize" the activity if we can't go back
            navController.navigateUp() || onSupportNavigateUp() || moveTaskToBack(false)
        }
        onBackPressedDispatcher.addCallback {
            if (binding.testInputPanel.isVisible) {
                binding.testInputPanel.dismiss()
            } else {
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        }
        testInputPanel = binding.testInputPanel
        viewModel.toolbarTitle.observe(this) {
            binding.mainToolbar.toolbar.title = it
        }
        navController.addOnDestinationChangedListener { _, dest, _ ->
            dest.label?.let { viewModel.setToolbarTitle(it.toString()) }
            // Root page has no back button; child pages get the capsule instead of the old arrow.
            binding.mainToolbar.toolbar.navigationIcon =
                if (dest.hasRoute<NavigationRoute.Main>()) {
                    null
                } else {
                    BackPillDrawable(this, headerPalette)
                }
        }

        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        processIntent(intent)
        checkNotificationPermission()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        processIntent(intent)
    }

    private fun processIntent(intent: Intent?) {
        val action = intent?.action ?: return
        when (action) {
            ACTION_OPEN_HOME -> {
                testInputPanel?.dismiss()
                navController.popBackStack(NavigationRoute.Main, false)
                // Opening the app while another keyboard is selected must offer
                // the guide again, even if it was dismissed earlier in this process.
                SetupActivity.allowRePrompt()
                if (SetupActivity.shouldShowUp()) startActivity<SetupActivity>()
            }

            ACTION_OPEN_LOCAL_RULES -> {
                testInputPanel?.dismiss()
                if (navController.currentDestination?.hasRoute<NavigationRoute.LocalRules>() != true) {
                    navController.popBackStack(NavigationRoute.Main, false)
                    navController.navigate(NavigationRoute.LocalRules)
                }
            }

            Intent.ACTION_MAIN -> {
                SetupActivity.allowRePrompt()
                if (SetupActivity.shouldShowUp()) {
                    startActivity<SetupActivity>()
                }
            }

            Intent.ACTION_RUN -> {
                val route = intent.parcelable<NavigationRoute>(EXTRA_SETTINGS_ROUTE) ?: return
                navController.popBackStack(NavigationRoute.Main, false)
                navController.navigate(route)
            }
        }
    }

    fun showTestKeyboard() {
        testInputPanel?.show(window)
    }

    /** Resolves the same light/dark decision the settings pages use (`advanced.ui_mode`). */
    private fun resolveDarkTheme(): Boolean =
        when (AppPrefs.defaultInstance().advanced.uiMode.getValue()) {
            AppPrefs.Advanced.UiMode.DARK -> true
            AppPrefs.Advanced.UiMode.LIGHT -> false
            else -> SettingsPalette.isNightMode(this)
        }

    /**
     * Turns the old dark `colorPrimary` AppBar into the reference header: page-coloured bar,
     * dark title/icons in light mode, light title/icons in dark mode. The navigation capsule is
     * swapped per destination in the destination listener.
     */
    private fun applyHeaderStyle(binding: ActivityMainBinding) {
        val appBar = binding.mainToolbar.root
        appBar.setBackgroundColor(headerPalette.background)
        appBar.elevation = 0f
        appBar.stateListAnimator = null
        val toolbar = binding.mainToolbar.toolbar
        toolbar.setBackgroundColor(headerPalette.background)
        toolbar.setTitleTextColor(headerPalette.ink)
        toolbar.isTitleCentered = true
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !headerPalette.dark
            isAppearanceLightNavigationBars = !headerPalette.dark
        }
    }

    private fun setupToolbarMenu(menu: Menu) {
        // Home page keeps a clean header: the deploy and test-keyboard icons are
        // gone (the keyboard experience row already covers the test panel).
        menu.item(
            R.string.edit,
            R.drawable.ic_baseline_edit_24,
            iconTint = headerPalette.ink,
            showAsAction = true,
        ) {
            viewModel.toolbarEditButtonOnClickListener.value?.invoke()
        }.apply {
            viewModel.toolbarEditButtonVisible.observe(this@MainActivity) {
                isVisible = it
            }
        }
        menu.item(
            R.string.delete,
            R.drawable.ic_baseline_delete_24,
            iconTint = headerPalette.ink,
            showAsAction = true,
        ) {
            viewModel.toolbarDeleteButtonOnClickListener.value?.invoke()
        }.apply {
            viewModel.toolbarDeleteButtonOnClickListener.observe(this@MainActivity) {
                isVisible = it != null
            }
        }
        menu.forEach { item ->
            // show menu item on demand
            item.isVisible = false
        }
    }

    override fun onPause() {
        super.onPause()
        if (viewModel.restartBackgroundSyncWork.value == true) {
            viewModel.restartBackgroundSyncWork.value = false
            BackgroundSyncWork.forceStart(this)
        }
    }

    override fun onResume() {
        super.onResume()
        if (UserDataManager.isStorageAvailable()) {
            SoundEffectManager.init()
        }
    }

    override fun onStop() {
        super.onStop()
        testInputPanel?.dismiss()
    }

    override fun onDestroy() {
        testInputPanel = null
        super.onDestroy()
    }

    private fun checkNotificationPermission() {
        if (XXPermissions.isGranted(this, Permission.POST_NOTIFICATIONS)) {
            return
        } else {
            GlassDialog.show(this) {
                title(getString(R.string.notification_permission_title))
                message(getString(R.string.notification_permission_message))
                buttons(
                    cancelLabel = getString(android.R.string.cancel),
                    positiveLabel = getString(R.string.grant_permission),
                    onPositive = {
                        XXPermissions
                            .with(this@MainActivity)
                            .permission(Permission.POST_NOTIFICATIONS)
                            .request(null)
                    },
                )
            }
        }
    }

    companion object {
        const val ACTION_OPEN_HOME = "${BuildConfig.APPLICATION_ID}.OPEN_HOME"
        const val ACTION_OPEN_LOCAL_RULES = "${BuildConfig.APPLICATION_ID}.OPEN_LOCAL_RULES"
        const val EXTRA_SETTINGS_ROUTE = "${BuildConfig.APPLICATION_ID}.EXTRA_SETTINGS_ROUTE"
    }
}
