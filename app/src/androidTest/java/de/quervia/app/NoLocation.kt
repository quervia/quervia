package de.quervia.app

/** Test installs grant location, but these flows are about planning without it, so the app must not start from a real position. */
object NoLocation : LocationSource {
    override fun access() = LocationAccess.NONE
    override suspend fun currentFix() = LocationOutcome.Denied
}
