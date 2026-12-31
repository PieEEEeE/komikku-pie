package eu.kanade.presentation.manga.components

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.icerock.moko.resources.StringResource
import eu.kanade.domain.chapter.interactor.RemoveDuplicateChapters
import kotlinx.collections.immutable.toImmutableList
import tachiyomi.core.common.preference.CheckboxState
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.LabeledCheckbox
import tachiyomi.presentation.core.components.WheelTextPicker
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.math.absoluteValue

@Composable
fun DeleteChaptersDialog(
    onDismissRequest: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismissRequest()
                    onConfirm()
                },
            ) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
        title = {
            Text(text = stringResource(MR.strings.are_you_sure))
        },
        text = {
            Text(text = stringResource(MR.strings.confirm_delete_chapters))
        },
    )
}

// KMK -->
@Composable
fun ClearMangaDialog(
    onDismissRequest: () -> Unit,
    onConfirm: (Boolean, Boolean) -> Unit,
) {
    var list by remember {
        mutableStateOf(
            buildList<CheckboxState.State<StringResource>> {
                add(CheckboxState.State.None(KMR.strings.downloaded_data))
                add(CheckboxState.State.None(KMR.strings.chapters_from_database))
            },
        )
    }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
        confirmButton = {
            TextButton(
                enabled = list.any { it.isChecked },
                onClick = {
                    onDismissRequest()
                    onConfirm(
                        list[0].isChecked,
                        list[1].isChecked,
                    )
                },
            ) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
        title = {
            Text(text = stringResource(MR.strings.action_remove))
        },
        text = {
            Column {
                list.forEachIndexed { index, state ->
                    LabeledCheckbox(
                        label = stringResource(state.value),
                        checked = state.isChecked,
                        onCheckedChange = {
                            val mutableList = list.toMutableList()
                            mutableList[index] = state.next() as CheckboxState.State<StringResource>
                            list = mutableList.toList()
                        },
                    )
                }
            }
        },
    )
}

@Composable
fun RemoveDuplicateChaptersDialog(
    preview: RemoveDuplicateChapters.Preview,
    onDismissRequest: () -> Unit,
    onConfirm: (LibraryPreferences.DuplicateChapterMode, Boolean) -> Unit,
) {
    var selectedMode by remember {
        mutableStateOf(
            if (preview.sameScanlatorCount > 0) {
                LibraryPreferences.DuplicateChapterMode.SameScanlator
            } else {
                LibraryPreferences.DuplicateChapterMode.AllScanlators
            },
        )
    }
    var deleteDownloads by remember { mutableStateOf(false) }

    val selectedCount = when (selectedMode) {
        LibraryPreferences.DuplicateChapterMode.SameScanlator -> preview.sameScanlatorCount
        LibraryPreferences.DuplicateChapterMode.AllScanlators -> preview.allScanlatorsCount
        LibraryPreferences.DuplicateChapterMode.Disabled -> 0
    }
    val selectedDownloadedCount = when (selectedMode) {
        LibraryPreferences.DuplicateChapterMode.SameScanlator -> preview.sameScanlatorDownloadedCount
        LibraryPreferences.DuplicateChapterMode.AllScanlators -> preview.allScanlatorsDownloadedCount
        LibraryPreferences.DuplicateChapterMode.Disabled -> 0
    }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
        confirmButton = {
            TextButton(
                enabled = selectedCount > 0,
                onClick = {
                    onDismissRequest()
                    onConfirm(selectedMode, deleteDownloads && selectedDownloadedCount > 0)
                },
            ) {
                Text(text = stringResource(MR.strings.action_remove))
            }
        },
        title = {
            Text(text = stringResource(KMR.strings.action_remove_duplicate_chapters))
        },
        text = {
            Column {
                Text(
                    text = stringResource(KMR.strings.remove_duplicate_chapters_description),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(modifier = Modifier.height(MaterialTheme.padding.small))
                val modes = listOf(
                    Triple(
                        LibraryPreferences.DuplicateChapterMode.SameScanlator,
                        stringResource(KMR.strings.pref_deduplicate_source_chapters_same_scanlator),
                        preview.sameScanlatorCount,
                    ),
                    Triple(
                        LibraryPreferences.DuplicateChapterMode.AllScanlators,
                        stringResource(KMR.strings.pref_deduplicate_source_chapters_all_scanlators),
                        preview.allScanlatorsCount,
                    ),
                )
                modes.forEach { (mode, label, count) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = selectedMode == mode,
                                enabled = count > 0,
                                role = Role.RadioButton,
                                onClick = { selectedMode = mode },
                            )
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = selectedMode == mode,
                            onClick = null,
                            enabled = count > 0,
                        )
                        Column(modifier = Modifier.padding(start = 12.dp)) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (count > 0) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                },
                            )
                            Text(
                                text = pluralStringResource(
                                    KMR.plurals.remove_duplicate_chapters_count,
                                    count,
                                    count,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (selectedDownloadedCount > 0) {
                    Spacer(modifier = Modifier.height(MaterialTheme.padding.extraSmall))
                    LabeledCheckbox(
                        label = stringResource(KMR.strings.remove_duplicate_chapters_delete_downloads),
                        checked = deleteDownloads,
                        onCheckedChange = { deleteDownloads = it },
                    )
                }
            }
        },
    )
}
// KMK <--

@Composable
fun SetIntervalDialog(
    interval: Int,
    nextUpdate: Instant?,
    onDismissRequest: () -> Unit,
    onValueChanged: ((Int) -> Unit)? = null,
) {
    var selectedInterval by rememberSaveable { mutableIntStateOf(if (interval < 0) -interval else 0) }

    val nextUpdateDays = remember(nextUpdate) {
        return@remember if (nextUpdate != null) {
            val now = Instant.now()
            now.until(nextUpdate, ChronoUnit.DAYS).toInt().coerceAtLeast(0)
        } else {
            null
        }
    }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(MR.strings.pref_library_update_smart_update)) },
        text = {
            Column {
                if (nextUpdateDays != null && nextUpdateDays >= 0 && interval >= 0) {
                    Text(
                        stringResource(
                            MR.strings.manga_interval_expected_update,
                            pluralStringResource(
                                MR.plurals.day,
                                count = nextUpdateDays,
                                nextUpdateDays,
                            ),
                            pluralStringResource(
                                MR.plurals.day,
                                count = interval.absoluteValue,
                                interval.absoluteValue,
                            ),
                        ),
                    )
                } else {
                    Text(
                        stringResource(MR.strings.manga_interval_expected_update_null),
                    )
                }
                Spacer(Modifier.height(MaterialTheme.padding.small))

                // KMK -->
                // Custom intervals are enabled for all build types (no `isReleaseBuildType` gate)
                // KMK <--
                if (onValueChanged != null) {
                    Text(stringResource(MR.strings.manga_interval_custom_amount))

                    BoxWithConstraints(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        val size = DpSize(width = maxWidth / 2, height = 128.dp)
                        val items =
                            // KMK -->
                            (
                                listOf(stringResource(MR.strings.action_disable)) +
                                    // KMK <--
                                    (0..FetchInterval.MAX_INTERVAL)
                                        .map {
                                            if (it == 0) {
                                                stringResource(MR.strings.label_default)
                                            } else {
                                                it.toString()
                                            }
                                        }
                                )
                                .toImmutableList()
                        WheelTextPicker(
                            items = items,
                            size = size,
                            startIndex = (
                                selectedInterval +
                                    // KMK -->
                                    1
                                ).takeIf { selectedInterval != FetchInterval.MANUAL_DISABLE } ?: 0,
                            // KMK <--
                            onSelectionChanged = { idx ->
                                selectedInterval = (
                                    idx -
                                        // KMK -->
                                        1
                                    ).takeIf { idx != 0 } ?: FetchInterval.MANUAL_DISABLE
                                // KMK <--
                            },
                        )
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onValueChanged?.invoke(selectedInterval)
                onDismissRequest()
            }) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
    )
}
