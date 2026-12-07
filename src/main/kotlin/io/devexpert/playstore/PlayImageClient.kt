package io.devexpert.playstore

import com.google.api.client.http.ByteArrayContent
import com.google.api.services.androidpublisher.AndroidPublisher
import org.slf4j.LoggerFactory
import java.io.File

/** Replaces store listing images through the Google Play Android Publisher API. */
class PlayImageClient internal constructor(publisherSupplier: () -> AndroidPublisher) : PlayImagePublisher {
    private val logger = LoggerFactory.getLogger(PlayImageClient::class.java)
    private val publisher: AndroidPublisher by lazy(publisherSupplier)

    override fun replaceImages(request: ReplaceStoreImagesRequest): WriteResult {
        logger.info("Replacing images in {} slot(s) of {}", request.replacements.size, request.packageName)
        return publisher.commitStoreEdit(request.packageName, request.sendForReview) { editId ->
            val snapshot = snapshotValidatedFiles(request)
            val summaries = request.replacements.map { replace(request.packageName, editId, it, snapshot) }
            "Replaced " + summaries.joinToString("; ")
        }
    }

    private fun replace(packageName: String, editId: String, replacement: ImageReplacement, snapshot: Map<String, ByteArray>): String {
        val images = publisher.edits().images()
        images.deleteall(packageName, editId, replacement.language, replacement.imageType).execute()
        val ids = replacement.images.map { image ->
            val content = ByteArrayContent(image.mimeType, snapshot.getValue(image.path))
            val id = images.upload(packageName, editId, replacement.language, replacement.imageType, content).execute().image?.id
            id ?: throw PlayStoreException("Play accepted an upload of ${File(image.path).name} but returned no image")
        }
        return "${replacement.language} ${replacement.imageType} (${ids.size} image(s), ids $ids)"
    }

    /**
     * Reads every file once and checks it against the hash taken at validation, possibly minutes earlier. The upload
     * then sends these same bytes, so nothing can change between the check and the upload.
     */
    private fun snapshotValidatedFiles(request: ReplaceStoreImagesRequest): Map<String, ByteArray> =
        request.replacements.flatMap { it.images }.associate { image ->
            val file = File(image.path)
            val bytes = if (file.isFile) file.readBytes() else null
            if (bytes == null || StoreImageRules.sha256Of(bytes) != image.sha256) {
                throw InvalidRequestException("${file.name} changed after it was validated; run again")
            }
            image.path to bytes
        }
}
