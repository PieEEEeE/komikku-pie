package mihon.feature.migration.list.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun MigrationMangaDialog(
    onDismissRequest: () -> Unit,
    copy: Boolean,
    totalCount: Int,
    skippedCount: Int,
    // KMK -->
    inLibraryCount: Int = 0,
    duplicateCount: Int = 0,
    // KMK <--
    onMigrate: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = {
            Text(
                text = pluralStringResource(
                    resource = if (copy) {
                        MR.plurals.migrationListScreen_migrateDialog_copyTitle
                    } else {
                        MR.plurals.migrationListScreen_migrateDialog_migrateTitle
                    },
                    count = totalCount,
                    totalCount,
                ),
            )
        },
        text = {
            // KMK -->
            val showInLibrary = !copy && inLibraryCount > 0
            val showDuplicates = !copy && duplicateCount > 0
            if (skippedCount > 0 || showInLibrary || showDuplicates) {
                Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small)) {
                    // KMK <--
                    if (skippedCount > 0) {
                        Text(
                            text = pluralStringResource(
                                resource = MR.plurals.migrationListScreen_migrateDialog_skipText,
                                count = skippedCount,
                                skippedCount,
                            ),
                        )
                    }
                    // KMK -->
                    if (showInLibrary) {
                        Text(
                            text = pluralStringResource(
                                resource = KMR.plurals.migrationListScreen_migrateDialog_inLibraryText,
                                count = inLibraryCount,
                                inLibraryCount,
                            ),
                        )
                    }
                    if (showDuplicates) {
                        Text(
                            text = pluralStringResource(
                                resource = KMR.plurals.migrationListScreen_migrateDialog_duplicatesText,
                                count = duplicateCount,
                                duplicateCount,
                            ),
                        )
                    }
                }
            }
            // KMK <--
        },
        confirmButton = {
            TextButton(onClick = onMigrate) {
                Text(
                    text = stringResource(
                        resource = if (copy) {
                            MR.strings.migrationListScreen_migrateDialog_copyLabel
                        } else {
                            MR.strings.migrationListScreen_migrateDialog_migrateLabel
                        },
                    ),
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.migrationListScreen_migrateDialog_cancelLabel))
            }
        },
    )
}
