package io.devexpert.playstore

/** Outcome of a store-presence write. */
data class WriteResult(val success: Boolean, val editId: String?, val message: String)

/** Image writes of the store listing. Implemented by [PlayImageClient]; tests substitute a fake. */
interface PlayImagePublisher {
    fun replaceImages(request: ReplaceStoreImagesRequest): WriteResult
}
