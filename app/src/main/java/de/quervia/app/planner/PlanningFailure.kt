package de.quervia.app.planner

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import de.quervia.app.data.PlanningProblem
import de.quervia.app.data.Recovery
import de.quervia.app.ui.Quervia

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
                    modifier = Modifier.padding(top = 8.dp).testTag("retryPlan")
                ) { Text("Erneut versuchen") }
                Recovery.CHANGE_TIME -> OutlinedButton(
                    onClick = changeTime,
                    modifier = Modifier.padding(top = 8.dp).testTag("changeTime")
                ) {
                    Text("Andere Zeit wählen", color = colors.text)
                }
                // The point outside the data is preselected: a map tap or the fields replace it.
                Recovery.CHANGE_START -> OutlinedButton(onClick = edit, modifier = Modifier.padding(top = 8.dp).testTag("changeStart")) {
                    Text("Start ändern", color = colors.text)
                }
                Recovery.CHANGE_DESTINATION -> OutlinedButton(
                    onClick = edit,
                    modifier = Modifier.padding(top = 8.dp).testTag("changeDestination")
                ) {
                    Text("Ziel ändern", color = colors.text)
                }
                Recovery.NONE -> Unit
            }
        }
    }
}
