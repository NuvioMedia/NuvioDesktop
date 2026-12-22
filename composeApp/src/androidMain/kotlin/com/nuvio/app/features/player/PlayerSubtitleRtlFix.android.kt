package com.nuvio.app.features.player

import android.text.SpannableStringBuilder
import android.text.Spanned
import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.CuesWithTiming

@VisibleForTesting(otherwise = VisibleForTesting.NONE)
internal var PlayerSubtitleRtlFix.spannedBuilderFactory: (() -> PlayerSubtitleRtlFix.ReplaceableAppendable)?
    get() = testBuilderFactory
    set(value) { testBuilderFactory = value }

private var testBuilderFactory: (() -> PlayerSubtitleRtlFix.ReplaceableAppendable)? = null

private class StyledRtlBuilder : SpannableStringBuilder(), PlayerSubtitleRtlFix.ReplaceableAppendable {
    override fun replaceRange(start: Int, end: Int, replacement: CharSequence) {
        replace(start, end, replacement)
    }
}

internal fun newStyledRtlBuilder(source: CharSequence): PlayerSubtitleRtlFix.ReplaceableAppendable? =
    if (source is Spanned) testBuilderFactory?.invoke() ?: StyledRtlBuilder() else null

// Media3 1.9.0+ adds a leading LRM on LTR locales. Recheck PlayerSubtitleRtlFixMediaVersionTest on upgrade.
@OptIn(UnstableApi::class)
internal fun PlayerSubtitleRtlFix.Session.fixCue(cue: Cue): Cue {
    val fixed = fixText(cue.text ?: return cue) ?: return cue
    return cue.buildUpon().setText(fixed).build()
}

@OptIn(UnstableApi::class)
internal fun PlayerSubtitleRtlFix.fixCueText(
    cue: Cue,
    profile: PlayerSubtitleRtlFix.Profile = PlayerSubtitleRtlFix.Profile(),
): Cue {
    val text = cue.text ?: return cue
    if (!containsStrongRtl(text)) return cue
    val fixed = fixText(text, profile) ?: return cue
    return cue.buildUpon().setText(fixed).build()
}

@OptIn(UnstableApi::class)
internal fun PlayerSubtitleRtlFix.fixTimedCues(cues: List<CuesWithTiming>): List<CuesWithTiming> {
    if (cues.isEmpty()) return cues
    val profile = analyzeLines(
        cues.asSequence()
            .flatMap { it.cues.asSequence() }
            .mapNotNull { it.text }
            .flatMap { splitLinesPreservingSpans(it).asSequence() }
    )

    var result: ArrayList<CuesWithTiming>? = null
    for (entryIndex in cues.indices) {
        val entry = cues[entryIndex]
        var fixedCues: ArrayList<Cue>? = null
        for (cueIndex in entry.cues.indices) {
            val original = entry.cues[cueIndex]
            val fixed = fixCueText(original, profile)
            if (fixed !== original) {
                val target = fixedCues ?: ArrayList(entry.cues).also { fixedCues = it }
                target[cueIndex] = fixed
            }
        }
        val fixedEntryCues = fixedCues ?: continue
        val target = result ?: ArrayList(cues).also { result = it }
        target[entryIndex] = CuesWithTiming(fixedEntryCues, entry.startTimeUs, entry.durationUs)
    }
    return result ?: cues
}
