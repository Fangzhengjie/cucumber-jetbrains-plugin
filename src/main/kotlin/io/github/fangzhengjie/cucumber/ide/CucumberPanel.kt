package io.github.fangzhengjie.cucumber.ide

import com.intellij.execution.ExecutionException
import com.intellij.icons.AllIcons
import com.intellij.ide.projectView.ProjectView
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.DoubleClickListener
import com.intellij.ui.JBColor
import com.intellij.ui.PopupHandler
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SearchTextField
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.TreeUIHelper
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBLabel
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.execution.ParametersListUtil
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import io.github.fangzhengjie.cucumber.CucumberIcons
import io.github.fangzhengjie.cucumber.core.FeatureOutline
import io.github.fangzhengjie.cucumber.core.GherkinKeywordType
import io.github.fangzhengjie.cucumber.core.GherkinSyntax
import io.github.fangzhengjie.cucumber.core.Language
import io.github.fangzhengjie.cucumber.core.Outlines
import io.github.fangzhengjie.cucumber.core.TagExpressions
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Point
import java.awt.datatransfer.StringSelection
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.EnumMap
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.Timer
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath

internal class CucumberPanel(internal val project: Project, internal val disposable: Disposable) {
  internal val root = DefaultMutableTreeNode("Features")
  internal val model = DefaultTreeModel(root)
  val tree = Tree(model)
  internal val renderer = Renderer()
  internal val search = SearchTextField(false)
  internal val summary = JBLabel()
  internal val panel = SimpleToolWindowPanel(true, true)
  internal val refreshTimer: Timer
  @Volatile internal var features: List<FeatureEntry> = listOf()
  /** Set once the first scan finished: until then, an empty [features] means "not known yet". */
  @Volatile internal var scanned = false
  /** The selected tree item, kept for the toolbar's background updates. */
  @Volatile internal var selection: Any? = null
  /** Whether the selected editor shows a `.feature` file. */
  @Volatile internal var editorFeature = false
  internal lateinit var toolbar: ActionToolbar
  internal var initialized = false
  /** Feature outlines (effective tags) for tag-expression filtering, by file and stamp. */
  internal val outlines = HashMap<VirtualFile, Pair<Long, FeatureOutline.Outline>>()

  init {
    refreshTimer = Timer(400) { refresh() }
    refreshTimer.isRepeats = false
    Disposer.register(disposable) { refreshTimer.stop() }
    setUpTree()
    setUpLayout()
    setUpListeners()
  }

  fun component(): JComponent = panel

  // ---------------------------------------------------------------- UI setup

  internal fun setUpTree() {
    tree.isRootVisible = false
    tree.showsRootHandles = true
    tree.cellRenderer = renderer
    tree.emptyText.setText("No .feature files found")
    tree.emptyText.appendSecondaryText(
        "Add a .feature file to the project, then refresh",
        SimpleTextAttributes.GRAYED_ATTRIBUTES,
        null,
    )
    TreeUIHelper.getInstance().installTreeSpeedSearch(tree)
    tree.addTreeSelectionListener { selection = selectedValue() }
    editorFeature =
        project.getService(FileEditorManager::class.java).selectedFiles.firstOrNull()?.let {
          isFeature(it)
        } == true
    object : DoubleClickListener() {
          override fun onDoubleClick(event: MouseEvent): Boolean {
            navigateSelection()
            return true
          }
        }
        .installOn(tree)
    tree.addKeyListener(
        object : KeyAdapter() {
          override fun keyPressed(e: KeyEvent) {
            if (e.keyCode == KeyEvent.VK_ENTER) {
              navigateSelection()
              e.consume()
            }
          }
        })
  }

  internal fun setUpListeners() {
    val connection = project.messageBus.connect(disposable)
    connection.subscribe(
        VirtualFileManager.VFS_CHANGES,
        object : BulkFileListener {
          override fun after(events: List<VFileEvent>) {
            for (event in events) {
              val path = event.path
              if (path.endsWith(".feature") || Language.forFileName(path) != null) {
                scheduleRefresh()
                return
              }
            }
          }
        })
    connection.subscribe(
        FileEditorManagerListener.FILE_EDITOR_MANAGER,
        object : FileEditorManagerListener {
          override fun selectionChanged(event: FileEditorManagerEvent) {
            val file = event.newFile
            editorFeature = file != null && isFeature(file)
            if (file != null && isFeature(file)) {
              selectFile(file, -1)
            }
          }
        })
    EditorFactory.getInstance()
        .eventMulticaster
        .addDocumentListener(
            object : DocumentListener {
              override fun documentChanged(event: DocumentEvent) {
                val file = FileDocumentManager.getInstance().getFile(event.document)
                if (file != null && isFeature(file)) {
                  scheduleRefresh()
                }
              }
            },
            disposable,
        )
  }

  // ---------------------------------------------------------------- scanning

  fun scheduleRefresh() {
    refreshTimer.restart()
  }

  internal fun refresh() {
    ReadAction.nonBlocking<List<FeatureEntry>> { collect() }
        .inSmartMode(project)
        .expireWith(disposable)
        .coalesceBy(this)
        .finishOnUiThread(ModalityState.defaultModalityState()) { result ->
          features = result
          scanned = true
          rebuildTree()
          // The toolbar was last updated before the scan: refresh the run actions' state now.
          toolbar.updateActionsAsync()
        }
        .submit(AppExecutorUtil.getAppExecutorService())
  }

  internal fun collect(): List<FeatureEntry> {
    val files = ArrayList<VirtualFile>()
    StepIndex.forEachProjectFile(project) { file ->
      if (isFeature(file)) {
        files.add(file)
      }
    }
    files.sortBy { it.path }
    val index = StepIndex.get(project)
    val fallback = fallbackLanguage(index)
    val result = ArrayList<FeatureEntry>()
    for (file in files) {
      result.add(parse(file, index, fallback))
    }
    return result.toList()
  }

  internal fun fallbackLanguage(index: StepIndex.Index): Language? {
    for (definition in index.definitions) {
      val language = definition.info.language
      if (LanguageAvailability.isEnabled(language)) {
        return language
      }
    }
    return markerLanguage()
  }

  internal fun markerLanguage(): Language? {
    val base = project.basePath ?: return null
    val markers =
        listOf(
            "package.json" to Language.JAVASCRIPT,
            "pom.xml" to Language.JAVA,
            "build.gradle" to Language.JAVA,
            "build.gradle.kts" to Language.JAVA,
            "requirements.txt" to Language.PYTHON,
            "pyproject.toml" to Language.PYTHON,
            "setup.py" to Language.PYTHON,
            "Gemfile" to Language.RUBY,
            "go.mod" to Language.GO,
            "Cargo.toml" to Language.RUST,
        )
    for ((marker, language) in markers) {
      if (Files.exists(Path.of(base, marker)) && LanguageAvailability.isEnabled(language)) {
        return language
      }
    }
    return null
  }

  internal fun parse(
      file: VirtualFile,
      index: StepIndex.Index,
      fallback: Language?
  ): FeatureEntry {
    val content = readText(file)
    val lines = content.split(Regex("\r?\n"))
    val dialect = GherkinSyntax.dialect(lines)
    val outlines by lazy { Outlines.scenarios(content) }
    var title = file.nameWithoutExtension
    var titleLine = 0
    val scenarios = ArrayList<TestEntry>()
    val pendingTags = ArrayList<String>()
    var currentSteps: MutableList<StepEntry>? = null
    val votes: MutableMap<Language, Int> = EnumMap(Language::class.java)
    var undefined = 0
    var docDelimiter: String? = null
    var previousKeyword: String? = null
    for (i in lines.indices) {
      val line = lines[i]
      val trimmed = line.trim()
      val fence = docDelimiter
      if (fence != null) {
        if (trimmed.startsWith(fence)) {
          docDelimiter = null
        }
        continue
      }
      if (GherkinSyntax.isDocStringDelimiter(trimmed)) {
        docDelimiter = trimmed.substring(0, 3)
        continue
      }
      if (trimmed.isEmpty() || trimmed.startsWith("#")) {
        continue
      }
      val m = TAGS.matchEntire(line)
      if (m != null) {
        pendingTags.addAll(m.groupValues[1].trim().split(Regex("\\s+")))
        continue
      }
      val header = GherkinSyntax.header(trimmed, dialect)
      if (header != null) {
        previousKeyword = null
      }
      when (header?.type) {
        GherkinKeywordType.FEATURE -> {
          if (header.title.isNotEmpty()) {
            title = header.title
            titleLine = i
          }
          pendingTags.clear()
          continue
        }
        GherkinKeywordType.SCENARIO,
        GherkinKeywordType.SCENARIO_OUTLINE -> {
          val steps = ArrayList<StepEntry>()
          currentSteps = steps
          scenarios.add(
              TestEntry(
                  file, i, header.title.ifEmpty { header.keyword }, pendingTags.toList(), steps))
          pendingTags.clear()
          continue
        }
        null -> {}
        else -> {
          if (header.type != GherkinKeywordType.EXAMPLES) {
            currentSteps = null
          }
          pendingTags.clear()
          continue
        }
      }
      val step = GherkinSyntax.step(trimmed, dialect)
      if (step != null && step.text.isNotEmpty() && currentSteps != null) {
        val text = step.text
        val keyword = GherkinSyntax.effectiveKeyword(step.type, previousKeyword)
        previousKeyword = keyword
        val matchText =
            if (OUTLINE_PARAM.containsMatchIn(text))
                Outlines.scenarioAt(outlines, lineStart(content, i))?.substitute(text) ?: text
            else text
        var defined = true
        if (!OUTLINE_PARAM.containsMatchIn(matchText)) {
          val languages = HashSet<Language>()
          for (definition in index.matching(matchText, keyword)) {
            languages.add(definition.info.language)
          }
          defined = languages.isNotEmpty()
          for (language in languages) {
            if (LanguageAvailability.isEnabled(language)) {
              votes.merge(language, 1, Int::plus)
            }
          }
        }
        if (!defined) {
          undefined++
        }
        currentSteps.add(StepEntry(file, i, step.keyword, text, defined, matchText, keyword))
      }
    }
    val language = votes.entries.maxByOrNull { it.value }?.key ?: fallback
    val frozen = scenarios.map { it.copy(steps = it.steps.toList()) }
    return FeatureEntry(file, titleLine, title, frozen, language, undefined)
  }

  /** Offset of the start of the 0-based [line] in [content]. */
  internal fun lineStart(content: String, line: Int): Int {
    var offset = 0
    repeat(line) {
      offset = content.indexOf('\n', offset) + 1
      if (offset == 0) {
        return content.length
      }
    }
    return offset
  }

  // ---------------------------------------------------------------- tree

  internal fun rebuildTree() {
    val expanded = HashSet<String>()
    for (row in 0 until tree.rowCount) {
      val path = tree.getPathForRow(row)
      if (tree.isExpanded(path)) {
        expanded.add(key(path.lastPathComponent))
      }
    }
    val selectionPath = tree.selectionPath
    val selected = selectionPath?.let { key(it.lastPathComponent) }

    val filter = search.text.trim().lowercase()
    val tagFilter = tagExpression()
    root.removeAllChildren()
    var scenarioCount = 0
    val languages = LinkedHashSet<String>()
    for (feature in features) {
      val featureMatches =
          tagFilter == null &&
              (filter.isEmpty() ||
                  contains(feature.title, filter) ||
                  contains(feature.file.name, filter))
      val featureNode = DefaultMutableTreeNode(feature)
      for (test in feature.scenarios) {
        val matches =
            if (tagFilter != null) tagMatches(feature, test, tagFilter)
            else
                featureMatches ||
                    contains(test.name, filter) ||
                    test.tags.any { contains(it, filter) } ||
                    test.steps.any { contains(it.text, filter) }
        if (!matches) {
          continue
        }
        val testNode = DefaultMutableTreeNode(test)
        for (step in test.steps) {
          testNode.add(DefaultMutableTreeNode(step))
        }
        featureNode.add(testNode)
        scenarioCount++
      }
      if (featureMatches || featureNode.childCount > 0) {
        root.add(featureNode)
        if (feature.language != null) {
          languages.add(feature.language.displayName())
        }
      }
    }
    renderer.showLanguage = features.mapNotNull { it.language }.distinct().size > 1
    model.reload()
    summary.text =
        root.childCount.toString() +
            " features · " +
            scenarioCount +
            " scenarios" +
            (if (languages.isEmpty()) "" else " · " + languages.joinToString(", "))

    if (filter.isNotEmpty()) {
      expandAll()
    } else if (!initialized) {
      for (i in tree.rowCount - 1 downTo 0) {
        tree.expandRow(i)
        val path = tree.getPathForRow(i)
        if (path != null && path.pathCount > 2) {
          tree.collapseRow(i)
        }
      }
      initialized = features.isNotEmpty()
    } else {
      for (row in 0 until tree.rowCount) {
        val path = tree.getPathForRow(row)
        if (expanded.contains(key(path.lastPathComponent))) {
          tree.expandPath(path)
        }
      }
    }
    if (selected != null) {
      for (row in 0 until tree.rowCount) {
        val path = tree.getPathForRow(row)
        if (selected == key(path.lastPathComponent)) {
          tree.selectionPath = path
          break
        }
      }
    }
  }

  internal fun expandAll() {
    for (i in 0 until tree.rowCount) {
      tree.expandRow(i)
    }
  }

  // ---------------------------------------------------------------- tag expressions

  /**
   * The filter as a tag expression (`@smoke and not @wip`), or null. A single tag only counts
   * once some scenario carries it exactly, so typing `@sm` still filters by substring.
   */
  internal fun tagExpression(): TagExpressions.Expression? {
    val text = search.text.trim()
    if (!TagExpressions.looksLikeExpression(text)) {
      return null
    }
    val expression = TagExpressions.parseOrNull(text) ?: return null
    if (TagExpressions.tags(text).size == 1 && !text.contains(' ') && !text.contains('(')) {
      val used =
          features.any { feature ->
            feature.scenarios.any { tagMatches(feature, it, expression) }
          }
      if (!used) {
        return null
      }
    }
    return expression
  }

  /** The active tag-expression filter text, passed on to runs. */
  internal fun activeTags(): String? = if (tagExpression() != null) search.text.trim() else null

  /** Matches on effective tags: feature, rule, scenario and examples tags. */
  internal fun tagMatches(
      feature: FeatureEntry,
      test: TestEntry,
      expression: TagExpressions.Expression,
  ): Boolean {
    val scenario = outline(feature.file).scenarios.firstOrNull { it.line == test.line + 1 }
    return scenario?.matches(expression) ?: expression.evaluate(test.tags)
  }

  internal fun outline(file: VirtualFile): FeatureOutline.Outline {
    val stamp =
        FileDocumentManager.getInstance().getCachedDocument(file)?.modificationStamp
            ?: file.modificationStamp
    val cached = outlines[file]
    if (cached != null && cached.first == stamp) {
      return cached.second
    }
    val outline = FeatureOutline.parse(readText(file))
    outlines[file] = stamp to outline
    return outline
  }

  internal fun collapseAll() {
    for (i in tree.rowCount - 1 downTo 0) {
      tree.collapseRow(i)
    }
  }

  internal fun selectedValue(): Any? {
    val path = tree.selectionPath ?: return null
    return (path.lastPathComponent as DefaultMutableTreeNode).userObject
  }

  internal fun selectedTarget(): RunTarget? {
    val path = tree.selectionPath ?: return null
    var node = path.lastPathComponent as DefaultMutableTreeNode
    if (node.userObject is StepEntry) {
      node = node.parent as DefaultMutableTreeNode
    }
    val value = node.userObject
    if (value is TestEntry) {
      val feature = (node.parent as DefaultMutableTreeNode).userObject as FeatureEntry
      return RunTarget(value.file, value.line + 1, value.name, feature.language)
    }
    if (value is FeatureEntry) {
      return RunTarget(value.file, 0, value.title, value.language)
    }
    return null
  }

  companion object {
    internal val LOG =
        com.intellij.openapi.diagnostic.Logger.getInstance(CucumberPanel::class.java)

    // Keywords are classified by GherkinSyntax in the dialect of the # language: header.
    internal val TAGS = Regex("""^\s*(@\S+(\s+@\S+)*)\s*$""")
    internal val OUTLINE_PARAM = Regex("<[^<>]+>")

    internal fun readText(file: VirtualFile): String {
      val document = FileDocumentManager.getInstance().getCachedDocument(file)
      if (document != null) {
        return document.text
      }
      return try {
        String(file.contentsToByteArray(), StandardCharsets.UTF_8)
      } catch (e: IOException) {
        ""
      }
    }

    internal fun isFeature(file: VirtualFile): Boolean =
        "feature".equals(file.extension, ignoreCase = true)

    internal fun contains(text: String, filter: String): Boolean =
        text.lowercase().contains(filter)

    internal fun key(node: Any?): String {
      val value = if (node is DefaultMutableTreeNode) node.userObject else node
      return when (value) {
        is FeatureEntry -> value.file.path
        is TestEntry -> value.file.path + ":" + value.line
        is StepEntry -> value.file.path + ":" + value.line + ":step"
        else -> value.toString()
      }
    }
  }
}
