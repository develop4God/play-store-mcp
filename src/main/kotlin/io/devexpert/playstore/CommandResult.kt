package io.devexpert.playstore

/**
 * Outcome of a write command. [executed] is false for a dry run, in which case nothing was sent to Play.
 */
data class CommandResult(val executed: Boolean, val success: Boolean, val message: String)

/** The result of a write that was not confirmed: states the plan and what was NOT checked. */
internal fun dryRunResult(plan: String, unchecked: String) =
    CommandResult(
        executed = false,
        success = true,
        message = "DRY RUN - nothing was sent to Google Play.\nWould $plan.\n" +
            "Only the input was validated: $unchecked are not checked until you run again with confirm=true."
    )
