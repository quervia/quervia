package de.quervia.app

import android.content.Context
import androidx.core.content.edit

interface TransitPreferences {
    fun regionalOnly(): Boolean
    fun saveRegionalOnly(value: Boolean)
}

class MemoryTransitPreferences(private var regionalOnly: Boolean = false) : TransitPreferences {
    override fun regionalOnly() = regionalOnly
    override fun saveRegionalOnly(value: Boolean) {
        regionalOnly = value
    }
}

/** App-private like the saved destinations; backup and device transfer are off for all app data. */
class SharedTransitPreferences(context: Context) : TransitPreferences {
    private val preferences = context.getSharedPreferences(TRANSIT_PREFERENCES, Context.MODE_PRIVATE)

    override fun regionalOnly() = preferences.getBoolean("regionalOnly", false)
    override fun saveRegionalOnly(value: Boolean) = preferences.edit { putBoolean("regionalOnly", value) }
}

const val TRANSIT_PREFERENCES = "transit"
