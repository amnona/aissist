package com.aissist.data

/** Plain-text descriptions of a refresh, shared by the screens and the notification (unit-tested). */
object RunSummary {
    fun triggerLabel(trigger: String): String = when (trigger) {
        "manual" -> "Triggered by you"
        "scheduled" -> "Automatic"
        "import" -> "Imported"
        else -> "From another device"
    }

    fun itemCount(n: Int): String = if (n == 1) "1 item" else "$n items"

    /** "7 of 8 interests worked · 1 failed", or null when the run has no per-interest results. */
    fun interestsLine(results: List<InterestResult>): String? {
        val done = results.filter { it.status != InterestResult.PENDING }
        if (results.isEmpty()) return null
        val failed = done.count { it.status == InterestResult.FAILED }
        val worked = done.size - failed
        val total = results.size
        val noun = if (total == 1) "interest" else "interests"
        return when {
            done.size < total -> "${done.size} of $total $noun done" + if (failed > 0) " · $failed failed" else ""
            failed == 0 -> "All $total $noun worked"
            worked == 0 -> "All $total $noun failed"
            else -> "$worked of $total $noun worked · $failed failed"
        }
    }

    /** One interest's outcome: "3 items", "nothing new since the last run", "failed: …", "working…". */
    fun resultText(r: InterestResult): String = when (r.status) {
        InterestResult.PENDING -> "working…"
        InterestResult.FAILED -> "failed" + (r.message?.let { ": $it" } ?: "")
        InterestResult.EMPTY -> r.message ?: "nothing new"
        else -> itemCount(r.nItems)
    }

    /** "Refresh done: 12 new items · 1 interest failed" (a snackbar when a refresh finishes). */
    fun finishedMessage(d: Digest): String {
        val failed = d.results.count { it.status == InterestResult.FAILED }
        val failedPart = when (failed) {
            0 -> ""
            1 -> " · 1 interest failed"
            else -> " · $failed interests failed"
        }
        return when {
            d.status == "failed" -> "Refresh failed" + (d.error?.lineSequence()?.firstOrNull()?.let { ": $it" } ?: "")
            d.nItems == 0 -> "Refresh done: nothing new$failedPart"
            else -> "Refresh done: ${if (d.nItems == 1) "1 new item" else "${d.nItems} new items"}$failedPart"
        }
    }

    /**
     * Per-interest rows for a refresh. Runs made before results were recorded (or imported) only
     * know their items, so those are counted by interest instead.
     */
    fun resultsOrFromItems(d: Digest, items: List<ItemEntity>): List<InterestResult> {
        if (d.results.isNotEmpty()) return d.results
        return items.groupBy { it.interestId ?: it.interestTitle ?: "" }.map { (key, list) ->
            InterestResult(
                interestId = list.first().interestId ?: key, title = list.firstNotNullOfOrNull { it.interestTitle } ?: "Other",
                status = InterestResult.OK, nItems = list.size,
            )
        }.sortedByDescending { it.nItems }
    }
}
