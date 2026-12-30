package com.wutflow.app.gardens
import kotlin.math.roundToInt

internal data class WgPixel(val x:Int,val y:Int)
internal data class WgRect(val left:Int,val top:Int,val right:Int,val bottom:Int){
    fun intersects(other:WgRect)=left<other.right && other.left<right && top<other.bottom && other.top<bottom
}
/** Independent last-mile safety gate: no speculative control coordinates or external payment. */
internal object WgDispatchPolicy {
    fun points(o:WgObservation,a:WgAction,w:Int,h:Int,bubble:WgRect?,requireBounds:Boolean=false):List<WgPixel>? {
        if(o.packageName!=WgEngine.PACKAGE||!o.stable||!o.confidence.isFinite()||o.confidence<WgEngine.MIN_CONFIDENCE||
            o.currency==WgCurrency.REAL_MONEY||o.scene in setOf(WgScene.PAYMENT,WgScene.DEFEAT,WgScene.UNKNOWN,WgScene.PAUSED,WgScene.LOADING))return null
        val control=a.control
        val controls=when(o.scene){
            WgScene.HOME -> setOf(WgControl.START)
            WgScene.LEVEL_PREP -> setOf(WgControl.BOOSTER_1,WgControl.BOOSTER_2,WgControl.BOOSTER_3,WgControl.PLAY)
            WgScene.BOARD -> setOf(WgControl.DART)
            WgScene.OUT_OF_MOVES -> setOf(WgControl.BUY_MOVES)
            WgScene.OUT_OF_DARTS -> setOf(WgControl.BUY_DARTS)
            WgScene.COIN_CONFIRM,WgScene.BOOSTER_OFFER -> setOf(WgControl.CONFIRM_COINS)
            WgScene.VICTORY -> setOf(WgControl.CONTINUE)
            WgScene.REWARD -> setOf(WgControl.CLAIM,WgControl.NEXT,WgControl.CONTINUE)
            else -> emptySet()
        }
        if(control!=null && control !in controls)return null
        if(o.scene==WgScene.BOOSTER_OFFER && (o.offerBooster==null || o.offerBooster !in 1..3))return null
        if(control==WgControl.PLAY && o.selectedBoosters!=setOf(1,2,3))return null
        if(control in setOf(WgControl.BUY_MOVES,WgControl.BUY_DARTS,WgControl.CONFIRM_COINS)){
            if(o.currency!=WgCurrency.COINS||o.price==null||o.price<=0||o.coins==null||o.coins<o.price)return null
        }
        val booster=listOf(WgControl.BOOSTER_1,WgControl.BOOSTER_2,WgControl.BOOSTER_3).indexOf(control)+1
        if(booster>0){
            if(booster in o.selectedBoosters)return null
            val quoted=o.boosterPrices[booster]
            if(quoted==null){
                if(o.scene!=WgScene.LEVEL_PREP || booster !in o.boosterNeedsOffer)return null
            }else{
                if(booster in o.boosterNeedsOffer || quoted<0 || quoted==0 && (o.price?:0)>0)return null
                if(quoted>0 && (o.currency!=WgCurrency.COINS||o.coins==null||o.coins<quoted))return null
            }
        }
        val raw=when(a){is WgAction.Tap->listOf(a.point);is WgAction.Swipe->listOf(a.from,a.to)}
        if(raw.any{!it.valid()}||w<=0||h<=0)return null
        if(control!=null && (a !is WgAction.Tap || o.controls[control]!=a.point || requireBounds && o.controlBounds[control]?.contains(a.point)!=true))return null
        if(control==null){
            if(o.scene!=WgScene.BOARD)return null
            val cells=o.board.filter{it.point.valid()&&it.confidence.isFinite()&&it.confidence>=WgEngine.MIN_CONFIDENCE&&it.row>=0&&it.col>=0}
            if(cells.map{it.row to it.col}.distinct().size!=cells.size)return null
            val chosen=raw.map{point->cells.singleOrNull{it.point==point}?:return null}
            if(requireBounds && chosen.any { it.bounds?.contains(it.point)!=true })return null
            when(a){
                is WgAction.Tap -> {
                    val cell=chosen.single()
                    val known=cell.targetIds.any{(o.targets[it]?:0)>0}
                    val generic=WgDartPlanner.isGenericObstacle(cell) && o.targets.values.any{it>0} &&
                        cells.none{c->c.targetIds.any{(o.targets[it]?:0)>0}}
                    if(!o.dartArmed||(o.darts?:0)<=0||(!known&&!generic))return null
                }
                is WgAction.Swipe -> {
                    if(o.dartArmed||(o.moves?:0)<=0)return null
                    val pair=WgFallbackPlanner.choose(cells,o.targets)?:return null
                    if(chosen!=listOf(pair.first,pair.second))return null
                }
            }
        }
        val points=raw.map{WgPixel((it.x*(w-1)).roundToInt(),(it.y*(h-1)).roundToInt())}
        if(bubble==null)return null
        // Conservative segment bounding rectangle also blocks swipes crossing WG.
        val path=WgRect(points.minOf{it.x}-8,points.minOf{it.y}-8,points.maxOf{it.x}+9,points.maxOf{it.y}+9)
        if(bubble.intersects(path))return null
        return points
    }
}
