package de.quervia.app

import de.quervia.app.data.LocationAccess
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.LocationSource

/** Test installs grant location, but these flows are about planning without it, so the app must not start from a real position. */
internal object NoLocation : LocationSource {
    override fun access() = LocationAccess.NONE
    override suspend fun currentFix() = LocationOutcome.Denied
}
