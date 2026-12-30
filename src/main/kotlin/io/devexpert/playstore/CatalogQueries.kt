package io.devexpert.playstore

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory

/**
 * Read-only queries over the store catalog. Validates the arguments and renders results as JSON;
 * nothing here can modify anything in Play, so there is no confirm gate.
 */
class CatalogQueries(private val catalog: PlayCatalog) {
    private val logger = LoggerFactory.getLogger(CatalogQueries::class.java)
    private val json = Json { prettyPrint = true }

    fun appDetails(packageName: String, language: String): CommandResult {
        val validatedPackage = validatePackageName(packageName)
        validateLanguageTag(language)
        return render(AppDetailsView.serializer()) { catalog.getAppDetails(validatedPackage, language) }
    }

    fun storeListings(packageName: String): CommandResult {
        val validated = validatePackageName(packageName)
        return render(ListSerializer(StoreListingInfo.serializer())) { catalog.listStoreListings(validated) }
    }

    fun subscriptions(packageName: String): CommandResult {
        val validated = validatePackageName(packageName)
        return render(ListSerializer(SubscriptionInfo.serializer())) { catalog.listSubscriptions(validated) }
    }

    // Error boundary: any Play API failure becomes a failed CommandResult instead of escaping to the transport.
    @Suppress("TooGenericExceptionCaught")
    private fun <T> render(serializer: KSerializer<T>, fetch: () -> T): CommandResult = try {
        CommandResult(executed = true, success = true, message = json.encodeToString(serializer, fetch()))
    } catch (e: Exception) {
        logger.error("Catalog query failed: {}", e.message)
        CommandResult(executed = true, success = false, message = "Operation failed: ${e.message}")
    }
}
