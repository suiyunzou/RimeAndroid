// SPDX-FileCopyrightText: 2015 - 2024 Rime community
//
// SPDX-License-Identifier: GPL-3.0-or-later

import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import org.gradle.api.DefaultTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileType
import org.gradle.api.tasks.IgnoreEmptyDirectories
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.register
import org.gradle.work.ChangeType
import org.gradle.work.Incremental
import org.gradle.work.InputChanges
import org.jetbrains.kotlin.com.google.common.hash.Hashing
import org.jetbrains.kotlin.com.google.common.io.Files
import java.io.File
import java.nio.charset.Charset

class DataChecksumsPlugin : Plugin<Project> {
    companion object {
        const val TASK = "generateDataChecksums"
        const val FILE_NAME = "checksums.json"
    }

    override fun apply(target: Project) {
        val generateChecksums = target.tasks.register<DataChecksumsTask>(TASK) {
            inputDir.set(target.assetsDir)
            outputDir.set(target.layout.buildDirectory.dir("generated/assets/rimeChecksums"))
        }
        target.extensions.configure<ApplicationAndroidComponentsExtension> {
            onVariants { variant ->
                variant.sources.assets?.addGeneratedSourceDirectory(generateChecksums, DataChecksumsTask::outputDir)
            }
        }
    }

    abstract class DataChecksumsTask : DefaultTask() {
        @Serializable
        data class DataChecksums(
            val sha256: String,
            val files: Map<String, String>,
        )

        @get:Incremental
        @get:IgnoreEmptyDirectories
        @get:PathSensitive(PathSensitivity.RELATIVE)
        @get:InputDirectory
        abstract val inputDir: DirectoryProperty

        @get:OutputDirectory
        abstract val outputDir: DirectoryProperty

        @TaskAction
        fun execute(inputChanges: InputChanges) {
            val assets = inputDir.get().asFile
            val output = outputDir.get().file(FILE_NAME).asFile
            val previousFiles =
                if (inputChanges.isIncremental) {
                    runCatching { json.decodeFromString<DataChecksums>(output.readText()) }
                        .getOrNull()?.files?.filterValues { it.isNotEmpty() }?.toMutableMap()
                } else {
                    null
                }
            val files = previousFiles ?: mutableMapOf()
            if (previousFiles == null) {
                assets.walkTopDown().filter { it.isFile }.forEach { file ->
                    val path = file.relativeTo(assets).invariantSeparatorsPath
                    if (path != FILE_NAME) files[path] = sha256(file)
                }
            } else {
                inputChanges.getFileChanges(inputDir).forEach { change ->
                    val path = change.file.relativeTo(assets).invariantSeparatorsPath
                    if (path == FILE_NAME || change.fileType == FileType.DIRECTORY) return@forEach
                    if (change.changeType == ChangeType.REMOVED) {
                        files.remove(path)
                    } else {
                        files[path] = sha256(change.file)
                    }
                }
            }

            val manifest = files.toSortedMap()
            for (path in files.keys) {
                var parent = path.substringBeforeLast('/', "")
                while (parent.isNotEmpty() && parent !in manifest) {
                    manifest[parent] = ""
                    parent = parent.substringBeforeLast('/', "")
                }
            }
            val digest = Hashing.sha256()
                .hashString(manifest.entries.joinToString { it.key + it.value }, Charset.defaultCharset())
                .toString()
            output.parentFile.mkdirs()
            output.writeText(json.encodeToString(DataChecksums(digest, manifest)))
        }

        private fun sha256(file: File): String = Files.asByteSource(file).hash(Hashing.sha256()).toString()
    }
}
