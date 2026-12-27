package com.wutflow.app

import android.content.Context
import java.io.File

internal fun Context.wheatPreferences() = getSharedPreferences("hayday_wheat_templates_v1", Context.MODE_PRIVATE)

// Picking a portable preset for one read never changes the active Debug assignments.
internal fun Context.imageProfiles(store: CaptureStore): List<QuickProfile.Inspect> {
    val file = store.lastCapture() ?: return emptyList()
    val info = store.templates().filter(store::hasSample).wheatInfo()
    val imported = runCatching { HayDayTransferPresets(this).load() }.getOrDefault(emptyList())
    val active = PortableHayDaySettings.snapshot(this)
    return buildList<QuickProfile.Inspect> {
        for (preset in imported) {
            if (preset.unresolvedTemplates.isEmpty() && HayDayWheatInspector.ready(preset.assignments, info)) {
                add(QuickProfile.Inspect(file.name, file.lastModified(), preset.assignments, preset.id, preset.source.name))
            }
        }
        if (none { it.sets == active } && HayDayWheatInspector.ready(active, info)) {
            add(QuickProfile.Inspect(file.name, file.lastModified(), active))
        }
    }
}

internal fun List<CaptureTemplate>.wheatInfo() = associate {
    it.id to WheatTemplateInfo(it.id, it.profile, it.threshold, it.roi)
}

/** Worker thread only. Keep the metadata, thresholds and pixels consistent across all slots. */
internal fun CaptureStore.inspectWheat(
    capture: File, sets: List<WheatTemplateSet>, catalog: List<CaptureTemplate>,
    progress: (Int) -> Unit = {}
): List<WheatPlotAnalysis> {
    val info = catalog.wheatInfo()
    val byId = catalog.associateBy { it.id }
    val overlaps = HayDayWheatInspector.overlappingSlots(sets, info)
    val frame = runCatching { analysisFrame(capture) }.getOrNull()
    return sets.mapIndexed { index, set ->
        if (Thread.currentThread().isInterrupted) return emptyList()
        val error = HayDayWheatInspector.validate(set, info)
        val result = when {
            frame == null -> HayDayWheatInspector.unknown(WheatUnknownReason.NO_IMAGE)
            error != null -> HayDayWheatInspector.unknown(error)
            index in overlaps -> HayDayWheatInspector.unknown(WheatUnknownReason.OVERLAPPING_PLOTS)
            else -> {
                val evidence = HayDayWheatInspector.knownStates.mapNotNull { state ->
                    val template = byId[set.idFor(state)] ?: return@mapNotNull null
                    val match = runCatching { matchFrame(template, frame) }.getOrNull() ?: return@mapNotNull null
                    WheatEvidence(state, match.score, template.threshold, match.found)
                }
                HayDayWheatInspector.classify(evidence)
            }
        }
        progress(index + 1)
        result
    }
}
