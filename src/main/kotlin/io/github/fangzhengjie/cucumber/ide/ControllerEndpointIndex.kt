package io.github.fangzhengjie.cucumber.ide

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiFile
import com.intellij.psi.util.CachedValue
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import io.github.fangzhengjie.cucumber.core.ControllerEndpoints
import io.github.fangzhengjie.cucumber.core.ControllerEndpoints.Endpoint
import io.github.fangzhengjie.cucumber.core.ControllerEndpoints.PathReference
import io.github.fangzhengjie.cucumber.core.Language
import io.github.fangzhengjie.cucumber.core.StepDefinitionBlocks
import io.github.fangzhengjie.cucumber.feature.FeatureFile

/**
 * Feature steps calling web controller endpoints (see [ControllerEndpoints]): a step calls an
 * endpoint when its own text has the request path, or when the source of a step definition it uses
 * does. Built from [StepUsageIndex] and cached with the same dependencies; each file's endpoints
 * and step definition sources are cached until that file changes. All functions must be called in a
 * read action.
 */
object ControllerEndpointIndex {

  class References
  internal constructor(
      val usages: StepUsageIndex.Usages,
      private val steps: List<Pair<StepUsageIndex.Usage, List<PathReference>>>,
      private val definitions: List<Pair<StepIndex.Definition, List<PathReference>>>,
  ) {

    /** The feature steps calling `endpoint`, by file and line. */
    fun of(endpoint: Endpoint): List<StepUsageIndex.Usage> {
      val result = LinkedHashSet<StepUsageIndex.Usage>()
      for ((usage, references) in steps) {
        if (references.any { endpoint.matches(it) }) {
          result.add(usage)
        }
      }
      for ((definition, references) in definitions) {
        if (references.any { endpoint.matches(it) }) {
          result.addAll(usages.of(definition))
        }
      }
      return result.sortedWith(compareBy({ it.file.path }, { it.line }))
    }
  }

  private val REFERENCES: Key<CachedValue<References>> =
      Key.create("cucumber.jetbrains.plugin.endpointReferences")
  private val FILE_ENDPOINTS: Key<CachedValue<List<Endpoint>>> =
      Key.create("cucumber.jetbrains.plugin.fileEndpoints")
  private val DEFINITION_REFERENCES: Key<CachedValue<Map<Int, List<PathReference>>>> =
      Key.create("cucumber.jetbrains.plugin.definitionPathReferences")

  fun get(project: Project): References =
      CachedValuesManager.getManager(project)
          .getCachedValue(
              project,
              REFERENCES,
              CachedValueProvider {
                CachedValueProvider.Result.create(
                    compute(project),
                    CucumberModificationTrackers.getInstance(project).features,
                    *StepIndex.dependencies(project))
              },
              false)

  /** The controller endpoints declared in `file`, cached until it changes. */
  fun endpointsIn(file: PsiFile): List<Endpoint> {
    if (file is FeatureFile) {
      return emptyList()
    }
    val language = Language.forExtension(file.viewProvider.virtualFile.extension)
    if (language == null || !ControllerEndpoints.supports(language)) {
      return emptyList()
    }
    return CachedValuesManager.getManager(file.project)
        .getCachedValue(
            file,
            FILE_ENDPOINTS,
            CachedValueProvider {
              CachedValueProvider.Result.create(
                  ControllerEndpoints.parse(language, file.viewProvider.contents.toString()), file)
            },
            false)
  }

  /** The endpoint whose path literal (or annotation) contains `offset`. */
  fun endpointAt(file: PsiFile, offset: Int): Endpoint? =
      endpointsIn(file).firstOrNull { offset >= it.offset && offset < it.end }

  /** The endpoint at `offset`, else the first one on its line. */
  fun endpointNear(file: PsiFile, text: CharSequence, offset: Int): Endpoint? {
    endpointAt(file, offset)?.let {
      return it
    }
    val line = StringUtil.offsetToLineNumber(text, offset)
    return endpointsIn(file).firstOrNull {
      it.offset <= text.length && StringUtil.offsetToLineNumber(text, it.offset) == line
    }
  }

  private fun compute(project: Project): References {
    val usages = StepUsageIndex.get(project)
    val steps = ArrayList<Pair<StepUsageIndex.Usage, List<PathReference>>>()
    for (usage in usages.steps) {
      val references = LinkedHashSet(ControllerEndpoints.inStepText(usage.text))
      if (usage.matchText != usage.text) {
        references.addAll(ControllerEndpoints.inStepText(usage.matchText))
      }
      if (references.isNotEmpty()) {
        steps.add(usage to references.toList())
      }
    }
    val definitions = ArrayList<Pair<StepIndex.Definition, List<PathReference>>>()
    for ((file, inFile) in usages.index.definitions.groupBy { it.file }) {
      val byOffset = definitionReferences(file)
      for (definition in inFile) {
        val references = byOffset[definition.info.offset]
        if (!references.isNullOrEmpty()) {
          definitions.add(definition to references)
        }
      }
    }
    return References(usages, steps, definitions)
  }

  /** The request paths in each step definition's source in `file`, by pattern offset. */
  private fun definitionReferences(file: PsiFile): Map<Int, List<PathReference>> =
      CachedValuesManager.getManager(file.project)
          .getCachedValue(
              file,
              DEFINITION_REFERENCES,
              CachedValueProvider {
                CachedValueProvider.Result.create(computeDefinitionReferences(file), file)
              },
              false)

  private fun computeDefinitionReferences(file: PsiFile): Map<Int, List<PathReference>> {
    val language =
        Language.forExtension(file.viewProvider.virtualFile.extension) ?: return emptyMap()
    val text = file.viewProvider.contents.toString()
    val offsets =
        try {
          language.adapter().parse(text).map { it.offset }.distinct().sorted()
        } catch (e: RuntimeException) {
          return emptyMap()
        }
    val result = HashMap<Int, List<PathReference>>()
    for ((i, offset) in offsets.withIndex()) {
      // The whole definition when it can be delimited, else up to the next definition.
      val block = StepDefinitionBlocks.find(language, text, offset)
      val start = block?.start ?: offset
      val end = block?.end ?: offsets.getOrElse(i + 1) { text.length }
      val references = ControllerEndpoints.inCode(language, text, start, end)
      if (references.isNotEmpty()) {
        result[offset] = references
      }
    }
    return result
  }
}
