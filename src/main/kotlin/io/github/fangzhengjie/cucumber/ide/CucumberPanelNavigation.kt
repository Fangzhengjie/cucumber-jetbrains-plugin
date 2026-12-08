package io.github.fangzhengjie.cucumber.ide

import com.intellij.ide.projectView.ProjectView
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.awt.RelativePoint
import java.awt.Point
import java.awt.datatransfer.StringSelection
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.TreePath

internal fun CucumberPanel.navigateSelection() {
  var file: VirtualFile? = null
  var line = 0
  when (val value = selectedValue()) {
    is FeatureEntry -> {
      file = value.file
      line = value.line
    }
    is TestEntry -> {
      file = value.file
      line = value.line
    }
    is StepEntry -> {
      file = value.file
      line = value.line
    }
  }
  if (file != null && file.isValid) {
    OpenFileDescriptor(project, file, line, 0).navigate(true)
  }
}

internal fun CucumberPanel.selectedFile(): VirtualFile? =
    when (val value = selectedValue()) {
      is FeatureEntry -> value.file
      is TestEntry -> value.file
      is StepEntry -> value.file
      else -> null
    }

internal fun CucumberPanel.selectedName(): String? =
    when (val value = selectedValue()) {
      is FeatureEntry -> value.title
      is TestEntry -> value.name
      is StepEntry -> value.keyword + " " + value.text
      else -> null
    }

internal fun CucumberPanel.goToDefinition() {
  val step = selectedValue() as? StepEntry ?: return
  val matches = StepNavigation.definitions(project, step.matchText, step.effectiveKeyword)
  val path = tree.selectionPath
  val bounds = if (path == null) null else tree.getPathBounds(path)
  val where =
      if (bounds == null) null else RelativePoint(tree, Point(bounds.x, bounds.y + bounds.height))
  if (!StepNavigation.navigate(project, matches, where)) {
    navigateSelection()
  }
}

internal fun CucumberPanel.copy(text: String?) {
  if (text != null) {
    CopyPasteManager.getInstance().setContents(StringSelection(text))
  }
}

internal fun CucumberPanel.revealInProject() {
  val file = selectedFile()
  if (file != null && file.isValid) {
    ProjectView.getInstance(project).select(null, file, true)
  }
}

internal fun CucumberPanel.expandSelection() {
  val path = tree.selectionPath
  if (path == null) {
    expandAll()
    return
  }
  val node = path.lastPathComponent as DefaultMutableTreeNode
  for (element in node.depthFirstEnumeration()) {
    val child = element as DefaultMutableTreeNode
    if (!child.isLeaf) {
      tree.expandPath(TreePath(child.path))
    }
  }
}

internal fun CucumberPanel.locateOpenedFile() {
  val editor = project.getService(FileEditorManager::class.java).selectedTextEditor ?: return
  val file = FileDocumentManager.getInstance().getFile(editor.document)
  if (file != null) {
    selectFile(file, editor.caretModel.logicalPosition.line)
  }
}

internal fun CucumberPanel.selectFile(file: VirtualFile, line: Int) {
  for (i in 0 until root.childCount) {
    val featureNode = root.getChildAt(i) as DefaultMutableTreeNode
    if ((featureNode.userObject as FeatureEntry).file != file) {
      continue
    }
    var target = featureNode
    if (line >= 0) {
      for (j in 0 until featureNode.childCount) {
        val testNode = featureNode.getChildAt(j) as DefaultMutableTreeNode
        if ((testNode.userObject as TestEntry).line <= line) {
          target = testNode
        }
      }
      if (target !== featureNode) {
        for (k in 0 until target.childCount) {
          val stepNode = target.getChildAt(k) as DefaultMutableTreeNode
          if ((stepNode.userObject as StepEntry).line == line) {
            target = stepNode
            break
          }
        }
      }
    }
    val path = TreePath(target.path)
    tree.selectionPath = path
    tree.scrollPathToVisible(path)
    return
  }
}
