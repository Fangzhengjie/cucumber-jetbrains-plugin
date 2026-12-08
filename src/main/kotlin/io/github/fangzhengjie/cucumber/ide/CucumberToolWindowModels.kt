package io.github.fangzhengjie.cucumber.ide

import com.intellij.openapi.vfs.VirtualFile
import io.github.fangzhengjie.cucumber.core.Language

internal data class StepEntry(
    val file: VirtualFile,
    val line: Int,
    val keyword: String,
    val text: String,
    val defined: Boolean,
    /** The text matched against definitions (Outline parameters substituted). */
    val matchText: String = text,
    /** `given` / `when` / `then`, with `And` / `But` resolved. */
    val effectiveKeyword: String? = null,
)

internal data class TestEntry(
    val file: VirtualFile,
    val line: Int,
    val name: String,
    val tags: List<String>,
    val steps: List<StepEntry>,
)

internal data class FeatureEntry(
    val file: VirtualFile,
    val line: Int,
    val title: String,
    val scenarios: List<TestEntry>,
    val language: Language?,
    val undefined: Int,
)

internal data class RunTarget(
    val file: VirtualFile,
    val line: Int,
    val name: String,
    val language: Language?,
)
