package com.wutflow.app

import android.content.Context
import android.os.SystemClock
import java.util.concurrent.Executors

internal data class VisionState(val release: VisionRelease, val personal: List<Personal>,
                               val bundledReview: List<VectorSample> = emptyList()) {
    // Review evidence for a bounded picker/bed region. Keep all signed negatives
    // (including inventory) in the ranking. Never include personal or imported samples.
    val plantingReview by lazy { VectorIndex(release.key, release.reviewed.orEmpty(), release.thresholds, reuseScores = true) }
    val index = VectorIndex(release.key, personal.filterNot { it.reviewedPhoto }.map { it.sample } + release.global.samples,release.thresholds)
    // APK-bundled training is supplemental evidence for read-only review only.
    // It must not authorize automatic farm actions or change personal memory.
    // Suppress obsolete heuristic mixed-plot suggestions without deleting
    // any user's confirmed local records or altering old signed snapshots.
    private fun legacyMixed(label:Identity)=label.category=="review" &&
        (label.th in setOf("แปลงผสม","ข้าวสาลีสุกบางส่วน","สุกบางส่วน") ||
            label.en in setOf("Mixed plot","Partly ripe wheat"))
    val reviewIndex = VectorIndex(release.key,(index.samples + personal.filter { it.reviewedPhoto }.map { it.sample } + bundledReview)
        .filterNot { legacyMixed(it.label) },release.thresholds)
    // Seed-picker examples are a separate read-only context, not farm
    // landmarks or action-authorizing samples. Explicit crop review can see them.
    val reviewLive = VectorIndex(release.key,reviewIndex.samples.filterNot { it.label.state == "preview" || it.label.category in setOf("picker","inventory") },release.thresholds, reuseScores = true)
    val reviewUnmapped by lazy {
        val samples = reviewLive.samples.filterNot { it.label.id == "crop.field_planted" }
        if (samples.size == reviewLive.samples.size) reviewLive
        else VectorIndex(release.key, samples, release.thresholds, reuseScores = true)
    }
    val explicitReview = VectorIndex(release.key,reviewIndex.samples.filterNot { it.label.state == "preview" },release.thresholds)
    // Empty layout previews can suggest a type. They must never authorize an action.
    val previews = VectorIndex(release.key,index.samples.filter { it.label.state == "preview" },release.thresholds)
    val live = VectorIndex(release.key,index.samples.filterNot { it.label.state == "preview" },release.thresholds)
}

/** One active release with independent read-only inference workers. Serialized maintenance never runs on the UI or gesture thread. */
internal object VisionBrain {
    private val worker = Executors.newSingleThreadExecutor()
    private val lock = Any()
    @Volatile var state: VisionState? = null
        private set
    private var next = 0L

    fun unload(done: ()->Unit) {
        worker.execute {
            try {
                synchronized(lock) {
                    val release=state?.release
                    state=null
                    next=0L
                    release?.close()
                }
            } finally { done() }
        }
    }

    private fun selected(app: Context) = !GameSession.switching && Game.selected(app)==Game.HAYDAY

    fun refresh(context: Context) {
        val app = context.applicationContext
        worker.execute { if (selected(app)) runCatching { load(app) } }
    }

    fun <T> task(context: Context, work: (Context,VisionState)->T, done: (Result<T>)->Unit) {
        val app = context.applicationContext
        worker.execute { done(runCatching { check(selected(app)); work(app,state ?: load(app)) }) }
    }

    fun load(app: Context, rebuild: Boolean = false, version: String? = null,
             download: Boolean = false, remove: Boolean = false): VisionState {
        check(selected(app))
        val releases = VisionReleases(app)
        val old = state?.release
        val target = version ?: old?.version ?: releases.current
        if (download) require(VisionReleases.newer(target,releases.current))
        val active = if (old?.version == target) old else try {
            releases.open(target,download)
        } catch (e: Exception) {
            if (version != null || target == releases.original) throw e
            releases.open(releases.original)
        }
        try {
            val snapshot = FarmStore(app).use {
                val store = VisionStore(it)
                store.index(active,rebuild)
                VisionState(active,store.list(active.key),active.reviewed ?: BundledBakeryKnowledge.load(app,active.key))
            }
            if (version != null || active.version != releases.current) releases.activate(active.version,remove)
            // Warm independent read-only workers off the UI thread before making the new release visible.
            // If they cannot be allocated, the primary interpreter remains available.
            if(old !== active)active.screenPool
            synchronized(lock) {
                check(selected(app))
                state = snapshot
                if (old !== active) old?.close()
            }
            runCatching{ReviewSyncScheduler.request(app,snapshot,forceCheck=true)}
            return snapshot
        } catch (e: Exception) {
            if (active !== old) active.close()
            throw e
        }
    }

    /** A label alone has no input authority. The visit also checks the same
     * measured plot, tile evidence and actual selected tool on fresh frames. */
    fun plantingHints(frame: HarvestFrame, boxes: List<ScanBox>): List<Pair<ScanBox, Candidate>> = synchronized(lock) {
        val active = state ?: return emptyList()
        val index = active.plantingReview
        if (index.samples.isEmpty()) return emptyList()
        // Candidate batches are ordered by icon before alternative scale.
        // Use the same parallel, signed negative-aware review as screen scan.
        // Do not silently starve the later icons behind a fixed 24-crop cutoff.
        val pool=active.release.screenPool
        val valid=boxes.distinct().filter{it.fits(frame.w,frame.h)}
        buildList {
            for(wave in valid.chunked(pool.parallelism)){
                addAll(pool.classify(frame,wave){box,vector->
                    val result=index.search(index.key,vector)
                    val candidate=result.choices.firstOrNull()
                    if(candidate!=null && candidate.label==result.best && candidate.cosine>=.90 &&
                        candidate.cosine-(result.choices.getOrNull(1)?.cosine?:1.0)>=.07)
                        box to candidate else null
                }.filterNotNull())
            }
        }
    }

    fun proposalBoxes(frame:HarvestFrame):List<ScanBox> {
        val weights=state?.release?.proposals ?: ScreenProposalModel.baseline
        return ScreenProposalModel.propose(frame,weights)
    }
    fun activeVersion()=state?.release?.version
    fun farmTemplate()=state?.release?.layout ?: FarmLayoutTemplate.starter
    fun layoutBoxes(matches:List<ScanMatch>,width:Int,height:Int)=
        StandardFarmLayout.proposals(farmTemplate(),matches,width,height)

    /** Bounded read-only screen crops. No preview samples, no action.
     * Share the serialized interpreter so updates cannot close it mid-scan. */
    fun screenScan(frame: HarvestFrame,boxes: List<ScanBox>): ScanBatch = synchronized(lock) {
        val current=state ?: return ScanBatch(0,emptyList())
        val index=current.reviewLive
        if(index.samples.isEmpty()) return ScanBatch(boxes.size,emptyList())
        val deadline=SystemClock.elapsedRealtime()+320
        val pool=current.release.screenPool
        val matches=mutableListOf<ScanMatch>()
        var checked=0
        // Commit only complete ordered waves. A newer screen will always be sampled
        // before rechecking carried candidates; parallelism never bypasses evidence.
        while(checked<boxes.size && (checked==0 || SystemClock.elapsedRealtime()<deadline)) {
            val wave=boxes.subList(checked,minOf(boxes.size,checked+pool.parallelism))
            val results=pool.classify(frame,wave) { box,vector ->
                val search=if(box.hint==ScanHint.LAYOUT && box.strongLayout && box.expectedId=="crop.*")index else current.reviewUnmapped
                val initial=search.search(search.key,vector)
                val result=if(box.hint==ScanHint.PRODUCT && initial.choices.size>=2 &&
                    initial.choices.take(2).all { it.label.id.endsWith("_muffin") }) {
                    val pixels=IntArray(box.w*box.h) { i -> frame.rgb[(box.y+i/box.w)*frame.w+box.x+i%box.w] }
                    MuffinColorReview.review(HarvestFrame(box.w,box.h,pixels),initial,index.labels.map { it.id }.toSet(),index.thresholds).neighbors
                } else initial
                val soil=box.hint==ScanHint.LAYOUT && box.expectedId=="crop.*" && box.strongLayout &&
                    PlantVision.isVisibleBed(frame,OverlayPoint(box.x+box.w/2,box.y+box.h/2),box.w,box.h)
                val verified=ScanEvidencePolicy.verify(box,result,index.thresholds,soil)
                when {
                    verified==null -> null
                    verified.label.id==BakeryEvidence.ID && !BakeryEvidence.visible(frame,box) -> null
                    verified.label.id==OrderBoardEvidence.ID && !OrderBoardEvidence.visible(frame,box) -> null
                    else -> ScanMatch(box,verified.label,verified.cosine,vector)
                }
            }
            matches+=results.filterNotNull()
            checked+=wave.size
        }
        ScanBatch(checked,matches)
    }

    /** Diagnostic crop classification with the same signed read-only index.
     * Expose the rejected top label as a guess in the audit, never an action
     * or newly learned example. No extra inference on the production path. */
    fun auditScan(frame:HarvestFrame,boxes:List<ScanBox>):List<LayoutAudit.Prediction> = synchronized(lock) {
        val current=state ?: return emptyList()
        val index=current.reviewUnmapped
        if(index.samples.isEmpty())return emptyList()
        val pool=current.release.screenPool
        val results=mutableListOf<LayoutAudit.Prediction>()
        for(wave in boxes.chunked(pool.parallelism)){
            results+=pool.classify(frame,wave){box,vector->
                val search=index
                val ranking=search.search(search.key,vector)
                val top=ranking.choices.firstOrNull()
                val verified=ScanEvidencePolicy.verify(box,ranking,current.reviewLive.thresholds)
                    ?.takeUnless{it.label.id==BakeryEvidence.ID && !BakeryEvidence.visible(frame,box)}
                    ?.takeUnless{it.label.id==OrderBoardEvidence.ID && !OrderBoardEvidence.visible(frame,box)}
                LayoutAudit.Prediction(box,top?.label?.id,top?.cosine,verified?.label?.id,verified?.cosine)
            }.filterNotNull()
        }
        results
    }

    /** Only a deliberate selection can consult empty-pen layout previews. */
    fun inspect(frame: HarvestFrame, geometry: AnchorGeometry, ground: Boolean? = null): Neighbors? =
        synchronized(lock) {
            val current = state ?: return null
            val index = current.live
            val preview = ground == null && current.previews.samples.isNotEmpty()
            if (index.samples.isEmpty() && !preview) return null
            val now = SystemClock.elapsedRealtime()
            if (now < next) return null
            next = now+500
            val engine = current.release.engine
            val matches = mutableListOf<Candidate>()
            for (base in index.labels.map { it.ground }.distinct()) {
                if (ground != null && ground != base) continue
                val vector = engine.extract(frame,if (base) geometry.crop else geometry.subject)
                matches += index.search(index.key,vector,base).choices
            }
            if (preview) {
                val vector = engine.extract(frame,geometry.penPreview())
                matches += current.previews.search(index.key,vector).choices
            }
            VectorIndex.rank(matches,index.thresholds)
        }
}
