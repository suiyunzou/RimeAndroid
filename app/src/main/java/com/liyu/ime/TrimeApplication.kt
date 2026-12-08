/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Build
import android.os.Process
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import androidx.work.Configuration as WorkConfiguration
import com.liyu.daemon.RimeDaemon
import com.liyu.data.db.ClipboardHelper
import com.liyu.data.db.CollectionHelper
import com.liyu.data.prefs.AppPrefs
import com.liyu.data.prefs.SmartSettingsFacade
import com.liyu.ime.smart.SmartIconSwitcher
import com.liyu.ime.smart.TrimeAppContextHolder
import com.liyu.data.theme.ColorManager
import com.liyu.data.theme.ThemeManager
import com.liyu.receiver.RimeIntentReceiver
import com.liyu.ui.main.LogActivity
import com.liyu.util.isNightMode
import com.liyu.worker.BackgroundSyncWork
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import splitties.systemservices.userManager
import com.liyu.worker.PackAutoUpdateWork
import kotlinx.coroutines.plus
import timber.log.Timber
import java.io.File
import kotlin.system.exitProcess

/**
 * Custom Application class.
 * Application class will only be created once when the app run,
 * so you can init a "global" class here, whose methods serve other
 * classes everywhere.
 *
 * 同时充当 WorkManager 的 [Configuration.Provider]：清单里移除了
 * `androidx.work.WorkManagerInitializer`（默认初始化），因此必须由这里提供配置，
 * `WorkManager.getInstance()` 才会在第一次调用时按需初始化；否则在 Application 里
 * 调度后台任务会抛「WorkManager is not initialized properly」。
 */
class TrimeApplication : Application(), WorkConfiguration.Provider {
    val coroutineScope = MainScope() + CoroutineName("TrimeApplication")

    private val rimeIntentReceiver = RimeIntentReceiver()

    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_USER_UNLOCKED) return
            if (!isDirectBootMode) return
            Timber.d("Device unlocked, app will exit now and restart to normal mode")
            RimeDaemon.getFirstSessionOrNull()?.also {
                // try to shutdown rime gracefully
                RimeDaemon.stopRime()
            }
            exitProcess(0)
        }
    }

    private fun registerBroadcastReceiver() {
        val intentFilter =
            IntentFilter().apply {
                addAction(RimeIntentReceiver.ACTION_DEPLOY)
                addAction(RimeIntentReceiver.ACTION_SYNC_USER_DATA)
            }
        ContextCompat.registerReceiver(
            this,
            rimeIntentReceiver,
            intentFilter,
            PERMISSION_TEST_INPUT_METHOD,
            null,
            ContextCompat.RECEIVER_EXPORTED,
        )
    }

    var isDirectBootMode = false
        private set

    val directBootAwareContext: Context
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isDirectBootMode) {
            createDeviceProtectedStorageContext()
        } else {
            applicationContext
        }

    val externalFilesDir: File
        get() = with(directBootAwareContext) {
            getExternalFilesDir(null) ?: filesDir
        }

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && !userManager.isUserUnlocked) {
            isDirectBootMode = true
            registerReceiver(unlockReceiver, IntentFilter(Intent.ACTION_USER_UNLOCKED))
        }
        val ctx = directBootAwareContext
        TrimeAppContextHolder.attach(ctx)
        SmartIconSwitcher.ensureLauncherAvailable(ctx)

        if (!BuildConfig.DEBUG) {
            Thread.setDefaultUncaughtExceptionHandler { _, e ->
                val crashTime = System.currentTimeMillis()
                val sharedPrefs = PreferenceManager.getDefaultSharedPreferences(ctx)
                val lastCrashTimePrefKey = "last_crash_time"
                val lastCrashTime = sharedPrefs.getLong(lastCrashTimePrefKey, -1L)
                sharedPrefs.edit(commit = true) {
                    putLong(lastCrashTimePrefKey, crashTime)
                }
                if (crashTime - lastCrashTime <= 10_000L) {
                    // continuous crashes within 10 seconds, maybe in a crash loop. just bail
                    exitProcess(10)
                }
                startActivity(
                    Intent(ctx, LogActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                        putExtra(LogActivity.FROM_CRASH, true)
                        // avoid transaction overflow
                        val truncated =
                            e.stackTraceToString().let {
                                if (it.length > MAX_STACKTRACE_SIZE) {
                                    it.take(MAX_STACKTRACE_SIZE) + "<truncated>"
                                } else {
                                    it
                                }
                            }
                        putExtra(LogActivity.CRASH_STACK_TRACE, truncated)
                    },
                )
                exitProcess(10)
            }
        }
        instance = this
        // Off the main thread: the bundled model is about 48 MB. Only seeds an empty active slot.
        coroutineScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                com.liyu.ime.smart.ModelManagerStore(
                    com.liyu.core.data.DataManager.userDataDir,
                ) { from, to -> android.system.Os.rename(from.absolutePath, to.absolutePath) }
                    .seedBundledIfAbsent { ctx.assets.open("local-models/wanxiang-top10m.gram") }
            }.onFailure { Log.w("TrimeApplication", "bundled grammar model not seeded", it) }
        }
        try {
            if (BuildConfig.DEBUG) {
                Timber.plant(
                    object : Timber.DebugTree() {
                        override fun createStackElementTag(element: StackTraceElement): String = "${super.createStackElementTag(element)}|${element.fileName}:${element.lineNumber}"

                        override fun log(
                            priority: Int,
                            tag: String?,
                            message: String,
                            t: Throwable?,
                        ) {
                            super.log(
                                priority,
                                "[${Thread.currentThread().name}] ${tag?.substringBefore('|')}",
                                "${tag?.substringAfter('|')}] $message",
                                t,
                            )
                        }
                    },
                )
            } else {
                Timber.plant(
                    object : Timber.Tree() {
                        override fun log(
                            priority: Int,
                            tag: String?,
                            message: String,
                            t: Throwable?,
                        ) {
                            if (priority < Log.INFO) return
                            Log.println(priority, "[${Thread.currentThread().name}]", message)
                        }
                    },
                )
            }
            val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(ctx)

            Timber.d("isDirectBootMode=$isDirectBootMode")

            val appPrefs = AppPrefs.initDefault(sharedPreferences)
            // record last pid for crash logs
            appPrefs.internal.pid.apply {
                val currentPid = Process.myPid()
                lastPid = getValue()
                Timber.d("Last pid is $lastPid. Set it to current pid: $currentPid")
                setValue(currentPid)
            }
            ClipboardHelper.init(ctx)
            CollectionHelper.init(ctx)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && !isDirectBootMode) {
                AppPrefs.defaultInstance().syncToDeviceEncryptedStorage()
                ThemeManager.syncToDeviceEncryptedStorage()
            }
            // 收敛重复设置：把 smart_input 里与原生重复的键一次性对齐到权威源
            // （深浅色以 advanced.ui_mode 为准），并删除旧键。幂等、逐键隔离，
            // 未迁移时也会把记录留空，不会误写真实数据。
            runCatching {
                val record = SmartSettingsFacade.fromDefault(ctx).migrate()
                if (record.conflicts.isNotEmpty() || record.failures.isNotEmpty()) {
                    Timber.i(
                        "SmartSettings migration: %d conflicts, %d failures",
                        record.conflicts.size,
                        record.failures.size,
                    )
                }
            }.onFailure { Timber.w(it, "SmartSettings migration skipped") }
            registerBroadcastReceiver()
            startWorkManager()
            syncPackAutoUpdate(ctx)
        } catch (e: Exception) {
            e.fillInStackTrace()
            return
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        try {
            ColorManager.onSystemNightModeChange(newConfig.isNightMode())
        } catch (e: Exception) {
            Timber.w(e, "Something wrong on configuration changed")
        }
    }

    private fun startWorkManager() {
        if (isDirectBootMode) return
        coroutineScope.launch {
            // 调度失败不该把启动路径炸掉：WorkManager 可用时它自然会重排，不可用时
            // 只是这次没排上，下次启动或用户在「词库」页拨开关时还会再排。
            runCatching { BackgroundSyncWork.start(directBootAwareContext) }
                .onFailure { recordWorkManagerFailure(it) }
        }
    }

    /**
     * 让「自动更新」开关真正生效：开启则入队周期任务，关闭则确保取消。
     *
     * 这里不手动 `WorkManager.initialize`：本类实现 [Configuration.Provider] 后，
     * `WorkManager.getInstance()` 会在第一次调用时按需初始化，因此调度不再依赖
     * Application 里的初始化顺序；重复调用也不会抛「already initialized」。
     * 直接启动（direct boot）阶段用户存储还没解锁，WorkManager 不可用，直接跳过。
     * 失败只记录一次，不在每次冷启动反复刷同一条异常。
     */
    private fun syncPackAutoUpdate(ctx: Context) {
        if (isDirectBootMode) return
        runCatching { PackAutoUpdateWork.sync(ctx) }
            .onFailure { recordWorkManagerFailure(it) }
    }

    /** WorkManager 这次没排上：只记一次，避免每次冷启动反复刷同一条异常栈。 */
    private fun recordWorkManagerFailure(failure: Throwable) {
        if (workManagerFailureLogged) return
        workManagerFailureLogged = true
        Timber.w("后台任务暂不可调度（WorkManager 不可用）：%s", failure.message ?: failure.javaClass.simpleName)
    }

    /** WorkManager 按需初始化的配置（清单里已移除默认 Initializer）。 */
    override val workManagerConfiguration: WorkConfiguration
        get() = WorkConfiguration.Builder().build()

    companion object {
        private var instance: TrimeApplication? = null
        private var lastPid: Int? = null

        /** WorkManager 调度失败已经记过日志，避免每次冷启动重复打印同一异常。 */
        private var workManagerFailureLogged = false

        fun getInstance() = instance ?: throw IllegalStateException("Trime application is not created!")

        fun getLastPid() = lastPid

        private const val MAX_STACKTRACE_SIZE = 128000

        /**
         * This permission is requested by com.android.shell, makes it possible to start
         * deploy from `adb shell am` command:
         * ```sh
         * adb shell am broadcast -a com.liyu.action.DEPLOY
         * ```
         * https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-7.0.0_r1/packages/Shell/AndroidManifest.xml#67
         *
         * other candidate: android.permission.TEST_INPUT_METHOD requires Android 14
         * https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-14.0.0_r1/packages/Shell/AndroidManifest.xml#628
         */
        const val PERMISSION_TEST_INPUT_METHOD = "android.permission.READ_INPUT_STATE"
    }
}
