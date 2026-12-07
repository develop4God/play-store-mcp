package io.devexpert.playstore

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.io.File

/**
 * Applies the confirm gate: writes only reach the [PlayPublisher] when the request says `confirm=true`.
 */
class ReleaseCommands(private val publisher: PlayPublisher) {
    private val logger = LoggerFactory.getLogger(ReleaseCommands::class.java)
    private val json = Json { prettyPrint = true }

    // Error boundary: any Play API failure becomes a failed CommandResult instead of escaping to the transport.
    @Suppress("TooGenericExceptionCaught")
    fun listReleases(packageName: String): CommandResult {
        val validated = validatePackageName(packageName)
        return try {
            val releases = publisher.listReleases(validated)
            CommandResult(
                executed = true,
                success = true,
                message = json.encodeToString(ListSerializer(PlayStoreRelease.serializer()), releases),
            )
        } catch (e: Exception) {
            logger.error("Listing releases failed: {}", e.message)
            CommandResult(executed = true, success = false, message = "Operation failed: ${e.message}")
        }
    }

    fun deploy(request: DeployRequest): CommandResult {
        if (!request.confirm) {
            val held = if (request.sendForReview) SENT_FOR_REVIEW_NOTE else heldNote(request.track)
            val sizeMb = File(request.apkPath).length() / BYTES_PER_MB
            return dryRunResult(
                "upload ${request.apkPath} ($sizeMb MB) to the ${request.track} track of " +
                    "${request.packageName}, release notes in ${request.releaseNotes.keys.ifEmpty { setOf("no language") }}" +
                    "${priorityNote(request)}$held",
                RELEASE_UNCHECKED,
            )
        }
        val result = publisher.deploy(request)
        // Report the priority only once Play has accepted the release that carries it.
        val priority = request.inAppUpdatePriority?.takeIf { result.success }
        return toCommandResult(
            priority?.let {
                result.copy(message = "In-app update priority: ${describeInAppUpdatePriority(it)}\n${result.message}")
            } ?: result,
        )
    }

    fun promote(request: PromoteRequest): CommandResult {
        if (!request.confirm) {
            return dryRunResult(
                "promote version ${request.versionCode} of ${request.packageName} " +
                    "from ${request.fromTrack} to ${request.toTrack} (its release notes and in-app update priority, if any, are kept)",
                RELEASE_UNCHECKED,
            )
        }
        return toCommandResult(publisher.promote(request))
    }

    fun updateReleaseNotes(request: UpdateReleaseNotesRequest): CommandResult {
        if (!request.confirm) {
            return dryRunResult(
                "replace the release notes of version ${request.versionCode} on the ${request.track} track of " +
                    "${request.packageName} with notes in ${request.releaseNotes.keys}${heldNote(request.track)}",
                RELEASE_UNCHECKED,
            )
        }
        return toCommandResult(publisher.updateReleaseNotes(request))
    }

    private fun priorityNote(request: DeployRequest) =
        request.inAppUpdatePriority?.let { ", in-app update priority ${describeInAppUpdatePriority(it)}" }.orEmpty()

    private fun heldNote(track: String) = if (TrackPolicy.holdsForReview(track)) {
        " (production: saved as a draft only, NOT sent for review; a human sends it in the Play Console)"
    } else {
        ""
    }

    private fun toCommandResult(result: PlayStoreDeploymentResult) = CommandResult(
        executed = true,
        success = result.success,
        message = buildString {
            appendLine(if (result.success) "SUCCESS" else "FAILED")
            appendLine("Package: ${result.packageName}")
            appendLine("Track: ${result.track}")
            result.versionCode?.let { appendLine("Version code: $it") }
            result.deploymentId?.let { appendLine("Edit id: $it") }
            append(result.message)
        },
    )

    private companion object {
        const val BYTES_PER_MB = 1024L * 1024L
        const val RELEASE_UNCHECKED = "credentials, permissions, version code and track state"
    }
}

private const val SENT_FOR_REVIEW_NOTE =
    " (production: will be SENT for review automatically; cancel it in the Play Console before it reaches users)"
