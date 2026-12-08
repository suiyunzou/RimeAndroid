/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

@Suppress("unused")
class NativeAppConventionPlugin : NativeBaseConventionPlugin() {
    /**
     * 预编译库由本仓库自行编译时，源码树不一定存在（jni 第三方源码不入库）。
     * 此时版本号以构建回执为准：回执记录的是产出这些二进制的确切提交。
     *
     * 输出格式 `<版本>-g<提交>`。这两个 BuildConfig 字段当前没有读取方（关于页只显示
     * Const.VERSION_NAME），真正的发行版本走 Rime 的 RIME_DISTRIBUTION_VERSION。
     */
    private val Project.receiptSources: Map<String, String>?
        get() {
            val receipt = file("prebuilt/build-receipt.json")
            if (!receipt.isFile) return null
            val text = receipt.readText()
            val match = Regex("\"sources\"\\s*:\\s*\\{([^}]*)\\}").find(text) ?: return null
            return Regex("\"([A-Za-z0-9_]+)\"\\s*:\\s*\"([^\"]*)\"")
                .findAll(match.groupValues[1])
                .associate { it.groupValues[1] to it.groupValues[2] }
        }

    private fun Project.reportedVersion(versionKey: String, commitKey: String, sourceDir: String): String {
        val sources = receiptSources
        if (sources != null) {
            val version = sources[versionKey]
            val commit = sources[commitKey]
            if (!commit.isNullOrBlank()) {
                return if (version.isNullOrBlank()) commit else "$version-g$commit"
            }
        }
        // 源码树在场时退回按 git 描述取版本。
        return runCmd("git -C $sourceDir describe --tags --long --always --exclude=latest")
    }

    private val Project.librimeVersion: String
        get() = reportedVersion(
            versionKey = "librimeVersion",
            commitKey = "librime",
            sourceDir = "app/src/main/jni/librime",
        )

    private val Project.openccVersion: String
        get() = reportedVersion(
            versionKey = "openccVersion",
            commitKey = "opencc",
            sourceDir = "app/src/main/jni/librime/deps/opencc",
        )

    override fun apply(target: Project) {
        super.apply(target)

        target.pluginManager.apply("com.android.application")

        target.extensions.configure<ApplicationExtension> {
            packaging {
                jniLibs {
                    useLegacyPackaging = true
                    if (target.file("prebuilt/arm64-v8a/librime_jni.so").isFile) keepDebugSymbols.add("**/*.so")
                }
            }
            defaultConfig {
                buildConfigField("String", "LIBRIME_VERSION", "\"${target.librimeVersion}\"")
                buildConfigField("String", "OPENCC_VERSION", "\"${target.openccVersion}\"")
            }
        }
    }
}
