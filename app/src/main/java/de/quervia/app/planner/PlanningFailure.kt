package de.quervia.app.planner

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.quervia.app.data.PlanningProblem
import de.quervia.app.data.Recovery
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.inControl

/** The cause in words plus the one action that can make the next attempt succeed; start, destination, mode and time stay. */
@Composable
internal fun PlanningFailure(problem: PlanningProblem, retry: () -> Unit, changeTime: () -> Unit, edit: () -> Unit) {
    val colors = Quervia.colors
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = colors.warnSurface) {
        Column(Modifier.padding(16.dp)) {
            Text(problem.message, color = colors.warn, modifier = Modifier.testTag("routeError"))
            when (problem.recovery) {
                Recovery.RETRY -> Button(
                    onClick = retry,
                    shape = RoundedCornerShape(26.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                    modifier = Modifier.padding(top = 12.dp).fillMaxWidth().heightIn(min = 52.dp).testTag("retryPlan")
                ) {
                    Text("Erneut versuchen", style = Quervia.type.title.inControl(), fontWeight = FontWeight.SemiBold)
                }
                Recovery.CHANGE_TIME -> FailureOutlinedButton("Andere Zeit wählen", "changeTime", changeTime)
                // The point outside the data is preselected: a map tap or the fields replace it.
                Recovery.CHANGE_START -> FailureOutlinedButton("Start ändern", "changeStart", edit)
                Recovery.CHANGE_DESTINATION -> FailureOutlinedButton("Ziel ändern", "changeDestination", edit)
                Recovery.NONE -> Unit
            }
        }
    }
}

@Composable
private fun FailureOutlinedButton(label: String, tag: String, onClick: () -> Unit) {
    val colors = Quervia.colors
    // On the surface also where it stands on the tint of a warning.
    OutlinedButton(
        onClick = onClick,
        shape = RoundedCornerShape(26.dp),
        border = BorderStroke(1.dp, colors.control),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = colors.surface, contentColor = colors.text),
        modifier = Modifier.padding(top = 12.dp).fillMaxWidth().heightIn(min = 52.dp).testTag(tag)
    ) {
        Text(label, style = Quervia.type.title.inControl(), fontWeight = FontWeight.SemiBold, color = colors.text)
    }
}
