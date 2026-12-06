package de.quervia.app.data

import kotlinx.coroutines.flow.Flow

/** A position source with precise access that knows no fix yet and passes on whatever [fixes] emits. */
internal fun preciseSource(fixes: Flow<LocationOutcome>) = object : LocationSource {
    override fun access() = LocationAccess.PRECISE
    override suspend fun currentFix() = LocationOutcome.NoFix
    override fun fixes() = fixes
}
