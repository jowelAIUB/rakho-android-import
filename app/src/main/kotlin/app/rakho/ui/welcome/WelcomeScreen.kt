package app.rakho.ui.welcome

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.rakho.R
import app.rakho.settings.Preferences
import app.rakho.ui.ChoiceList
import app.rakho.ui.PrimaryButton
import app.rakho.ui.theme.Rakho

/** Screen 01: choose the app language and start locally. Media access is requested only when picking clips. */
@Composable
fun WelcomeScreen(prefs: Preferences, onLanguageChanged: () -> Unit, onStart: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)) {
        Spacer(Modifier.height(48.dp))
        Text("Rakho", style = MaterialTheme.typography.headlineLarge, color = Rakho.Action)
        Spacer(Modifier.height(24.dp))
        Text(stringResource(R.string.welcome_title), style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.welcome_body), style = MaterialTheme.typography.bodyLarge, color = Rakho.Muted)
        Spacer(Modifier.height(32.dp))
        Text(stringResource(R.string.welcome_language), style = MaterialTheme.typography.titleMedium)
        LanguageChoice(prefs, onLanguageChanged)
        Spacer(Modifier.height(24.dp))
        Text(stringResource(R.string.welcome_recovery_note), style = MaterialTheme.typography.bodyMedium, color = Rakho.Muted)
        Spacer(Modifier.height(32.dp))
        PrimaryButton(stringResource(R.string.welcome_start), onStart)
    }
}

@Composable
fun LanguageChoice(prefs: Preferences, onChanged: () -> Unit) {
    val options = listOf(Preferences.SYSTEM to stringResource(R.string.settings_language_system), "en" to "English", "bn" to "বাংলা")
    // A radio list, not chips: chips in one row squeezed "বাংলা" and "English" apart (issue #101).
    ChoiceList(options, prefs.language, onSelect = { code ->
        if (prefs.language != code) {
            prefs.language = code
            onChanged()
        }
    }, modifier = Modifier.padding(top = 4.dp))
}
