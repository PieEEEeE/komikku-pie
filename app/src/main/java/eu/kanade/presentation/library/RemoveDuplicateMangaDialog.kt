package eu.kanade.presentation.library

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.domain.manga.interactor.MergeDuplicateSourceManga
import tachiyomi.domain.manga.service.InSourceDuplicateGroup
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.LabeledCheckbox
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource

// KMK -->
@Composable
fun RemoveDuplicateMangaDialog(
    summaries: List<MergeDuplicateSourceManga.SourceDuplicateSummary>,
    onDismissRequest: () -> Unit,
    onConfirm: (selectedGroups: List<InSourceDuplicateGroup>, deleteDownloads: Boolean) -> Unit,
) {
    var selectedSourceIds by remember(summaries) {
        mutableStateOf(summaries.map { it.sourceId }.toSet())
    }
    var deleteDownloads by remember { mutableStateOf(false) }

    val selectedSummaries = summaries.filter { it.sourceId in selectedSourceIds }
    val selectedGroups = selectedSummaries.flatMap { it.groups }
    val totalSelectedDuplicates = selectedSummaries.sumOf { it.duplicateCount }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
        confirmButton = {
            TextButton(
                enabled = totalSelectedDuplicates > 0,
                onClick = {
                    onDismissRequest()
                    onConfirm(selectedGroups, deleteDownloads)
                },
            ) {
                Text(
                    text = pluralStringResource(
                        KMR.plurals.remove_duplicate_entries_action,
                        totalSelectedDuplicates,
                        totalSelectedDuplicates,
                    ),
                )
            }
        },
        title = {
            Text(text = stringResource(KMR.strings.action_remove_duplicate_entries))
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = stringResource(KMR.strings.remove_duplicate_entries_description),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(modifier = Modifier.height(MaterialTheme.padding.small))
                summaries.forEach { summary ->
                    val checked = summary.sourceId in selectedSourceIds
                    val countLabel = pluralStringResource(
                        KMR.plurals.remove_duplicate_chapters_count,
                        summary.duplicateCount,
                        summary.duplicateCount,
                    )
                    LabeledCheckbox(
                        label = "${summary.sourceName} ($countLabel)",
                        checked = checked,
                        onCheckedChange = { isChecked ->
                            selectedSourceIds = if (isChecked) {
                                selectedSourceIds + summary.sourceId
                            } else {
                                selectedSourceIds - summary.sourceId
                            }
                        },
                    )
                    val sampleTitles = summary.groups.take(3).joinToString(", ") { it.kept.title }
                    if (sampleTitles.isNotEmpty()) {
                        val suffix = if (summary.groups.size > 3) ", …" else ""
                        Text(
                            text = sampleTitles + suffix,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 36.dp, bottom = 4.dp),
                        )
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = MaterialTheme.padding.small))
                LabeledCheckbox(
                    label = stringResource(KMR.strings.remove_duplicate_entries_delete_downloads),
                    checked = deleteDownloads,
                    onCheckedChange = { deleteDownloads = it },
                )
            }
        },
    )
}
// KMK <--
