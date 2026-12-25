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
import de.quervia.app.transit.TravelMode
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.inControl

@Composable
internal fun PlanningFailure(state: PlannerState, model: PlannerViewModel, changeTime: () -> Unit, edit: () -> Unit) {
    val alternative = state.mode != TravelMode.TRANSIT && state.fieldConnection != null
    PlanningFailure(
        requireNotNull(state.error),
        retry = model::retry,
        changeTime = changeTime,
        edit = edit,
        mode = state.mode,
        transit = { model.selectMode(TravelMode.TRANSIT) }.takeIf { alternative }
    )
}

@Composable
internal fun PlanningFailure(
    problem: PlanningProblem,
    retry: () -> Unit,
    changeTime: () -> Unit,
    edit: () -> Unit,
    mode: TravelMode = TravelMode.TRANSIT,
    transit: (() -> Unit)? = null
) {
    val colors = Quervia.colors
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = colors.warnSurface) {
        Column(Modifier.padding(16.dp)) {
            val name = when (mode) {
                TravelMode.BICYCLE -> "Mit dem Rad"
                TravelMode.CAR -> "Mit dem Auto"
                TravelMode.WALK -> "Zu Fuß"
                TravelMode.TRANSIT -> "Mit Bus und Bahn"
            }
            val message = if (problem.recovery == Recovery.RETRY) "$name: ${problem.message}" else problem.message
            Text(message, color = colors.warn, modifier = Modifier.testTag("routeError"))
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
                Recovery.CHANGE_MODE, Recovery.NONE -> Unit
            }
            if (transit != null) FailureOutlinedButton("Mit Bus und Bahn", "useTransit", transit)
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

/** Whether the way shown can be planned anew: both points are set and no failure offers its own retry. */
internal val PlannerState.recalculable get() = complete && error?.recovery != Recovery.RETRY

/** Plans anew with the same points, said in the [words] of what is shown. */
@Composable
internal fun RecalculateButton(words: String, state: PlannerState, model: PlannerViewModel) {
    val colors = Quervia.colors
    OutlinedButton(
        onClick = model::retry,
        enabled = !state.loading,
        shape = RoundedCornerShape(26.dp),
        border = BorderStroke(1.dp, colors.edgeOf(!state.loading)),
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("planRoute")
    ) {
        Text(words, color = colors.labelOf(!state.loading))
    }
}
