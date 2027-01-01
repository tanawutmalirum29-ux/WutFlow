package com.wutflow.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

internal enum class Game(val id: String,val title: String,val packageName: String,val launchTitle: String) {
    HAYDAY("hayday","Hay Day • WF",HarvestAccess.GAME,"Hay Day"),
    POOL("pool","8 Ball Pool • WP","com.miniclip.eightballpool","8 Ball Pool"),
    GARDENSCAPES("gardenscapes","Gardenscapes • WG","com.playrix.gardenscapes","Gardenscapes"),
    BLOCK("wb","Block Blast! • WB","com.block.juggle","Block Blast!");

    companion object {
        fun selected(context: Context): Game {
            val id=context.getSharedPreferences("MainActivity",Context.MODE_PRIVATE).getString("game_id",null)
            return entries.find { it.id==id } ?: HAYDAY
        }
    }
}

internal object GameSession {
    // All WP reads, model changes, frame processing and teardown use this queue.
    // No task retains a WP model between sessions.
    val poolWorker=Executors.newSingleThreadExecutor()
    private val main=Handler(Looper.getMainLooper())
    @Volatile var switching=false
        private set

    fun select(context: Context,game: Game,ready: ()->Unit) {
        val app=context.applicationContext
        if (switching || Game.selected(app)==game) return
        switching=true
        FloatingOverlayService.stop(app)
        ScreenCaptureService.stopSession(app)
        app.getSharedPreferences("MainActivity",Context.MODE_PRIVATE).edit().putString("game_id",game.id).apply()
        val finish: ()->Unit = {
            main.post {
                switching=false
                if (game==Game.HAYDAY) VisionBrain.refresh(app)
                ready()
            }
        }
        // Drain owned work off the main thread before opening another runtime.
        when (game) {
            Game.POOL -> VisionBrain.unload(finish)
            Game.GARDENSCAPES, Game.BLOCK -> VisionBrain.unload { poolWorker.execute(finish) }
            Game.HAYDAY -> poolWorker.execute(finish)
        }
    }
}
