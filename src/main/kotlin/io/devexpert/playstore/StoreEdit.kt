package io.devexpert.playstore

import com.google.api.client.googleapis.json.GoogleJsonResponseException
import com.google.api.services.androidpublisher.AndroidPublisher
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger("StoreEdit")

private const val ERROR_IF_IN_REVIEW = "ERROR_IF_IN_REVIEW"
private const val HTTP_SERVER_ERROR = 500
private const val HOLD_REJECTED_MARKER = "must not be set"

/**
 * The only way this server commits store-presence changes.
 *
 * By default ([sendForReview] false) the commit is held back from Google review with `changesNotSentForReview=true`.
 * Some apps (those Google reviews automatically) reject that flag; for them the caller must opt in with
 * `sendForReview=true`, which commits without it. This is never done silently: a rejected hold is reported as an
 * error. A send never cancels a review already in progress (`ERROR_IF_IN_REVIEW`). If [block] or the commit is
 * rejected, the edit is deleted and nothing changes in Play. If the commit dies on a network error or a 5xx, Play may
 * have applied it: the edit is kept and the result says so, so a caller must not retry blindly.
 */
// Error boundary: any failure must clean up the open edit and become a failed result.
@Suppress("TooGenericExceptionCaught")
internal fun AndroidPublisher.commitStoreEdit(packageName: String, sendForReview: Boolean, block: (editId: String) -> String): WriteResult {
    var openEdit: String? = null
    var committing = false
    return try {
        val editId = edits().insert(packageName, null).execute().id
        openEdit = editId
        val summary = block(editId)
        committing = true
        val commit = edits().commit(packageName, editId)
        if (sendForReview) commit.set("changesInReviewBehavior", ERROR_IF_IN_REVIEW) else commit.setChangesNotSentForReview(true)
        commit.execute()
        openEdit = null
        WriteResult(true, editId, "$summary. ${if (sendForReview) SENT else HELD}")
    } catch (e: GoogleJsonResponseException) {
        // A 4xx is a definite answer from Play; a 5xx while committing leaves the outcome unknown.
        failedWrite(
            packageName,
            openEdit,
            FailureContext(
                committing,
                sendForReview,
                outcomeUnknown =
                committing && e.statusCode >= HTTP_SERVER_ERROR,
            ),
            e,
        )
    } catch (e: Exception) {
        // A network failure while committing leaves the outcome unknown: Play may have applied the edit.
        failedWrite(packageName, openEdit, FailureContext(committing, sendForReview, outcomeUnknown = committing), e)
    }
}

private data class FailureContext(val committing: Boolean, val sendForReview: Boolean, val outcomeUnknown: Boolean)

private fun AndroidPublisher.failedWrite(packageName: String, openEdit: String?, context: FailureContext, e: Exception): WriteResult {
    logger.error("Play write failed (edit {}, outcome unknown: {}): {}", openEdit, context.outcomeUnknown, e.message)
    if (!context.outcomeUnknown) openEdit?.let { deleteQuietly(packageName, it) }
    val outcome = when {
        context.outcomeUnknown ->
            "The commit may have been applied: check the Play Console (or get_app_details) before retrying. Edit $openEdit was left open."
        context.committing && !context.sendForReview && rejectsHold(e) ->
            "Nothing was changed in Play. This app cannot hold changes back from review; to send them to Google review, " +
                "run again with sendForReview=true."
        else -> "Nothing was changed in Play."
    }
    val reason = e.message ?: e.javaClass.simpleName
    return WriteResult(false, if (context.outcomeUnknown) openEdit else null, "Operation failed: $reason. $outcome")
}

// Google rejects the hold with a 400 whose message says the parameter must not be set; its structured error carries
// no dedicated code, so this phrase (top-level or per-error message) is the only signal. Only a Google error can reach
// this check: any other failure while committing is an unknown outcome and never gets here.
private fun rejectsHold(e: Exception): Boolean {
    val json = e as? GoogleJsonResponseException ?: return false
    val messages = listOfNotNull(json.details?.message) + json.details?.errors.orEmpty().mapNotNull { it.message }
    return json.statusCode == HTTP_BAD_REQUEST && messages.any { HOLD_REJECTED_MARKER in it }
}

private const val HTTP_BAD_REQUEST = 400
private const val HELD = "Saved as a draft: it is NOT sent for review; send it for review in the Play Console."
private const val SENT = "SENT TO GOOGLE REVIEW. With managed publishing on it will not go live until you publish it in the Play Console."

internal fun AndroidPublisher.deleteQuietly(packageName: String, editId: String) {
    runCatching { edits().delete(packageName, editId).execute() }
        .onFailure { logger.warn("Could not delete the open edit {}: {}", editId, it.message) }
}

/** Reads from a throwaway edit and always deletes it: nothing is committed. */
internal fun <T> AndroidPublisher.readEdit(packageName: String, block: (editId: String) -> T): T {
    val editId = edits().insert(packageName, null).execute().id
    try {
        return block(editId)
    } finally {
        deleteQuietly(packageName, editId)
    }
}
