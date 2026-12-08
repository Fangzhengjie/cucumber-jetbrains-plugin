package io.github.fangzhengjie.cucumber.feature

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.PsiFile
import io.github.fangzhengjie.cucumber.core.GherkinSyntax

/**
 * Flags data table rows (step tables and Examples tables) whose cell count differs from the table
 * header, which Cucumber rejects at run time.
 */
class FeatureTableInspection : LocalInspectionTool() {

  override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor =
      object : PsiElementVisitor() {
        override fun visitFile(file: PsiFile) {
          if (file !is FeatureFile) {
            return
          }
          for (problem in GherkinSyntax.tableRowProblems(file.text)) {
            val (element, range) = FeatureOutlines.anchor(file, problem.start, problem.end)
            holder.registerProblem(
                element,
                problem.message,
                ProblemHighlightType.GENERIC_ERROR_OR_WARNING,
                range)
          }
        }
      }
}