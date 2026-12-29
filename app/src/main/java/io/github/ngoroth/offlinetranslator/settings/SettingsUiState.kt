package io.github.ngoroth.offlinetranslator.settings

import io.github.ngoroth.offlinetranslator.core.AppSettings
import io.github.ngoroth.offlinetranslator.core.ConfigurationProblem

data class SettingsUiState(
    val draft: AppSettings = AppSettings(),
    val translationSetupComplete: Boolean = false,
    val loading: Boolean = true,
    val saving: Boolean = false,
    val editable: Boolean = false,
    val corruptionNotice: Boolean = false,
    val loadError: Boolean = false,
    val saveError: Boolean = false,
    val teardownError: Boolean = false,
    val problems: List<ConfigurationProblem> = emptyList(),
) {
    val canApply: Boolean get() = editable && !loading && !saving && !loadError && !teardownError && problems.isEmpty()
    val canReset: Boolean get() = editable && !loading && !saving && !loadError && !teardownError
}
