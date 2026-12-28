package com.wutflow.app

import android.content.Context
import android.os.SystemClock
import java.util.concurrent.Executors

internal data class VisionState(val release: VisionRelease, val personal: List<Personal>) {
    val index = VectorIndex(release.key, personal.map { it.sample } + release.global.samples,release.thresholds)
    // Empty layout previews can suggest a type. They must never authorize an action.
    val previews = VectorIndex(release.key,index.samples.filter { it.label.state == "preview" },release.thresholds)
    val live = VectorIndex(release.key,index.samples.filterNot { it.label.state == "preview" },release.thresholds)
}

/** One process-wide CPU interpreter. Serialized maintenance never runs on the UI or gesture thread. */
internal object VisionBrain {
    private val worker = Executors.newSingleThreadExecutor()
    private val lock = Any()
    @Volatile var state: VisionState? = null
        private set
    private var next = 0L

    fun refresh(context: Context) {
        val app = context.applicationContext
        worker.execute { runCatching { load(app) } }
    }

    fun <T> task(context: Context, work: (Context,VisionState)->T, done: (Result<T>)->Unit) {
        val app = context.applicationContext
        worker.execute { done(runCatching { work(app,state ?: load(app)) }) }
    }

    fun load(app: Context, rebuild: Boolean = false, version: String? = null,
             download: Boolean = false, remove: Boolean = false): VisionState {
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
                VisionState(active,store.list(active.key))
            }
            if (version != null || active.version != releases.current) releases.activate(active.version,remove)
            synchronized(lock) {
                state = snapshot
                if (old !== active) old?.close()
            }
            return snapshot
        } catch (e: Exception) {
            if (active !== old) active.close()
            throw e
        }
    }

    /** No preview embeddings in live scenes. Never infer a transient state from a class match. */
    fun matchLive(frame: HarvestFrame, box: CropRegion): Neighbors? = synchronized(lock) {
        val current = state ?: return null
        val index = current.live
        if (index.samples.isEmpty()) return null
        index.search(index.key,current.release.engine.extract(frame,box))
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
