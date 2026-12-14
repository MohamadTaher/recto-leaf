package leaf.novel.presentation.reader.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import dev.icerock.moko.resources.StringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import leaf.novel.presentation.reader.components.NovelOptionToggle
import leaf.novel.ui.reader.NovelTextReplacements
import leaf.novel.ui.reader.setting.NovelTextReplacement
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Add
import mihon.icons.materialsymbols.rounded.Delete
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.secondaryItemAlpha
import java.text.NumberFormat

private enum class ReplacementScope {
    NOVEL,
    APP_WIDE,
}

/**
 * [chapterText] is the open chapter as the book has it, for each rule to show how often it
 * matches there; null while it loads, or when there is none, and the counts are left out.
 */
@Composable
fun NovelTextReplacementDialog(
    chapterText: String?,
    appWideRules: String,
    novelRules: String,
    onDismissRequest: () -> Unit,
    onSaveAppWide: (String) -> Unit,
    onSaveNovel: (String) -> Unit,
) {
    var scope by remember { mutableStateOf(ReplacementScope.NOVEL) }
    var appWideDraft by remember(appWideRules) { mutableStateOf(rulesDraft(appWideRules)) }
    var novelDraft by remember(novelRules) { mutableStateOf(rulesDraft(novelRules)) }
    val rules = if (scope == ReplacementScope.NOVEL) novelDraft else appWideDraft
    // Set by "Add a rule" and cleared once the new rule has the cursor.
    var focusNewRule by remember { mutableStateOf(false) }
    // Compared as they would be saved, so a rule added and left empty is not an edit to lose.
    val novelChanged = novelDraft.encoded() != rulesDraft(novelRules).encoded()
    val appWideChanged = appWideDraft.encoded() != rulesDraft(appWideRules).encoded()
    val unchanged = !novelChanged && !appWideChanged

    fun updateRules(updated: List<NovelTextReplacement>) {
        if (scope == ReplacementScope.NOVEL) novelDraft = updated else appWideDraft = updated
    }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        // A stray tap beside the dialog or a Back meant for the keyboard would otherwise throw away
        // rules typed by hand; with edits pending, Cancel is the way out.
        properties = DialogProperties(dismissOnBackPress = unchanged, dismissOnClickOutside = unchanged),
        title = { Text(stringResource(MR.strings.leaf_novel_reader_heading_replacements)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small)) {
                    ScopeChip(
                        label = MR.strings.leaf_novel_reader_replacements_this_novel,
                        rules = novelDraft,
                        selected = scope == ReplacementScope.NOVEL,
                        onClick = { scope = ReplacementScope.NOVEL },
                    )
                    ScopeChip(
                        label = MR.strings.leaf_novel_reader_replacements_app_wide,
                        rules = appWideDraft,
                        selected = scope == ReplacementScope.APP_WIDE,
                        onClick = { scope = ReplacementScope.APP_WIDE },
                    )
                }

                rules.forEachIndexed { index, rule ->
                    Column {
                        ReplacementRow(
                            rule = rule,
                            focus = focusNewRule && index == rules.lastIndex,
                            onFocused = { focusNewRule = false },
                            onChange = { updateRules(rules.replacing(index, it)) },
                            onDelete = {
                                updateRules(rules.removing(index).takeIf { it.isNotEmpty() } ?: emptyRule())
                            },
                        )
                        RuleOptions(
                            rule = rule,
                            chapterText = chapterText,
                            onChange = { updateRules(rules.replacing(index, it)) },
                        )
                    }
                }

                TextButton(
                    onClick = {
                        updateRules(rules + NovelTextReplacement())
                        focusNewRule = true
                    },
                ) {
                    Icon(
                        imageVector = MaterialSymbols.Rounded.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(stringResource(MR.strings.leaf_novel_reader_add_replacement))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    // Both tabs, because switching tabs is not a save: a draft left behind on the
                    // other one is still an edit the person made.
                    if (novelChanged) onSaveNovel(novelDraft.encoded())
                    if (appWideChanged) onSaveAppWide(appWideDraft.encoded())
                    onDismissRequest()
                },
            ) {
                Text(stringResource(MR.strings.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(stringResource(MR.strings.action_cancel))
            }
        },
    )
}

/** A scope, with how many rules it holds so the other tab's rules are not out of mind. */
@Composable
private fun ScopeChip(
    label: StringResource,
    rules: List<NovelTextReplacement>,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val count = rules.count { it.pattern.isNotBlank() }
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Text(stringResource(label))
            if (count > 0) {
                Text(
                    text = count.toString(),
                    modifier = Modifier
                        .padding(start = MaterialTheme.padding.extraSmall)
                        .secondaryItemAlpha(),
                )
            }
        },
    )
}

@Composable
private fun ReplacementRow(
    rule: NovelTextReplacement,
    focus: Boolean,
    onFocused: () -> Unit,
    onChange: (NovelTextReplacement) -> Unit,
    onDelete: () -> Unit,
) {
    val findFocus = remember { FocusRequester() }
    LaunchedEffect(focus) {
        if (focus) {
            findFocus.requestFocus()
            onFocused()
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        ReplacementField(
            value = rule.pattern,
            onValueChange = { onChange(rule.copy(pattern = it)) },
            placeholder = stringResource(MR.strings.leaf_novel_reader_replacement_find),
            imeAction = ImeAction.Next,
            modifier = Modifier
                .weight(1f)
                .focusRequester(findFocus),
        )
        Text(
            text = "→",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.secondaryItemAlpha(),
        )
        ReplacementField(
            value = rule.replacement,
            onValueChange = { onChange(rule.copy(replacement = it)) },
            placeholder = stringResource(MR.strings.leaf_novel_reader_replacement_replace),
            imeAction = ImeAction.Done,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = MaterialSymbols.Rounded.Delete,
            contentDescription = stringResource(MR.strings.action_delete),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .size(40.dp)
                .clickable(onClick = onDelete)
                .padding(11.dp),
        )
    }
}

/**
 * The rule's switches, short like a code editor's so they fit under the row, and what the rule
 * finds in the open chapter, so a rule can be tried without saving it and going to look.
 */
@Composable
private fun RuleOptions(
    rule: NovelTextReplacement,
    chapterText: String?,
    onChange: (NovelTextReplacement) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = MaterialTheme.padding.extraSmall),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
    ) {
        NovelOptionToggle("Aa", MR.strings.leaf_novel_search_match_case, rule.caseSensitive) {
            onChange(rule.copy(caseSensitive = it))
        }
        // A regular expression says for itself where a word ends, so the switch has no say there.
        NovelOptionToggle(
            "ab|",
            MR.strings.leaf_novel_search_whole_words,
            rule.matchWholeWord,
            enabled = !rule.isRegex,
        ) {
            onChange(rule.copy(matchWholeWord = it))
        }
        NovelOptionToggle(".*", MR.strings.leaf_novel_reader_replacement_regex, rule.isRegex) {
            onChange(rule.copy(isRegex = it))
        }
        RuleStatus(rule, chapterText, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun RuleStatus(rule: NovelTextReplacement, chapterText: String?, modifier: Modifier = Modifier) {
    if (rule.pattern.isBlank()) return
    val matching = listOf(rule.pattern, rule.isRegex, rule.caseSensitive, rule.matchWholeWord)
    // Compiling is quick and tells a broken pattern apart at once. Counting goes off the main
    // thread, where a pattern that backtracks badly through a long chapter would stall typing.
    val valid = remember(matching) { NovelTextReplacements.matches(rule, "") != null }
    val matches by produceState<Int?>(null, matching, chapterText) {
        value = chapterText?.let { withContext(Dispatchers.Default) { NovelTextReplacements.matches(rule, it) } }
    }
    val text = when {
        !valid -> stringResource(MR.strings.leaf_novel_reader_replacement_invalid)
        matches == null -> return
        matches == 0 -> stringResource(MR.strings.leaf_novel_reader_replacement_no_match)
        else -> {
            val count = matches ?: 0
            val shown = if (count >= NovelTextReplacements.MAX_COUNTED) {
                "${NovelTextReplacements.MAX_COUNTED}+"
            } else {
                NumberFormat.getIntegerInstance().format(count)
            }
            // An empty replacement deletes, which is easy to do by accident and worth saying.
            if (rule.replacement.isEmpty()) {
                stringResource(MR.strings.leaf_novel_reader_replacement_removes, shown)
            } else {
                stringResource(MR.strings.leaf_novel_reader_replacement_matches, shown)
            }
        }
    }
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = if (!valid) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.End,
        maxLines = 2,
        modifier = modifier,
    )
}

@Composable
private fun ReplacementField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    imeAction: ImeAction,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = imeAction),
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            decorationBox = { innerTextField ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    innerTextField()
                }
            },
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

private fun rulesDraft(rules: String): List<NovelTextReplacement> =
    NovelTextReplacements.parse(rules).ifEmpty(::emptyRule)

private fun emptyRule() = listOf(NovelTextReplacement())

/** Every field kept, so an option this editor does not show survives an edit here. */
private fun List<NovelTextReplacement>.encoded(): String =
    NovelTextReplacements.encode(filter { it.pattern.isNotBlank() })

private fun List<NovelTextReplacement>.replacing(index: Int, rule: NovelTextReplacement) =
    toMutableList().also { it[index] = rule }

private fun List<NovelTextReplacement>.removing(index: Int) =
    toMutableList().also { it.removeAt(index) }
