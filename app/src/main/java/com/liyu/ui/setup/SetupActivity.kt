/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.setup

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isGone
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.liyu.ime.R
import com.liyu.core.data.DataStorageMode
import com.liyu.core.data.UserDataManager
import com.liyu.data.prefs.AppPrefs
import com.liyu.ime.databinding.ActivitySetupBinding
import com.liyu.ui.main.MainActivity
import com.liyu.ui.settingskit.GlassDialog
import com.liyu.ui.setup.SetupPage.Companion.firstUndonePage
import com.liyu.ui.setup.SetupPage.Companion.hasUndonePage
import com.liyu.ui.setup.SetupPage.Companion.isLastPage
import com.liyu.util.InputMethodUtils
import com.liyu.util.startActivity
import com.liyu.util.toast
import io.github.whiredplanck.storageaccess.StorageAccess
import kotlinx.coroutines.launch

class SetupActivity : FragmentActivity() {
    private lateinit var viewPager: ViewPager2

    private lateinit var stepIndicator: TextView
    private lateinit var prevButton: Button
    private lateinit var nextButton: Button

    private val storageAccess = StorageAccess(this)
    private val prefs = AppPrefs.defaultInstance().profile

    /**
     * Step whose system screen or dialog the guide just opened.
     *
     * When the user comes back with that state settled the guide moves on by
     * itself instead of asking for the same confirmation twice.
     */
    private var awaitingSystemAction: SetupPage? = null

    /** Remembers that [page] sent the user into a system screen. */
    fun awaitSystemAction(page: SetupPage) {
        awaitingSystemAction = page
    }

    fun pickDataPath() {
        lifecycleScope.launch {
            val picked = storageAccess.pickDirectory() ?: return@launch
            // Create the app-owned folder before the choice is committed: a location that
            // refuses it must not leave the app pointing at an unusable directory.
            val prepared = runCatching {
                UserDataManager.persistTreeUri(picked.uri)
                UserDataManager.prepareExternalRoot()
            }
            if (prepared.isFailure) {
                UserDataManager.markStorageChosen(DataStorageMode.APP_STORAGE)
                refreshCurrentFragment()
                updateButtons()
                GlassDialog.show(this@SetupActivity) {
                    message(getString(R.string.setup__liyu_dir_failed))
                    buttons(positiveLabel = getString(R.string.ok))
                }
                return@launch
            }
            runCatching {
                check(UserDataManager.sync())
                refreshCurrentFragment()
                updateButtons()
                toast(R.string.setup__data_path_imported)
                advanceFromCurrentPage()
            }.onFailure {
                // Keep the picked folder: the user is not forced to pick again, and a folder that
                // keeps failing makes the deploy path fall back to app-specific storage on its own.
                refreshCurrentFragment()
                updateButtons()
                toast(R.string.setup__data_path_import_failed)
            }
        }
    }

    fun refreshCurrentFragment() {
        val fragment = supportFragmentManager.findFragmentByTag("f${viewPager.currentItem}")
        (fragment as? SetupFragment)?.sync()
    }

    private fun completeSetup() {
        // 完成向导：记下「走完过」，并补齐存储选择。这个标记不再决定冷启动是否弹向导
        // （那只看本应用是不是默认输入法），保留它是为了记录用户确实完成过。
        prefs.setupGuideDismissed.setValue(true)
        if (!UserDataManager.isStorageChoiceDone()) {
            UserDataManager.markStorageChosen(DataStorageMode.APP_STORAGE)
        }
        startActivity<MainActivity>()
        finish()
    }

    /** Move to the next unfinished page after the current one, if any. */
    private fun advanceFromCurrentPage() {
        val next = firstUndoneAfter(viewPager.currentItem)
        if (next != null) {
            viewPager.currentItem = next.ordinal
        } else if (viewPager.currentItem != SetupPage.entries.size - 1) {
            viewPager.currentItem = viewPager.currentItem + 1
        } else {
            completeSetup()
        }
    }

    private fun firstUndoneAfter(position: Int): SetupPage? =
        SetupPage.firstUndoneAfter(position, SetupPage.entries.map { it.isDone() })

    companion object {
        private var shown = false

        /**
         * Whether this launch should open the guide.
         *
         * 只有「本应用还没成为系统默认输入法」才弹：已经是默认时冷启动直接进主界面。
         * 向导存在的意义就是把用户送回系统输入法页，所以它不再因为「首次设置没做完」
         * 反复出现；`shown` 保证同一个进程只弹一次。
         */
        fun shouldShowUp() = SetupPage.shouldPrompt(
            wrongIme = !InputMethodUtils.checkIsTrimeSelected(),
            shown = shown,
        )

        /**
         * Lets the guide pop up again when the user comes back to the app while
         * another input method is selected, in the same process.
         *
         * Only the launcher entry resets the flag, so finishing the guide cannot
         * bounce back into it from [completeSetup].
         */
        fun allowRePrompt() {
            shown = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val binding = ActivitySetupBinding.inflate(layoutInflater)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, windowInsets ->
            val sysBars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.root.setPadding(
                sysBars.left,
                sysBars.top,
                sysBars.right,
                sysBars.bottom,
            )
            windowInsets
        }
        setContentView(binding.root)
        stepIndicator = binding.stepIndicator
        prevButton =
            binding.prevButton.apply {
                text = getString(R.string.setup__prev)
                setOnClickListener { viewPager.currentItem = (viewPager.currentItem - 1).coerceAtLeast(0) }
            }
        nextButton =
            binding.nextButton.apply {
                setOnClickListener {
                    if (viewPager.currentItem != SetupPage.entries.size - 1) {
                        viewPager.currentItem += 1
                    } else {
                        completeSetup()
                    }
                }
            }
        viewPager = binding.viewpager
        viewPager.adapter = Adapter()
        viewPager.registerOnPageChangeCallback(
            object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) = updateButtons()
            },
        )
        // Start on the first unfinished page so a resumed guide continues where it
        // stopped; a fresh install lands on the input-method step.
        firstUndonePage()?.let { viewPager.currentItem = it.ordinal }
        updateButtons()
        shown = true
    }

    fun updateButtons() {
        val allDone = !hasUndonePage()
        val isFirstPage = viewPager.currentItem == 0
        val isLastPage = viewPager.currentItem.isLastPage()
        val page = SetupPage.entries[viewPager.currentItem]
        // 第一步（设为当前输入法）没有跳过出口：没选中笠语之前「下一步」不可用。
        val stepSettled = page != SetupPage.Select || page.isDone()

        // Browsing must never be locked: the storage page used to gate the whole
        // guide, so a fresh install could not reach the other steps at all.
        viewPager.isUserInputEnabled = true
        viewPager.offscreenPageLimit = 1

        prevButton.isGone = isFirstPage
        nextButton.text = getString(if (isLastPage) R.string.done else R.string.setup__next)
        nextButton.isGone = false
        nextButton.isEnabled = stepSettled
        nextButton.alpha = if (stepSettled) 1f else .45f
        stepIndicator.text = if (allDone) {
            getString(R.string.setup__step_indicator, viewPager.currentItem + 1, SetupPage.entries.size)
        } else if (!stepSettled) {
            getString(R.string.setup__waiting_for_ime)
        } else {
            getString(R.string.setup__step_indicator, viewPager.currentItem + 1, SetupPage.entries.size)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        for (fragment in supportFragmentManager.fragments) {
            if (fragment.isVisible) (fragment as? SetupFragment)?.sync()
        }
        updateButtons()
        // The step that opened a system screen reports its own result there, so
        // hand over to the next pending step as soon as the state is settled. The
        // user never has to press the same button a second time.
        val awaited = awaitingSystemAction ?: return
        awaitingSystemAction = null
        if (!awaited.isDone()) return
        toast(R.string.setup__step_done)
        advanceFromCurrentPage()
    }

    override fun onResume() {
        super.onResume()
    }

    private inner class Adapter : FragmentStateAdapter(this) {
        override fun getItemCount(): Int = SetupPage.entries.size

        override fun createFragment(position: Int): Fragment = SetupFragment().apply {
            arguments = bundleOf("page" to SetupPage.entries[position])
        }
    }
}
