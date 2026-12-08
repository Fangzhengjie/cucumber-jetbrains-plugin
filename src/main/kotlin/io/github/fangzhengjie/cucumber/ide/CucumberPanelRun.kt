package io.github.fangzhengjie.cucumber.ide

import com.intellij.execution.ExecutionException
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.execution.ParametersListUtil
import io.github.fangzhengjie.cucumber.core.Language
import java.awt.datatransfer.StringSelection
import java.util.EnumMap

/** Runs through a (temporary) Cucumber run configuration; results go to the Run window. */
internal fun CucumberPanel.run(target: RunTarget?) {
  val language = target?.language ?: projectLanguage()
  try {
    CucumberLauncher.run(
        project,
        target?.file?.path,
        target?.line ?: 0,
        target?.name ?: "All Features",
        language,
        activeTags(),
    )
  } catch (e: Exception) {
    if (e is ControlFlowException) {
      throw e
    }
    CucumberPanel.LOG.warn("Cannot run ${target?.name ?: "all features"}", e)
    CucumberLauncher.notifyFailure(project, e.message ?: e.toString())
  }
}

internal fun CucumberPanel.runAll() {
  if (scanned && features.isEmpty()) {
    Messages.showInfoMessage(project, "There are no .feature files in this project.", "Cucumber")
    return
  }
  run(null)
}

/** The selected tree item, else the feature / scenario at the caret of the current editor. */
internal fun CucumberPanel.runSelection() {
  val target = selectedTarget() ?: editorTarget()
  if (target == null) {
    Messages.showInfoMessage(
        project,
        "Select a feature or scenario in the Cucumber tool window (or open a .feature file), then press Run Selected.",
        "Cucumber")
    return
  }
  run(target)
}

internal fun CucumberPanel.editorTarget(): RunTarget? {
  val editor = project.getService(FileEditorManager::class.java).selectedTextEditor ?: return null
  val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return null
  if (!CucumberPanel.isFeature(file)) {
    return null
  }
  val feature = features.firstOrNull { it.file == file }
  val caretLine = editor.caretModel.logicalPosition.line
  val scenario = feature?.scenarios?.lastOrNull { it.line <= caretLine }
  return if (scenario != null) {
    RunTarget(file, scenario.line + 1, scenario.name, feature.language)
  } else {
    RunTarget(file, 0, feature?.title ?: file.name, feature?.language)
  }
}

/** Runs the feature (line 0) or the scenario at a 1-based line, e.g. from the editor gutter. */
internal fun CucumberPanel.runAt(file: VirtualFile, line: Int) {
  val feature = features.firstOrNull { it.file == file }
  var name = feature?.title ?: file.name
  if (feature != null && line > 0) {
    for (test in feature.scenarios) {
      if (test.line + 1 == line) {
        name = test.name
      }
    }
  }
  run(RunTarget(file, line, name, feature?.language))
  selectFile(file, maxOf(0, line - 1))
}

internal fun CucumberPanel.copyCommand() {
  try {
    val command = buildCommand(selectedTarget())
    CopyPasteManager.getInstance()
        .setContents(StringSelection(ParametersListUtil.join(command.argv)))
  } catch (e: ExecutionException) {
    Messages.showWarningDialog(project, e.message ?: e.toString(), "Cucumber")
  }
}

@Throws(ExecutionException::class)
internal fun CucumberPanel.buildCommand(target: RunTarget?): RunCommand {
  val base = requireBase()
  val request =
      CucumberCommands.Request(
          base = base,
          language = target?.language ?: projectLanguage(),
          features =
              if (target == null) listOf()
              else listOf(target.file.path + (if (target.line > 0) ":" + target.line else "")),
          tags = activeTags(),
          gradleInitScript = CucumberCommands.gradleInitScript(),
      )
  try {
    return CucumberCommands.build(request)
  } catch (e: CucumberCommands.CommandException) {
    throw ExecutionException(e.message)
  }
}

internal fun CucumberPanel.projectLanguage(): Language? {
  val counts: MutableMap<Language, Int> = EnumMap(Language::class.java)
  for (feature in features) {
    if (feature.language != null) {
      counts.merge(feature.language, 1, Int::plus)
    }
  }
  return counts.entries.maxByOrNull { it.value }?.key ?: markerLanguage()
}

@Throws(ExecutionException::class)
internal fun CucumberPanel.requireBase(): String =
    project.basePath ?: throw ExecutionException("The project has no base directory")
