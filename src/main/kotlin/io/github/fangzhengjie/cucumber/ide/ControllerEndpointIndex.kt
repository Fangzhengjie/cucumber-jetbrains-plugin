package io.github.fangzhengjie.cucumber.ide

import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootModificationTracker
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.util.CachedValue
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import io.github.fangzhengjie.cucumber.core.ControllerEndpoints
import io.github.fangzhengjie.cucumber.core.ControllerEndpoints.Endpoint
import io.github.fangzhengjie.cucumber.core.ControllerEndpoints.PathReference
import io.github.fangzhengjie.cucumber.core.Language
import io.github.fangzhengjie.cucumber.core.StepDefinitionBlocks
import io.github.fangzhengjie.cucumber.feature.FeatureFile
import io.github.fangzhengjie.cucumber.feature.FeatureOutlines
import io.github.fangzhengjie.cucumber.feature.FeatureStep

/**
 * Feature steps calling web controller endpoints (see [ControllerEndpoints]): a step calls an
 * endpoint when its own text has the request path, or when the source of a step definition it uses
 * does. Built from [StepUsageIndex] and cached with the same dependencies; each file's endpoints
 * and step definition sources are cached until that file changes. The reverse direction (a step's
 * endpoints) looks through [allEndpoints]. All functions must be called in a read action.
 */
object ControllerEndpointIndex {

  /** An endpoint declared in `file`. */
  data class Target(val file: PsiFile, val endpoint: Endpoint) {
    fun describe(): String {
      val text = file.viewProvider.contents
      val line =
          if (endpoint.offset <= text.length)
              StringUtil.offsetToLineNumber(text, endpoint.offset) + 1
          else 0
      val methods = endpoint.methods.joinToString(",").ifEmpty { "*" }
      return "$methods ${endpoint.path}  (${file.name}:$line)"
    }
  }

  /**
   * Identifiers every endpoint declaration contains one of: files without them (word index) are not
   * read when looking for endpoints.
   */
  private val ENDPOINT_WORDS =
      listOf(
          "RequestMapping",
          "GetMapping",
          "PostMapping",
          "PutMapping",
          "DeleteMapping",
          "PatchMapping",
          "Path",
          "Controller",
          "RestController",
          "GET",
          "POST",
          "PUT",
          "DELETE",
          "PATCH",
          "HEAD",
          "OPTIONS")

  private const val MAX_FILE_SIZE = 2_000_000L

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
  private val ENDPOINT_CANDIDATES: Key<CachedValue<List<VirtualFile>>> =
      Key.create("cucumber.jetbrains.plugin.endpointCandidates")
  private val ALL_ENDPOINTS: Key<CachedValue<List<Target>>> =
      Key.create("cucumber.jetbrains.plugin.allEndpoints")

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

  /** Every controller endpoint in the project, by file. */
  fun allEndpoints(project: Project): List<Target> =
      CachedValuesManager.getManager(project)
          .getCachedValue(
              project,
              ALL_ENDPOINTS,
              CachedValueProvider {
                val psiManager = PsiManager.getInstance(project)
                val filter = StepWordFilter.forWords(project, ENDPOINT_WORDS)
                val targets = ArrayList<Target>()
                for (file in endpointCandidates(project)) {
                  ProgressManager.checkCanceled()
                  if (!file.isValid ||
                      file.length > MAX_FILE_SIZE ||
                      (filter != null && filter.excludes(file))) {
                    continue
                  }
                  val psiFile = psiManager.findFile(file) ?: continue
                  endpointsIn(psiFile).mapTo(targets) { Target(psiFile, it) }
                }
                CachedValueProvider.Result.create<List<Target>>(
                    targets,
                    CucumberModificationTrackers.getInstance(project).definitions,
                    CucumberModificationTrackers.getInstance(project).files,
                    ProjectRootModificationTracker.getInstance(project),
                    DumbService.getInstance(project).modificationTracker)
              },
              false)

  /** The project files in a language endpoints are looked for in. */
  private fun endpointCandidates(project: Project): List<VirtualFile> =
      CachedValuesManager.getManager(project)
          .getCachedValue(
              project,
              ENDPOINT_CANDIDATES,
              CachedValueProvider {
                val files = ArrayList<VirtualFile>()
                StepIndex.forEachProjectFile(project) { file ->
                  val language = Language.forExtension(file.extension)
                  if (language != null && ControllerEndpoints.supports(language)) {
                    files.add(file)
                  }
                }
                CachedValueProvider.Result.create<List<VirtualFile>>(
                    files.distinct(),
                    CucumberModificationTrackers.getInstance(project).files,
                    ProjectRootModificationTracker.getInstance(project))
              },
              false)

  /** The endpoints a feature step calls: by its own text or its step definitions' source. */
  fun endpointsCalledBy(step: FeatureStep): List<Target> {
    val references = LinkedHashSet(ControllerEndpoints.inStepText(step.stepText()))
    references.addAll(ControllerEndpoints.inStepText(FeatureOutlines.matchText(step)))
    for (definition in StepIndex.get(step.project).matching(step)) {
      references.addAll(referencesOf(definition))
    }
    return endpointsFor(step.project, references)
  }

  /** The endpoints a step definition's source calls. */
  fun endpointsCalledBy(definition: StepIndex.Definition): List<Target> =
      endpointsFor(definition.file.project, referencesOf(definition))

  private fun referencesOf(definition: StepIndex.Definition): List<PathReference> =
      definitionReferences(definition.file)[definition.info.offset] ?: emptyList()

  private fun endpointsFor(project: Project, references: Collection<PathReference>): List<Target> {
    if (references.isEmpty()) {
      return emptyList()
    }
    return allEndpoints(project).filter { target -> references.any { target.endpoint.matches(it) } }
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
