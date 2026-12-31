package eu.kanade.tachiyomi.extension.api

import android.content.Context
import eu.kanade.domain.extension.interactor.RefreshExtensionStores
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.findAvailable
import eu.kanade.tachiyomi.extension.model.isOutdatedComparedTo
import kotlinx.coroutines.flow.first
import mihon.domain.extension.model.FetchedExtensions
import mihon.domain.extension.repository.ExtensionStoreRepository
import tachiyomi.core.common.util.lang.withIOContext
import uy.kohesive.injekt.injectLazy

internal class ExtensionApi {

    private val repository: ExtensionStoreRepository by injectLazy()

    // KMK -->
    private val refreshExtensionStores: RefreshExtensionStores by injectLazy()
    private val extensionManager: ExtensionManager by injectLazy()
    // KMK <--

    // SY -->
    private val sourcePreferences: SourcePreferences by injectLazy()
    // SY <--

    // KMK -->
    suspend fun findExtensions(): FetchedExtensions {
        // KMK <--
        // KMK -->
        val disabledRepos = sourcePreferences.disabledRepos.get()
        // KMK <--
        return withIOContext {
            repository.fetchExtensions(
                // KMK -->
                disabledRepos,
                // KMK <--
            )
        }
    }

    suspend fun checkForUpdates(context: Context) {
        // KMK -->
        val changedStores = withIOContext { refreshExtensionStores().toMutableList() }
        // KMK <--

        val extensions = findExtensions()
            // KMK -->
            .also { changedStores += it.changedStores }
            .extensions
        extensionManager.warnAboutChangedStores(changedStores)

        // Reuse the extensions already loaded by ExtensionManager instead of scanning all APKs twice
        val installedExtensions = withIOContext {
            extensionManager.isInitialized.first { it }
            extensionManager.installedExtensionsFlow.value
        }
        // KMK <--

        val extensionsWithUpdate = mutableListOf<Extension.Installed>()
        for (installedExt in installedExtensions) {
            // KMK -->
            // Match on package name and signing key: other stores can publish the same package name
            val availableExt = installedExt.findAvailable(extensions) ?: continue
            val hasUpdate = installedExt.isOutdatedComparedTo(availableExt)
            // KMK <--
            if (hasUpdate) {
                extensionsWithUpdate.add(installedExt)
            }
        }

        if (extensionsWithUpdate.isNotEmpty()) {
            ExtensionUpdateNotifier(context).promptUpdates(extensionsWithUpdate.map { it.name })
        }
    }
}
