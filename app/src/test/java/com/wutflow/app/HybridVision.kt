package com.wutflow.app

internal enum class ReferenceMode { MAP, LEARN, INSPECT, PLANT }
internal enum class Decision { CV_ONLY, MATCH, UNCERTAIN, CONFLICT, DEFER }

internal data class Verification(val decision: Decision,val checked: Int = 0,
                                 val expected: Place? = null,val observed: Place? = null) {
    val blocked get() = decision == Decision.CONFLICT || decision == Decision.UNCERTAIN
    fun report(thai: Boolean): String {
        fun tr(th: String,en: String) = if (thai) th else en
        fun name(p: Place?) = if (p == null) "?" else tr(p.th,p.en)
        return when (decision) {
            Decision.CV_ONLY -> tr("กริดและภาพ • ยังไม่มีตัวอย่างพอ","Grid + vision • no eligible examples")
            Decision.DEFER -> tr("รอตรวจประเภทวัตถุ","Waiting for classification")
            Decision.MATCH -> tr("AI ในเครื่อง • ตรง ","Local AI • matched ") + checked
            Decision.UNCERTAIN -> tr("AI ยังยืนยันไม่ได้ • ","AI uncertain • ") + name(expected)
            Decision.CONFLICT -> tr("AI พบ ","AI found ") + name(observed) + tr(" • คาดว่า "," • expected ") + name(expected)
        }
    }
}

/** Vision owns the camera and the gesture plan. This independent classifier can only veto a
 * proposed action. Never feed its predictions back into the user's training data. */
internal class HybridVision(val neural: LiteClassifier? = null,load: () -> List<Prototype> = { emptyList() }) {
    val extra by lazy(load)
    private var trained: FarmPlan? = null
    private var model = ObjectClassifier(emptyList())
    private var next = 0L
    private var lastPose: FarmPose? = null
    private var lastLabels = emptySet<String>()
    private var lastResult = Verification(Decision.CV_ONLY)
    private val single = FarmObject(Place.PLOT)

    fun verify(farm: FarmPlan, frame: HarvestFrame, reading: FarmReading, now: Long,
               mode: ReferenceMode, ripe: Set<Int>, empty: Set<Int>, mask: FrameMask?): Verification? {
        val pose = reading.pose ?: return null
        if (!reading.stable || !reading.calibrated || !reading.scaleSafe || reading.frozen || mode == ReferenceMode.LEARN)
            return null
        if (trained !== farm) {
            model = ObjectClassifier.train(farm,extra)
            trained = farm
            lastPose = null
            lastResult = Verification(Decision.CV_ONLY)
        }
        // Passive map frames contain grid lines. Run embeddings only on clean action frames.
        val vectorIndex = if (mode == ReferenceMode.MAP) null else VisionBrain.state?.live
        if (model.labels.size < 2 && neural?.labels.isNullOrEmpty() && vectorIndex?.labels.isNullOrEmpty())
            return Verification(Decision.CV_ONLY)
        val passive = mode == ReferenceMode.MAP
        val visible = reading.corrections.keys
        if (passive && (visible.isEmpty() || (pose == lastPose && visible == lastLabels)))
            return lastResult.takeIf { lastPose == pose }
        if (now < next) return if (passive) null else Verification(Decision.DEFER)
        var checked = 0
        var neuralUsed = false
        var vectorUsed = false
        fun compare(at: FarmCell,item: FarmObject,want: Place): Verification? {
            val local = model.labels.size >= 2 && model.labels.any { ObjectClassifier.compatible(want,it) }
            val network = !neuralUsed && neural?.labels?.any { ObjectClassifier.compatible(want,it.kind) } == true
            val embedding = !vectorUsed && vectorIndex?.labels?.any { ObjectClassifier.compatible(want,it.kind) } == true
            if (!local && !network && !embedding) return null
            val geometry = AnchorGeometry.from(farm,at,pose,frame.w,frame.h,item)
                ?: return if (passive) null else Verification(Decision.UNCERTAIN,checked,want)
            val box = if (network || embedding) geometry.subject else geometry.crop
            if (mask != null && box.x <= mask.right && box.x+box.width >= mask.left &&
                box.y <= mask.bottom && box.y+box.height >= mask.top)
                return if (passive) null else Verification(Decision.UNCERTAIN,checked,want)
            checked++
            if (embedding) {
                vectorUsed = true
                val found = VisionBrain.inspect(frame,geometry,item.label.ground)
                    ?: return Verification(Decision.DEFER)
                val prediction = found.best
                if (prediction != null && (!ObjectClassifier.compatible(want,prediction.kind) ||
                    (item.identity != null && item.label.id != prediction.id) ||
                    (item.label.state.isNotEmpty() && prediction.state.isNotEmpty() && item.label.state != prediction.state)))
                    return Verification(Decision.CONFLICT,checked,want,prediction.kind)
                if (prediction == null)
                    return Verification(Decision.UNCERTAIN,checked,want)
            }
            if (network) {
                neuralUsed = true
                val name = neural?.predict(frame,box,now)?.identity
                    ?: return Verification(Decision.UNCERTAIN,checked,want)
                if (!ObjectClassifier.compatible(want,name.kind) ||
                    (item.identity != null && item.label.category != "local" && !item.label.id.startsWith("custom.") &&
                        item.label.id != name.id)) return Verification(Decision.CONFLICT,checked,want,name.kind)
            }
            if (!local) return null
            val found = model.predict(ObjectFeatures.describe(frame,geometry.polygons))
                ?: return Verification(Decision.UNCERTAIN,checked,want)
            return if (ObjectClassifier.compatible(want,found)) null
                else Verification(Decision.CONFLICT,checked,want,found)
        }
        fun runChecks(): Verification {
            if (!passive) {
                for (i in ripe) compare(farm.cellForIndex(i),single,Place.RIPE)?.let { return it }
                for (i in empty) compare(farm.cellForIndex(i),single,Place.SOIL)?.let { return it }
            }
            for ((at,item) in farm.landmarks) {
                if (item.anchor?.key !in visible || checked >= 3) continue
                compare(at,item,item.kind)?.let { return it }
            }
            return if (checked == 0) Verification(Decision.CV_ONLY) else Verification(Decision.MATCH,checked)
        }
        val check = runChecks()
        if (checked > 0) next = now+500
        if (passive) {
            lastLabels = visible.toSet()
            lastPose = pose
            lastResult = check
        } else lastPose = null
        return check
    }
}
