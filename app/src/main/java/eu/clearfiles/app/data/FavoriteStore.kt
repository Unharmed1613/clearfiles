package eu.clearfiles.app.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val FAVORITES = stringSetPreferencesKey("favorites")

/** Paths of the favorites, relative to the root of the storage. */
class FavoriteStore(private val context: Context) {
    val paths: Flow<Set<String>> = context.settings.data.map { it[FAVORITES].orEmpty() }.distinctUntilChanged()

    suspend fun update(change: (Set<String>) -> Set<String>) {
        context.settings.edit { it[FAVORITES] = change(it[FAVORITES].orEmpty()) }
    }
}
