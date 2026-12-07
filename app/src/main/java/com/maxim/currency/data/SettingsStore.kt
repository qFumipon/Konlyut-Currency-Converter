package com.maxim.currency.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.maxim.currency.domain.UserSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class SettingsStore(private val store: DataStore<Preferences>) {
    private val key = stringPreferencesKey("settings_v1")
    val settings: Flow<UserSettings> = store.data.map { SettingsCodec.decode(it[key]) }
    suspend fun update(transform: (UserSettings) -> UserSettings) {
        store.edit { it[key] = SettingsCodec.encode(transform(SettingsCodec.decode(it[key]))) }
    }
}
