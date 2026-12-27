package com.wutflow.app

import android.graphics.BitmapFactory
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class Suggestion(val identity: Identity,val similarity: Int,val shapeMatches: Boolean = true)
internal data class Recognition(val options: List<Suggestion>,val selected: Identity?,val known: List<Identity>,
                                val candidates: List<Candidate> = emptyList(), val conflict: Boolean = false)

/** Does not acquire a screen, persist the live frame or provide a camera correction. */
internal class SmartSelection(private val files: File) {
    private val packs = VisionPacks(files)
    private val privateRoot = File(files,"farm.db-anchors")

    fun inspect(frame: HarvestFrame,reading: FarmReading,plan: FarmPlan,at: FarmCell,
                item: FarmObject,extra: List<Prototype>,neural: LiteClassifier?,now: Long): Recognition? {
        val pose = reading.pose ?: return null
        if (!reading.calibrated || reading.frozen || !reading.stable || !reading.scaleSafe || reading.confidence < 85) return null
        val g = AnchorGeometry.from(plan,at,pose,frame.w,frame.h,item.copy(kind=Place.MACHINE)) ?: return null
        val features = ObjectFeatures.describe(frame,g.polygons)
        val ai = ObjectClassifier.train(plan,extra).predict(features)
        val known = mutableListOf<Identity>()
        val results = mutableListOf<Suggestion>()
        // Shortlist by local descriptors before opening any image. Compare only clean photographs.
        val nearest = plan.places.values.mapNotNull { obj ->
            val examples = obj.anchor?.examples?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val distance = examples.minOf { v ->
                features.indices.sumOf { i ->
                    val delta = (v[i].toInt() and 255)-(features[i].toInt() and 255)
                    delta*delta
                }
            }
            obj to sqrt(distance.toDouble()/features.size)
        }.sortedBy { it.second }.take(12)
        val definitions = packs.local().filter { it.category != "ai" }.mapNotNull { pack ->
            runCatching { pack to packs.identity(pack) }.getOrNull()
        }
        val lookup = definitions.associate { it.first.id to it.second }
        known += lookup.values
        known += plan.places.values.mapNotNull { it.identity }
        VisionBrain.state?.let {
            known += it.index.labels.map { candidate -> candidate.copy(state="") }
            known += it.release.global.labels
        }
        for ((obj,error) in nearest) {
            if (error > 75.0) continue
            val first = File(privateRoot,requireNotNull(obj.anchor).key+"/1")
            val score = compare(File(first,"original.png"),frame,g.crop) ?: continue
            val upright = File(first,"object.png")
            val objectScore = if (obj.kind.plot || !upright.exists()) score else compare(upright,frame,g.subject) ?: score
            val label = lookup[obj.label.id]?.let { updated ->
                updated.copy(state=obj.label.state.takeIf { it in updated.states }.orEmpty())
            } ?: obj.label
            results += Suggestion(label,minOf(score,objectScore,(100-error*.66).roundToInt()),
                obj.columns == item.columns && obj.rows == item.rows && obj.shape == item.shape)
        }
        for ((pack,identity) in definitions) {
            val box = if (identity.kind.plot) g.crop else g.subject
            val identify = pack.files.filter { it.role == "identify" }
            val score = identify.mapNotNull { compare(packs.file(it),frame,box) }.maxOrNull() ?: continue
            val state = pack.files.filter { it.role == "state" && it.state in identity.states }
                .mapNotNull { ref -> compare(packs.file(ref),frame,box)?.let { ref.state to it } }
                .sortedByDescending { it.second }
            val detected = state.firstOrNull()?.takeIf { it.second >= 85 && it.second-(state.getOrNull(1)?.second ?: 0) >= 6 }
            val base = pack.files.filter { it.role == "locate" }
            val correctBase = base.isEmpty() || base.any { (compare(packs.file(it),frame,g.crop) ?: 0) >= 83 }
            results += Suggestion(identity.copy(state=detected?.first.orEmpty()),score,correctBase)
        }
        val board = reading.visible
        if (board != null && reading.boardMatched && (board.cx*frame.w).roundToInt() in g.crop.x..g.crop.x+g.crop.width &&
            (board.cy*frame.h).roundToInt() in g.subject.y..g.crop.y+g.crop.height) {
            results += Suggestion(lookup["building.board"] ?: Identity.local(Place.BOARD),90)
        }
        if (item.count == 1) {
            val q = pose.project(plan.field.cell(at.col,at.row))
            val area = HarvestArea.field(CalibrationGroup("one","one",q,rows=1,columns=1),"one",plan.aspect)
            val ripe = HarvestVision.inspect(frame,area)?.indices?.contains(0) == true
            val empty = 0 in PlantVision.inspect(frame,area).empty
            if (ripe != empty) {
                val wheat = lookup["crop.wheat"]
                val match = if (ripe && wheat != null && "ripe" in wheat.states) wheat.copy(state="ripe")
                    else Identity.local(if (ripe) Place.RIPE else Place.SOIL)
                results += Suggestion(match,85)
            }
        }
        val match = neural?.predict(frame,g.subject,now)
        if (match != null) results += match
        val decision = decide(results,ai,known.distinctBy { it.id })
        val vectors = VisionBrain.inspect(frame,g)
        if (vectors == null && VisionBrain.state?.index?.samples?.isNotEmpty() == true) return null
        // A visually similar reference cannot assert the current animal or crop state.
        val best = vectors?.best?.copy(state="")
        val conflict = (match != null && decision.selected?.id != match.identity.id) ||
            (best != null && ((ai != null && !ObjectClassifier.compatible(best.kind,ai)) ||
            results.any { it.similarity >= 85 && (!it.shapeMatches || !ObjectClassifier.compatible(it.identity.kind,best.kind) ||
                (it.identity.category != "local" && it.identity.id != best.id) ||
                (it.identity.state.isNotEmpty() && best.state.isNotEmpty() && it.identity.state != best.state)) }))
        val selected = when {
            conflict -> null
            vectors != null -> best
            else -> decision.selected
        }
        return decision.copy(selected=selected,candidates=vectors?.choices.orEmpty().map {
            it.copy(label=it.label.copy(state=""))
        },conflict=conflict)
    }
    companion object {
        fun decide(raw: List<Suggestion>,ai: Place?,known: List<Identity>): Recognition {
            val choices = raw.filter { it.similarity >= 48 }.sortedByDescending { it.similarity }
                .distinctBy { it.identity.id }.take(3)
            val winner = choices.firstOrNull()?.takeIf {
                it.similarity >= 85 && it.shapeMatches && it.similarity-(choices.getOrNull(1)?.similarity ?: 0) >= 7 &&
                    (ai == null || ObjectClassifier.compatible(it.identity.kind,ai))
            }
            return Recognition(choices,winner?.identity,known)
        }
        private fun compare(file: File,frame: HarvestFrame,crop: CropRegion): Int? {
            val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path,info)
            if (info.outWidth !in 8..2048 || info.outHeight !in 6..2048) return null
            if (abs(info.outWidth.toDouble()*crop.height/(info.outHeight*crop.width)-1) > .30) return null
            val thumb = BitmapFactory.decodeFile(file.path,BitmapFactory.Options().apply {
                inSampleSize = maxOf(1,maxOf(info.outWidth,info.outHeight)/64)
            }) ?: return null
            try {
                var count = 0
                var difference = 0
                for (j in 0..15) for (i in 0..15) {
                    val a = thumb.getPixel((2*i+1)*thumb.width/32,(2*j+1)*thumb.height/32)
                    if ((a ushr 24) < 220) continue
                    val x = crop.x+(2*i+1)*crop.width/32
                    val y = crop.y+(2*j+1)*crop.height/32
                    val b = frame.rgb[y*frame.w+x]
                    for (shift in 0..16 step 8) difference += abs((a shr shift and 255)-(b shr shift and 255))
                    count++
                }
                return if (count < 22) null else (100-difference/(3.0*count)*.62).roundToInt().coerceIn(0,100)
            } finally { thumb.recycle() }
        }
    }
}
