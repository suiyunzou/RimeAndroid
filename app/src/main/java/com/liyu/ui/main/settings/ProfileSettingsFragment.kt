/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.main.settings

import android.net.Uri
import android.provider.DocumentsContract
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import com.liyu.ime.R
import com.liyu.core.data.DataManager
import com.liyu.core.data.DataStorageMode
import com.liyu.core.data.UserDataManager
import com.liyu.data.prefs.AppPrefs
import com.liyu.ui.common.withLoadingDialog
import com.liyu.ui.main.MainViewModel
import com.liyu.ui.settingskit.GlassDialog
import com.liyu.ui.settingskit.SettingsBuilder
import com.liyu.ui.settingskit.SettingsDialogs
import com.liyu.ui.settingskit.SettingsPageFragment
import com.liyu.ui.settingskit.SettingsPalette
import com.liyu.util.ResourceUtils
import com.liyu.util.customFormatTimeInDefault
import com.liyu.util.toast
import io.github.whiredplanck.storageaccess.StorageAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/**
 * 「配置」页面：数据存储方式、外部目录、同步与维护。
 *
 * 行为与旧的 androidx.preference 页面保持一致：
 * - 存储方式切换到「外部同步」且尚未授权目录时，先弹出选目录提示，取消则静默回滚；
 * - 外部目录行只在外部同步模式下可点，目录路径以副标题展示；
 * - 后台同步开关控制间隔行是否可编辑，间隔保存后按需重启后台同步任务；
 * - 维护区保留「浏览应用数据目录」与旧的多选重置流程。
 *
 * 页面顶栏（标题与返回胶囊）由 MainActivity 提供，这里只构建卡片内容。
 */
class ProfileSettingsFragment : SettingsPageFragment() {
    private val viewModel: MainViewModel by activityViewModels()
    private val prefs = AppPrefs.defaultInstance().profile

    /** 与旧页面同一个目录选择库、同一个 Activity Result 入口。 */
    private val storageAccess = StorageAccess(this)

    /** 正在建立「外部同步」：用户取消选目录或导入失败都要回滚到应用专属存储。 */
    private var pendingExternalSyncSetup = false

    /** 首次 onResume 时页面刚构建完，只有之后回到页面才需要重建。 */
    private var pageShown = false

    override fun buildPage(builder: SettingsBuilder) {
        val ctx = requireContext()
        val mode = prefs.dataStorageMode.getValue()

        // 数据存储
        builder.space(12)
        builder.section(ctx.getString(R.string.storage))
        builder.group().let { card ->
            builder.row(
                card,
                ctx.getString(R.string.data_storage_mode),
                // 存储方式名称较长（英文尤其明显），放在副标题里避免挤占标题。
                summary = ctx.getString(mode.stringRes),
            ) { chooseDataStorageMode() }
            val pathRow =
                builder.row(
                    card,
                    ctx.getString(R.string.user_data_dir),
                    // 目录可能很长，放在副标题里换行，不挤占主标题。
                    summary = provideDataPathSummary(),
                ) { promptSelectAnotherDirectory() }
            // 与旧页面一致：只有外部同步模式才能重新选目录。
            applyEnabled(pathRow, mode == DataStorageMode.EXTERNAL_SYNC)
        }

        // 同步
        val backgroundSyncEnabled = prefs.periodicBackgroundSync.getValue()
        builder.space(12)
        builder.section(ctx.getString(R.string.synchronization))
        builder.group().let { card ->
            builder.row(card, ctx.getString(R.string.sync_user_data_immediately)) { syncNow() }
            builder.toggle(
                card,
                ctx.getString(R.string.periodic_background_sync),
                backgroundSyncEnabled,
                summary = backgroundSyncStatus().takeIf { backgroundSyncEnabled },
            ) { enabled ->
                prefs.periodicBackgroundSync.setValue(enabled)
                rerender()
            }
            val intervalRow =
                builder.row(
                    card,
                    ctx.getString(R.string.periodic_background_sync_interval),
                    getString(R.string.minutes_count, prefs.periodicBackgroundSyncInterval.getValue()),
                ) { editSyncInterval() }
            // 与旧页面一致：后台同步关闭时，间隔行置灰不可编辑。
            applyEnabled(intervalRow, backgroundSyncEnabled)
        }

        // 维护
        builder.space(12)
        builder.section(ctx.getString(R.string.maintenance))
        builder.group().let { card ->
            builder.row(
                card,
                ctx.getString(R.string.reset),
                summary = ctx.getString(R.string.reset_hint),
            ) { showResetDialog() }
        }
        builder.space(8)
    }

    override fun onResume() {
        super.onResume()
        if (pageShown) {
            // 目录授权、存储方式可能在系统设置页被改动，回到页面时重建一次。
            rerender()
        } else {
            pageShown = true
        }
        val ctx = requireContext()
        if (UserDataManager.useExternalSync() && !UserDataManager.hasExternalAccess()) {
            ctx.toast(R.string.data_path_permission_revoked)
        }
    }

    // ---------------------------------------------------------------------
    // 数据存储
    // ---------------------------------------------------------------------

    /** 旧页面的 ListPreference：切换即写入，并按新模式决定是否补选目录。 */
    private fun chooseDataStorageMode() {
        if (fileOperationInProgress()) return
        val ctx = requireContext()
        val modes = DataStorageMode.entries
        SettingsDialogs.choose(
            context = ctx,
            title = ctx.getString(R.string.data_storage_mode),
            labels = modes.map { ctx.getString(it.stringRes) },
            selected = modes.indexOf(prefs.dataStorageMode.getValue()).coerceAtLeast(0),
        ) { index -> applyDataStorageMode(modes[index]) }
    }

    private fun applyDataStorageMode(mode: DataStorageMode) {
        if (fileOperationInProgress()) return
        val oldMode = prefs.dataStorageMode.getValue()
        prefs.dataStorageMode.setValue(mode)
        if (
            oldMode == DataStorageMode.APP_STORAGE &&
            mode == DataStorageMode.EXTERNAL_SYNC &&
            !UserDataManager.hasExternalAccess()
        ) {
            promptExternalSyncFolderSelection()
        }
        // 切回应用专属时保留已选目录与授权，切回外部同步无需重新选择。
        rerender()
    }

    /** 外部目录的显示文本：只留末级目录名与授权状态，完整卷路径对用户没有意义。 */
    private fun provideDataPathSummary(): String? {
        val externalRimeDir = prefs.externalRimeTreeUri.getValue()
        if (externalRimeDir.isEmpty()) return null
        val docId = runCatching { DocumentsContract.getTreeDocumentId(Uri.parse(externalRimeDir)) }.getOrNull()
            ?: return null
        val name = docId.substringAfterLast(':').ifBlank { docId }.substringAfterLast('/').ifBlank { docId }
        return if (UserDataManager.hasExternalAccess()) {
            getString(R.string.user_data_dir_granted, name)
        } else {
            getString(R.string.user_data_dir_revoked, name)
        }
    }

    private fun promptSelectAnotherDirectory() {
        if (fileOperationInProgress()) return
        GlassDialog.show(requireContext()) {
            message(getString(R.string.select_another_directory_to_sync))
            buttons(
                cancelLabel = getString(android.R.string.cancel),
                positiveLabel = getString(R.string.select_another_directory),
                onPositive = {
                    // 当前目录要等用户确实选中新目录后才替换。
                    pickDataPath()
                },
            )
        }
    }

    private fun promptExternalSyncFolderSelection() {
        val dialog =
            GlassDialog(requireContext(), SettingsPalette.isNightMode(requireContext())).apply {
                message(getString(R.string.external_sync_select_folder_message))
                buttons(
                    cancelLabel = getString(android.R.string.cancel),
                    positiveLabel = getString(R.string.setup__select_data_path),
                    onCancel = { cancelExternalSyncSetup() },
                    onPositive = {
                        pendingExternalSyncSetup = true
                        pickDataPath()
                    },
                )
            }
        // 与旧 setOnCancelListener 一致：点弹窗外取消也回滚。
        dialog.setOnCancelListener { cancelExternalSyncSetup() }
        dialog.show()
    }

    /** 用户放弃选择目录时回滚到应用专属存储。 */
    private fun cancelExternalSyncSetup() {
        prefs.dataStorageMode.setValue(DataStorageMode.APP_STORAGE)
        rerender()
    }

    /** 建立外部同步失败时回滚，并说明原因。 */
    private fun fallbackToAppStorage() {
        prefs.dataStorageMode.setValue(DataStorageMode.APP_STORAGE)
        GlassDialog.show(requireContext()) {
            message(getString(R.string.external_sync_fallback_app_storage))
            buttons(positiveLabel = getString(android.R.string.ok))
        }
    }

    private fun pickDataPath() {
        launchFileOperation {
            val picked = storageAccess.pickDirectory()
            if (picked == null) {
                // 取消选择不打扰用户；未完成的外部同步切换静默回滚。
                if (pendingExternalSyncSetup) {
                    pendingExternalSyncSetup = false
                    cancelExternalSyncSetup()
                }
                return@launchFileOperation
            }
            val ctx = requireContext()
            val externalSyncSetup = pendingExternalSyncSetup
            pendingExternalSyncSetup = false
            var folderError = false
            withLoadingDialog(ctx) {
                runCatching {
                    withContext(Dispatchers.IO) {
                        UserDataManager.persistTreeUri(picked.uri)
                        // A location that refuses the app folder must not become the sync target.
                        try {
                            UserDataManager.prepareExternalRoot()
                        } catch (error: Exception) {
                            folderError = true
                            throw error
                        }
                        viewModel.rime.runOnReady { deploy() }
                    }
                }.onSuccess {
                    ctx.toast(R.string.setup__data_path_imported)
                }.onFailure {
                    when {
                        folderError -> {
                            // Keep app storage: the picked folder cannot hold the Rime tree.
                            prefs.dataStorageMode.setValue(DataStorageMode.APP_STORAGE)
                            GlassDialog.show(ctx) {
                                message(getString(R.string.setup__liyu_dir_failed))
                                buttons(positiveLabel = getString(android.R.string.ok))
                            }
                        }

                        externalSyncSetup -> fallbackToAppStorage()

                        // 保留用户选中的目录，持续失败时由部署流程自行回退。
                        else -> ctx.toast(R.string.setup__data_path_import_failed)
                    }
                }
            }
            rerender()
        }
    }

    // ---------------------------------------------------------------------
    // 同步
    // ---------------------------------------------------------------------

    private fun syncNow() {
        val ctx = requireContext()
        launchFileOperation {
            withLoadingDialog(ctx) {
                runCatching {
                    viewModel.rime.runOnReady { syncUserData() }
                }.onSuccess { success ->
                    ctx.toast(
                        when {
                            !success -> R.string.sync_user_data_failure

                            UserDataManager.useExternalSync() -> R.string.sync_user_data_success_external

                            else -> R.string.sync_user_data_success
                        },
                    )
                }.onFailure {
                    ctx.toast(R.string.sync_user_data_failure)
                }
            }
        }
    }

    /** 后台同步状态副标题：一行「上次：时间 成功」，不再拼开发术语。 */
    private fun backgroundSyncStatus(): String {
        val lastTime = prefs.lastBackgroundSyncTime.getValue()
        if (lastTime == 0L) return getString(R.string.periodic_background_sync_never)
        val timeText = customFormatTimeInDefault("MM-dd HH:mm", lastTime)
        val statusText = getString(if (prefs.lastBackgroundSyncStatus.getValue()) R.string.success else R.string.failure)
        return getString(R.string.periodic_background_sync_status, timeText, statusText)
    }

    private fun editSyncInterval() {
        val ctx = requireContext()
        val current = prefs.periodicBackgroundSyncInterval.getValue()
        SettingsDialogs.text(
            context = ctx,
            title = ctx.getString(R.string.periodic_background_sync_interval),
            initial = current.toString(),
            hint = current.toString(),
            inputType = InputType.TYPE_CLASS_NUMBER,
        ) { raw ->
            // 与旧 EditTextIntPreference 一致：非数字忽略，低于下限按下限保存。
            val parsed = raw.trim().toIntOrNull()
            if (parsed != null) {
                prefs.periodicBackgroundSyncInterval.setValue(parsed.coerceAtLeast(MIN_SYNC_INTERVAL_MINUTES))
                if (prefs.periodicBackgroundSync.getValue()) {
                    viewModel.restartBackgroundSyncWork.value = true
                }
                rerender()
            }
        }
    }

    // ---------------------------------------------------------------------
    // 维护
    // ---------------------------------------------------------------------

    /** 旧页面的重置流程：多选内置 shared 资源，覆盖写入共享目录。 */
    private fun showResetDialog() {
        if (fileOperationInProgress()) return
        val ctx = requireContext()
        val items = ctx.assets.list("shared") ?: return
        val checked = BooleanArray(items.size) { false }
        val palette = SettingsPalette.paletteOf(ctx)
        val density = ctx.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        GlassDialog.show(ctx) {
            title(ctx.getString(R.string.reset))
            content {
                items.forEachIndexed { index, asset ->
                    // 多选行：GlassDialog 的 choiceRow 是单选样式，这里自绘 ☐/☑ 指示。
                    val indicator =
                        TextView(context).apply {
                            text = if (checked[index]) "☑" else "☐"
                            textSize = 18f
                            setTextColor(palette.muted)
                        }
                    addView(
                        LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            isClickable = true
                            isFocusable = true
                            setPadding(0, dp(11), 0, dp(11))
                            addView(
                                indicator,
                                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(12) },
                            )
                            addView(
                                TextView(context).apply {
                                    text = asset
                                    textSize = 16f
                                    setTextColor(palette.ink)
                                },
                                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                            )
                            setOnClickListener {
                                checked[index] = !checked[index]
                                indicator.text = if (checked[index]) "☑" else "☐"
                                indicator.setTextColor(if (checked[index]) palette.ink else palette.muted)
                            }
                        },
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
                    )
                }
            }
            buttons(
                cancelLabel = ctx.getString(android.R.string.cancel),
                positiveLabel = ctx.getString(android.R.string.ok),
                onPositive = {
                    launchFileOperation {
                        var res = true
                        withLoadingDialog(ctx) {
                            withContext(Dispatchers.IO) {
                                res =
                                    items
                                        .filterIndexed { index, _ -> checked[index] }
                                        .fold(true) { acc, asset ->
                                            val destPath = DataManager.sharedDataDir.resolve(asset).absolutePath
                                            ResourceUtils
                                                .copyFile("shared/$asset", destPath)
                                                .fold({ acc and true }, { acc and false })
                                        }
                            }
                        }
                        ctx.toast(if (res) R.string.reset_success else R.string.reset_failure)
                    }
                },
            )
        }
    }

    private fun applyEnabled(
        view: View,
        enabled: Boolean,
    ) {
        view.isEnabled = enabled
        view.alpha = if (enabled) 1f else 0.45f
        if (!enabled) view.setOnClickListener(null)
    }

    private fun fileOperationInProgress(): Boolean {
        if (!fileOperation.isLocked) return false
        context?.toast(R.string.profile_file_operation_in_progress)
        return true
    }

    private fun launchFileOperation(action: suspend () -> Unit) {
        lifecycleScope.launch {
            if (!fileOperation.tryLock()) {
                context?.toast(R.string.profile_file_operation_in_progress)
                return@launch
            }
            try {
                action()
            } finally {
                fileOperation.unlock()
            }
        }
    }

    companion object {
        /** A dismissed progress prompt must not let a second page start another write. */
        private val fileOperation = Mutex()

        /** 后台同步间隔下限（分钟），与旧 EditTextIntPreference 的 min 一致。 */
        private const val MIN_SYNC_INTERVAL_MINUTES = 15
    }
}
