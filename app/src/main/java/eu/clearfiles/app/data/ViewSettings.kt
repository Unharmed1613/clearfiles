package eu.clearfiles.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import eu.clearfiles.app.core.SortKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Shared by all settings: a second delegate for the same file would crash. */
internal val Context.settings: DataStore<Preferences> by preferencesDataStore("settings")
private val GRID = booleanPreferencesKey("grid")
private val SORT = stringPreferencesKey("sort")
private val DESCENDING = booleanPreferencesKey("descending")
private val SHOW_HIDDEN = booleanPreferencesKey("show_hidden")
private val RESULT_SORT = stringPreferencesKey("result_sort")
private val RESULT_DESCENDING = booleanPreferencesKey("result_descending")

data class ViewOptions(
    val grid: Boolean = false,
    val sort: SortKey = SortKey.NAME,
    val descending: Boolean = false,
    val showHidden: Boolean = false,
    /** Search results and categories have an order of their own. */
    val resultSort: SortKey = SortKey.DATE,
    val resultDescending: Boolean = true,
)

/** One view for all folders, and one order for all results. */
class ViewSettings(private val context: Context) {
    val options: Flow<ViewOptions> = context.settings.data.map(::read).distinctUntilChanged()

    suspend fun update(change: (ViewOptions) -> ViewOptions) {
        context.settings.edit {
            val new = change(read(it))
            it[GRID] = new.grid
            it[SORT] = new.sort.name
            it[DESCENDING] = new.descending
            it[SHOW_HIDDEN] = new.showHidden
            it[RESULT_SORT] = new.resultSort.name
            it[RESULT_DESCENDING] = new.resultDescending
        }
    }

    private fun read(preferences: Preferences) = ViewOptions(
        grid = preferences[GRID] ?: false,
        sort = SortKey.entries.find { it.name == preferences[SORT] } ?: SortKey.NAME,
        descending = preferences[DESCENDING] ?: false,
        showHidden = preferences[SHOW_HIDDEN] ?: false,
        resultSort = SortKey.entries.find { it.name == preferences[RESULT_SORT] } ?: SortKey.DATE,
        resultDescending = preferences[RESULT_DESCENDING] ?: true,
    )
}
