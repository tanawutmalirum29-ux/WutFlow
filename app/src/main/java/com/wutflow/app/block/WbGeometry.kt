package com.wutflow.app.block

import kotlin.math.abs

/** Screen-normalized, never a board-cell coordinate. */
internal data class WbRect(val left:Double,val top:Double,val right:Double,val bottom:Double) {
    val valid get()=listOf(left,top,right,bottom).all{it.isFinite() && it in 0.0..1.0} && left<right && top<bottom
    val width get()=right-left
    val height get()=bottom-top
    fun contains(other:WbRect)=valid && other.valid && other.left>=left && other.top>=top && other.right<=right && other.bottom<=bottom
    fun overlaps(other:WbRect)=valid && other.valid && left<other.right && other.left<right && top<other.bottom && other.top<bottom
    fun within(relative:WbRect)=WbRect(left+relative.left*width,top+relative.top*height,left+relative.right*width,top+relative.bottom*height)
}
internal enum class WbRegion(val label:String) {
    BOARD("กระดาน 8×8"), TRAY("ถาดบล็อก"), SLOT_1("บล็อก 1"), SLOT_2("บล็อก 2"), SLOT_3("บล็อก 3"),
    SCORE("คะแนน"), HIGH_SCORE("คะแนนสูงสุด"), GAME_OVER("เกมจบ"), RESTART("เริ่มใหม่")
}
internal data class WbGeometry(val packageId:String,val screenWidth:Int,val screenHeight:Int,val rotation:Int,
                               val viewport:WbRect,val schemaVersion:Int=1) {
    val valid get()=schemaVersion==1 && packageAllowed(packageId) && screenWidth>0 && screenHeight>0 &&
        rotation in 0..3 && viewport.valid
    companion object {
        fun packageAllowed(id:String)=id.length in 3..200 && id.matches(Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+")) &&
            id !in setOf("com.wutflow.app","com.supercell.hayday","com.miniclip.eightballpool","com.playrix.gardenscapes") &&
            !id.startsWith("android.") && !id.startsWith("com.android.") && !id.startsWith("com.google.android.")
    }
}
internal data class WbCalibration(val geometry:WbGeometry,val layoutRevision:Int,val regions:Map<WbRegion,WbRect>,
                                  val schemaVersion:Int=1) {
    /** A saved layout is not a recognized board state. The optional HUD regions
     * may be unseen on a normal board. */
    /** Shape-only evidence may use an already measured board boundary, but
     * requires all tray/slot pixels clear. This never validates live board or input. */
    fun shapeIssue(bubble:WbRect?):String? =
        issue(null) ?: if(bubble!=null && regions.any{(kind,r)->kind!=WbRegion.BOARD && r.overlaps(bubble)}) "overlay_overlap" else null

    fun issue(bubble:WbRect?=null,requireCore:Boolean=true):String? {
        if(schemaVersion!=1 || !geometry.valid || layoutRevision<1)return "invalid_profile"
        if(regions.values.any{!geometry.viewport.contains(it)})return "outside_game"
        if(bubble!=null && regions.values.any{it.overlaps(bubble)})return "overlay_overlap"
        val board=regions[WbRegion.BOARD]
        val tray=regions[WbRegion.TRAY]
        if(board!=null){
            val w=board.width*geometry.screenWidth
            val h=board.height*geometry.screenHeight
            if(w<80 || h<80 || abs(w/h-1.0)>.15)return "board_not_square"
        }
        if(board!=null && tray!=null && board.overlaps(tray))return "board_tray_overlap"
        val slots=listOf(WbRegion.SLOT_1,WbRegion.SLOT_2,WbRegion.SLOT_3).mapNotNull{regions[it]}
        if(slots.isNotEmpty() && (tray==null || slots.any{!tray.contains(it)}))return "slot_outside_tray"
        if(slots.indices.any{i->slots.drop(i+1).any{slots[i].overlaps(it)}})return "slot_overlap"
        if(requireCore && (board==null || tray==null || slots.size!=3))return "core_regions_missing"
        return null
    }
}
