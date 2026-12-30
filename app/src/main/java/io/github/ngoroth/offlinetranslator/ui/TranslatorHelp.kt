package io.github.ngoroth.offlinetranslator.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.style.TextDecoration
import java.net.URI
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.dp
import io.github.ngoroth.offlinetranslator.BuildConfig
import io.github.ngoroth.offlinetranslator.R
import io.github.ngoroth.offlinetranslator.core.TranslationProviderDescriptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val PROJECT_URL = "https://github.com/Ngoroth/offline-translator-android"

private enum class HelpDocument(val title: Int) {
    PRIVACY(R.string.help_privacy_policy), LICENSES(R.string.help_licenses),
}

object TranslatorHelpTestTags {
    const val LICENSE_LIST = "translator_help_license_list"
    const val ACTION = "translator_help_action"
    const val DIALOG = "translator_help_dialog"
    const val CLOSE = "translator_help_close"
    const val TERMS_ACTION = "translator_help_terms_action"
    const val TERMS_DIALOG = "translator_help_terms_dialog"
    const val TERMS_BACK = "translator_help_terms_back"
}

@Composable
fun TranslatorHelp(
    conversation: Boolean,
    provider: TranslationProviderDescriptor?,
    onOpenUri: ((String) -> Unit)? = null,
    activeProvider: TranslationProviderDescriptor? = provider,
    listening: Boolean = false,
) {
    var helpOpen by rememberSaveable { mutableStateOf(false) }
    val termsIdentity = if (activeProvider?.id == "tencent") activeProvider.termsUrl else activeProvider?.id
    var termsOpen by rememberSaveable(termsIdentity) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(
            onClick = { termsOpen = false; helpOpen = true },
            modifier = Modifier.heightIn(min = 48.dp).testTag(TranslatorHelpTestTags.ACTION),
        ) { Text(stringResource(R.string.help_action)) }
    }
    if (!helpOpen) return
    val showingTerms = termsOpen && activeProvider != null
    var document by rememberSaveable { mutableStateOf<HelpDocument?>(null) }
    var licenses by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    val dismiss = {
        when {
            licenses.isNotEmpty() -> licenses = ArrayList(licenses.dropLast(1))
            document != null -> document = null
            showingTerms -> termsOpen = false
            else -> helpOpen = false
        }
    }
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val resources = LocalResources.current
    val handler = LocalUriHandler.current
    var unavailableUri by remember { mutableStateOf<String?>(null) }
    val openUri: (String) -> Unit = onOpenUri ?: { uri ->
        try { handler.openUri(uri) } catch (_: IllegalArgumentException) { unavailableUri = uri }
    }
    unavailableUri?.let { address ->
        AlertDialog(
            onDismissRequest = { unavailableUri = null },
            text = { SelectionContainer { Text(address) } },
            confirmButton = { TextButton(onClick = { unavailableUri = null }) { Text(stringResource(R.string.close_action)) } },
        )
    }
    CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides configuration, LocalResources provides resources) {
    AlertDialog(
        onDismissRequest = dismiss,
        modifier = Modifier.testTag(if (showingTerms) TranslatorHelpTestTags.TERMS_DIALOG else TranslatorHelpTestTags.DIALOG),
        title = { Text(stringResource(document?.title ?: if (showingTerms) R.string.help_terms_title else R.string.help_title)) },
        text = {
            val selected = document
            if (selected != null) {
                if (selected == HelpDocument.PRIVACY) {
                    val policy = if (configuration.locales[0].language == "ru") "privacy-policy-ru.md" else "privacy-policy.md"
                    key(policy) { DocumentText("licenses/$policy", openUri) }
                } else {
                    LicenseDocuments(licenses, openUri) { path ->
                        // Back returns to the referring notice. Cycles must not grow saved state.
                        val previous = licenses.indexOf(path)
                        licenses = if (previous < 0) ArrayList(licenses + path) else ArrayList(licenses.take(previous + 1))
                    }
                }
            } else if (showingTerms) {
                TranslationTerms(activeProvider, openUri)
            } else {
                Column(
                    Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(stringResource(if (listening) R.string.listening_help else if (conversation) R.string.help_conversation else R.string.help_text))
                    Text(stringResource(when (provider?.id) {
                        "tencent" -> R.string.tencent_model_explanation
                        "mozilla" -> if (listening) R.string.mozilla_model_download_hint else R.string.mozilla_model_explanation
                        else -> R.string.help_preparation
                    }))
                    Text(stringResource(R.string.provider_privacy))
                    TextButton(onClick = { document = HelpDocument.PRIVACY }) {
                        Text(stringResource(R.string.help_privacy_policy))
                    }
                    if (activeProvider != null && (activeProvider.attribution.isNotBlank() || activeProvider.termsUrl.isNotBlank())) {
                        TextButton(
                            onClick = { termsOpen = true },
                            modifier = Modifier.heightIn(min = 48.dp).testTag(TranslatorHelpTestTags.TERMS_ACTION),
                        ) { Text(stringResource(R.string.help_terms_action)) }
                    }
                    Text(stringResource(R.string.help_about), style = MaterialTheme.typography.titleMedium)
                    Text("${stringResource(R.string.app_name)} ${BuildConfig.VERSION_NAME}")
                    val email = "daniil.dm.sterkhov@gmail.com"
                    TextButton(onClick = { openUri("mailto:$email") }) { Text(email) }
                    TextButton(onClick = { document = HelpDocument.LICENSES }) {
                        Text(stringResource(R.string.help_licenses))
                    }
                    TextButton(onClick = { openUri(PROJECT_URL) }) {
                        Text(stringResource(R.string.help_source_code))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = dismiss,
                modifier = Modifier.heightIn(min = 48.dp)
                    .testTag(if (showingTerms) TranslatorHelpTestTags.TERMS_BACK else TranslatorHelpTestTags.CLOSE),
            ) { Text(stringResource(R.string.close_action)) }
        },
    )
    }
}

@Composable
private fun LicenseDocuments(history: List<String>, openUri: (String) -> Unit, onSelect: (String) -> Unit) {
    val assets = LocalContext.current.assets
    val files by produceState(emptyList<String>(), assets) {
        value = withContext(Dispatchers.IO) {
            fun collect(directory: String): List<String> = assets.list(directory).orEmpty().flatMap { name ->
                val path = "$directory/$name"
                collect(path).ifEmpty { listOf(path) }
            }
            val notices = collect("licenses").filterNot { it.startsWith("licenses/privacy-policy") }
            // Native AARs also contain non-license assets. Only include the notice trees and license files.
            val mozilla = collect("mozilla-native/licenses")
            val tencent = collect("tencent-native").filter { it.substringAfterLast('/').startsWith("LICENSE") }
            val tiny = listOf("LICENSE", "LICENSE-EXCEPTION.md", "NOTICE.txt").map { "tinyasr/$it" }
            (notices + mozilla + tencent + tiny).sortedWith(compareBy({ it != "licenses/THIRD_PARTY_NOTICES.md" }, { it }))
        }
    }
    val listState = rememberLazyListState()
    val selected = history.lastOrNull()
    if (selected != null && selected in files) {
        key(selected) {
            DocumentText(selected, openUri) { target ->
                if (target !in files) false else {
                    onSelect(target)
                    true
                }
            }
        }
        return
    }
    LazyColumn(Modifier.heightIn(max = 400.dp).testTag(TranslatorHelpTestTags.LICENSE_LIST), state = listState) {
        items(files, key = { it }) { path ->
            TextButton(onClick = { onSelect(path) }) {
                Text(when {
                    path == "licenses/THIRD_PARTY_NOTICES.md" -> "Third-party notices"
                    path.startsWith("mozilla-native/") -> "Mozilla / " + path.removePrefix("mozilla-native/licenses/")
                    path.startsWith("tencent-native/") -> "Tencent / " + path.removePrefix("tencent-native/")
                    else -> path.removePrefix("licenses/").removePrefix("LICENSES/")
                })
            }
        }
    }
}

// Only the bundled Markdown uses inline links. Keep verbatim license files as plain text.
private val inlineLink = Regex("""\[([^\]]+)]\(([^)]+)\)|<(https://[^>]+)>""")

@Composable
private fun DocumentText(path: String, openUri: (String) -> Unit, openLocal: (String) -> Boolean = { false }) {
    val assets = LocalContext.current.assets
    val markdown = path.startsWith("licenses/") && path.endsWith(".md")
    val paragraphs by produceState(emptyList<String>(), path) {
        value = withContext(Dispatchers.IO) {
            assets.open(path).bufferedReader().use { reader ->
                reader.readText().replace("\r\n", "\n").split("\n\n").filterNot { it.isBlank() }
            }
        }
    }
    val links = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
    LazyColumn(Modifier.heightIn(max = 400.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items(paragraphs) { paragraph ->
            SelectionContainer {
                if (!markdown) Text(paragraph) else {
                    val heading = paragraph.startsWith('#')
                    val text = paragraph.trimStart('#', ' ').replace("`", "").replace("**", "").replace("\n- ", "\n• ").removePrefix("- ")
                    val formatted = buildAnnotatedString {
                        var start = 0
                        for (match in inlineLink.findAll(text)) {
                            append(text.substring(start, match.range.first))
                            val (label, href, bare) = match.destructured
                            val uri = href.ifEmpty { bare }
                            val target = URI(uri)
                            val local = if (!target.isAbsolute && target.authority == null) {
                                URI(path).resolve(target).normalize().path
                            } else null
                            withLink(LinkAnnotation.Clickable(uri, links) {
                                when {
                                    local != null && openLocal(local) -> Unit
                                    local != null && local.startsWith("licenses/") ->
                                        openUri("$PROJECT_URL/blob/main/" + local.removePrefix("licenses/") +
                                            (target.fragment?.let { "#$it" } ?: ""))
                                    target.scheme == "https" || target.scheme == "mailto" -> openUri(uri)
                                }
                            }) {
                                append(label.ifEmpty { bare })
                            }
                            start = match.range.last + 1
                        }
                        append(text.substring(start))
                    }
                    Text(formatted, style = if (heading) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun TranslationTerms(
    provider: TranslationProviderDescriptor,
    openUri: (String) -> Unit,
) {
    Column(
        Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (provider.attribution.isNotBlank()) {
            Text(provider.attribution)
        }
        if (provider.termsUrl.isNotBlank()) {
            TextButton(
                onClick = { openUri(provider.termsUrl) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.provider_terms)) }
        }
    }
}
