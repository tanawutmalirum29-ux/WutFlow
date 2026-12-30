package com.wutflow.app.gardens

import kotlin.math.*

/** Raw captured frame; coordinates emitted by the recognizer refer to this complete frame. */
data class WgFrame(val width: Int, val height: Int, val argb: IntArray,
                   val packageName: String = "", val frameId: Long = 0L)

/**
 * Local, bounded colour-component detector. It never guesses a gesture for an unsupported
 * screen. Prices, counts and targets are published only if their glyphs can be read.
 * This is not a generic OCR model: unrecognized UI themes/layouts must stop the planner.
 */
class WgVision {
    private var prior: WgObservation? = null
    private var repeats = 0
    private var boardReference: Pair<WgObservation,Pixels>? = null
    @Synchronized fun reset() { prior=null; repeats=0; boardReference=null }
    fun observe(width: Int, height: Int, argb: IntArray, packageName: String = "", frameId: Long = 0L) =
        observe(WgFrame(width, height, argb, packageName, frameId))
    @Synchronized fun observe(frame: WgFrame): WgObservation {
        var current = recognize(frame)
        if(current.dartArmed) {
            val reference=boardReference
            if(reference!=null && reference.first.packageName==frame.packageName && frame.frameId>reference.first.frameId && prior?.scene==WgScene.BOARD && frame.width>=120 && frame.height>=120){
                val pixels=Pixels(frame); val old=reference.second; val cells=reference.first.board.mapNotNull{cell->pixels.relocate(old,cell)}
                if(cells.size==reference.first.board.size && cells.size>=4 && reference.first.targets.isNotEmpty() && reference.first.darts!=null) current=current.copy(board=cells,targets=reference.first.targets,darts=reference.first.darts,moves=reference.first.moves) else boardReference=null
            }
        } else if(current.scene!=WgScene.BOARD || (boardReference!=null && current.board.map{it.label}!=boardReference?.first?.board?.map{it.label})) boardReference=null
        val previous = prior
        val same = previous != null && current.frameId > previous.frameId &&
            previous.packageName == current.packageName && current.scene == previous.scene &&
            current.scene != WgScene.UNKNOWN && current.confidence >= .8 &&
            current.controls.keys == previous.controls.keys &&
            current.controls.all { (k,p) -> previous.controls[k]?.let { hypot(it.x-p.x,it.y-p.y)<.015 } == true } &&
            current.selectedBoosters == previous.selectedBoosters && current.targets == previous.targets &&
            current.moves == previous.moves && current.darts == previous.darts && current.level==previous.level &&
            current.coins == previous.coins && current.price == previous.price &&
            current.dartArmed == previous.dartArmed && current.currency == previous.currency &&
            current.boosterPrices == previous.boosterPrices &&
            current.boosterNeedsOffer == previous.boosterNeedsOffer && current.offerBooster==previous.offerBooster &&
            current.controlBounds.keys==previous.controlBounds.keys &&
            current.controlBounds.all{(k,v)->previous.controlBounds[k]?.let{b->abs(v.left-b.left)<.01 && abs(v.right-b.right)<.01 && abs(v.top-b.top)<.01 && abs(v.bottom-b.bottom)<.01}==true} &&
            current.board.size==previous.board.size && current.board.zip(previous.board).all{(a,b)->a.row==b.row && a.col==b.col && a.label==b.label && a.targetIds==b.targetIds && a.obstacleLayers==b.obstacleLayers && a.bounds?.let{v->b.bounds?.let{q->abs(v.left-q.left)<.01 && abs(v.right-q.right)<.01 && abs(v.top-q.top)<.01 && abs(v.bottom-q.bottom)<.01}}==true && abs(a.confidence-b.confidence)<.06 && hypot(a.point.x-b.point.x,a.point.y-b.point.y)<.012}
        repeats = if (same) repeats+1 else 1
        prior = current
        val stable=current.copy(stable = repeats >= 2 && current.scene != WgScene.UNKNOWN)
        if(stable.stable && stable.scene==WgScene.BOARD && !stable.dartArmed && stable.board.size>=4 && stable.targets.isNotEmpty() && stable.darts!=null)boardReference=stable to Pixels(frame).compact()
        return stable
    }
    /** Isolated artwork fixture classifier; gameplay uses localized grid patches instead. */
    internal fun classifyFishCrop(frame:WgFrame):String? {
        if(frame.width<32 || frame.height<32 || frame.width.toLong()*frame.height!=frame.argb.size.toLong())return null
        val p=Pixels(frame)
        val image=Box(0,0,p.w-1,p.h-1,0)
        val ranked=fishStages.map{it.label to p.patchScore(image,it.crop)}.sortedBy{it.second}
        return ranked.first().first.takeIf{ranked.first().second<.11 && ranked[1].second-ranked.first().second>.035}
    }
    private data class Box(val x:Int,val y:Int,val r:Int,val b:Int,val n:Int) {
        val w get()=r-x+1; val h get()=b-y+1; val cx get()=(x+r)/2.0; val cy get()=(y+b)/2.0
        fun inside(o:Box)=x>=o.x && r<=o.r && y>=o.y && b<=o.b
    }
    private class Pixels(val f: WgFrame) {
        val w=min(480,f.width); val h=max(1,(f.height.toDouble()*w/f.width).roundToInt())
        val data=IntArray(w*h) { i -> f.argb[(i/w*f.height/h)*f.width+(i%w*f.width/w)] }
        fun compact()=Pixels(WgFrame(w,h,data,f.packageName,f.frameId))
        fun p(x:Double,y:Double)=WgPoint((x+.5)/w,(y+.5)/h)
        fun p(b:Box)=p(b.cx,b.cy)
        fun bounds(b:Box)=WgBounds(b.x.toDouble()/w,b.y.toDouble()/h,(b.r+1.0)/w,(b.b+1.0)/h)
        private val templateCache=HashMap<String,IntArray>()
        fun patchScore(box:Box, hex:String, cols:Int=16,rows:Int=8,ring:Boolean=false):Double {
            val template=templateCache.getOrPut(hex){IntArray(hex.length/2){i->hex.substring(i*2,i*2+2).toInt(16)}}
            if(box.x<0 || box.y<0 || box.r>=w || box.b>=h) return 1.0
            var score=0.0;var samples=0
            for (j in 0 until rows) for (i in 0 until cols) {
                if(ring && i in 4..11 && j in 1..6)continue
                samples++
                val rgb=rgb((box.x+(i+.5)*box.w/cols).toInt(),(box.y+(j+.5)*box.h/rows).toInt())
                val k=(j*cols+i)*3
                for(channel in 0..2) { val a=(rgb shr (16-channel*8)) and 255; val b=template[k+channel]; score+=abs(a-b) }
            }
            return score/(samples*3*255)
        }
        fun locate(hex:String, roi:Box, ww:Int,hh:Int,ring:Boolean=false):Pair<Box,Double>? {
            if(ww<4 || hh<4) return null
            var best:Pair<Box,Double>?=null
            for (y in roi.y.coerceAtLeast(0)..min(roi.b-hh+1,h-hh)) for(x in roi.x.coerceAtLeast(0)..min(roi.r-ww+1,w-ww)) {
                val box=Box(x,y,x+ww-1,y+hh-1,0);val score=patchScore(box,hex,ring=ring)
                if(best==null || score<best.second)best=box to score
            }
            return best
        }
        fun digits(box:Box, glyphs:List<Pair<Int,String>> = digitTemplates, ignoreTiny:Boolean=false):Int? {
            val x0=(box.x.toLong()*f.width/w).toInt().coerceIn(0,f.width-1)
            val x1=((box.r+1L)*f.width/w).toInt().coerceIn(x0+1,f.width)
            val y0=(box.y.toLong()*f.height/h).toInt().coerceIn(0,f.height-1)
            val y1=((box.b+1L)*f.height/h).toInt().coerceIn(y0+1,f.height)
            fun white(x:Int,y:Int):Boolean { val c=f.argb[y*f.width+x];val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255;return r>215 && g>215 && b>190 && r-g<27 }
            val runs=ArrayList<IntRange>(); var start=-1
            for(x in x0..x1) {
                val hit=x<x1 && (y0 until y1).any { y -> white(x,y) }
                if(hit && start<0)start=x
                if(!hit && start>=0){runs+=start until x;start=-1}
            }
            if(runs.size !in 1..8)return null
            val out=StringBuilder()
            for(run in runs){
                val ys=(y0 until y1).filter { y -> run.any { x -> white(x,y) } }
                if(ys.isEmpty() || run.count()<2 || ys.last()-ys.first()<4){if(ignoreTiny)continue else return null}
                val height=ys.last()-ys.first()+1
                if(height<(y1-y0)*(if(ignoreTiny).35 else .20) || height>(y1-y0)*.98 || run.count()>height*1.2)return null
                val mask=buildString { for(j in 0 until 12)for(i in 0 until 8) append(if(white(run.first+((i+.5)*run.count()/8).toInt(),ys.first()+((j+.5)*height/12).toInt()))'1' else '0') }
                val scores=glyphs.groupBy{it.first}.mapValues{(_,variants)->variants.minOf{(_,v)->v.indices.count{v[it]!=mask[it]}}}.toList().sortedBy{it.second}
                if(scores.first().second>24 || scores[1].second-scores.first().second<3)return null
                out.append(scores.first().first)
            }
            return out.toString().toIntOrNull()
        }
        fun relocate(old:Pixels,cell:WgCell):WgCell? {
            if(old.w!=w || old.h!=h)return null
            val x=(cell.point.x*w).toInt();val y=(cell.point.y*h).toInt(); var best=Double.MAX_VALUE;var dx0=0;var dy0=0
            for(dy in -3..3)for(dx in -3..3){var err=0
                for(j in -5..5)for(i in -5..5){val a=old.rgb(x+i,y+j);val b=rgb(x+i+dx,y+j+dy);for(k in 0..2)err+=abs((a shr (k*8) and 255)-(b shr (k*8) and 255))}
                val score=err/(121.0*3*255);if(score<best){best=score;dx0=dx;dy0=dy}
            }
            return if(best<.035)cell.copy(point=p((x+dx0).toDouble(),(y+dy0).toDouble()),bounds=bounds(Box(x+dx0-5,y+dy0-5,x+dx0+5,y+dy0+5,0))) else null
        }
        fun rgb(x:Int,y:Int)=data[y.coerceIn(0,h-1)*w+x.coerceIn(0,w-1)]
        fun components(predicate:(Int)->Boolean):List<Box> {
            val seen=BooleanArray(data.size); val queue=IntArray(data.size); val out=ArrayList<Box>()
            for (i in data.indices) {
                if (seen[i] || !predicate(data[i])) continue
                var tail=1;var head=0;queue[0]=i;seen[i]=true
                var x0=w;var x1=0;var y0=h;var y1=0
                while(head<tail) {
                    val at=queue[head++];val x=at%w;val y=at/w
                    x0=min(x0,x);x1=max(x1,x);y0=min(y0,y);y1=max(y1,y)
                    fun add(j:Int) { if (!seen[j] && predicate(data[j])) { seen[j]=true;queue[tail++]=j } }
                    if(x>0)add(at-1);if(x<w-1)add(at+1);if(y>0)add(at-w);if(y<h-1)add(at+w)
                }
                if(tail>=max(5,w*h/30000)) out+=Box(x0,y0,x1,y1,tail)
            }
            return out.sortedByDescending { it.n }
        }
    }
    private fun red(c:Int):Boolean { val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255;return r>125 && r>g*1.55 && r>b*1.45 && g<140 }
    private fun blue(c:Int):Boolean { val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255;return b>130 && b>r*1.55 && g>60 && b>g*1.15 }
    private fun green(c:Int):Boolean { val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255;return g>135 && g>r*1.17 && g>b*1.55 }
    private fun cream(c:Int):Boolean { val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255;return r>185 && g>160 && r>=g*.95 && r>b*1.1 && g>b*1.06 }
    private fun teal(c:Int):Boolean { val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255;return g>85 && b>75 && g>r*1.22 && b>r*1.2 && g>=b*.83 }
    private fun gold(c:Int):Boolean { val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255;return r>195 && g>110 && g<r*.93 && b<g*.66 }

    private fun readOfferBalance(p:Pixels,golds:List<Box>,modalLeft:Int):Int? {
        // The offer HUD has a gold coin icon on an orange capsule at top-left.
        // Localize its full sprite rather than treating arbitrary top-left text
        // as a balance. The WG overlay intentionally causes a no-read.
        val roi=Box(0,0,(p.w*.075).toInt(),(p.h*.14).toInt(),0)
        val sizes=(p.h*.065).roundToInt()..(p.h*.10).roundToInt()
        val match=sizes.mapNotNull{side->p.locate(offerHudCoin,roi,side,side)}.minByOrNull{it.second}
        val coin=match?.takeIf{it.second<.12}?.first
            ?:golds.singleOrNull{it.x<p.w*.04 && it.y<p.h*.04 && it.w in sizes && it.h in sizes && p.patchScore(it,coinPatch)<.16}
            ?:return null
        val size=max(coin.w,coin.h)
        val start=coin.r+1
        val top=max(0,coin.y+size/8);val bottom=min(p.h-1,coin.b-size/8)
        fun orange(c:Int):Boolean{
            val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255
            return r>135 && g in 55..185 && r>g*1.12 && g>b*1.15
        }
        val limit=min(modalLeft-2,coin.r+size*3)
        var gap=0;var right=start-1
        for(x in start..limit){
            if((top..bottom).count{y->orange(p.rgb(x,y))}*100>=(bottom-top+1)*24){
                gap=0;right=x
            }else if(++gap>max(3,size/6))break
        }
        if(right-start<size || bottom-top<5)return null
        val box=Box(start,top,right,bottom,0)
        var orangePixels=0;var total=0
        for(y in box.y..box.b)for(x in box.x..box.r){if(orange(p.rgb(x,y)))orangePixels++;total++}
        if(orangePixels*100<total*27)return null
        // Require background from both ends, not an exposed fragment of a
        // counter hidden beneath a bubble. A near-black vertical gap vetoes.
        if((0..2).any{d->(top..bottom).count{y->orange(p.rgb(start+d,y))}*100<(bottom-top+1)*12})return null
        return p.digits(box)?.takeIf{it>=0}
    }
    private fun recognize(f:WgFrame):WgObservation {
        fun result(s:WgScene=WgScene.UNKNOWN,c:Double=0.0, controls:Map<WgControl,WgPoint> = emptyMap(),
                   board:List<WgCell> = emptyList(), armed:Boolean=false, boxes:Map<WgControl,Box> = emptyMap(), pixels:Pixels?=null, price:Int?=null, coins:Int?=null, currency:WgCurrency=WgCurrency.UNKNOWN, boosters:Map<Int,Int> = emptyMap(), moves:Int?=null, darts:Int?=null, targets:Map<String,Int> = emptyMap(), selected:Set<Int> = emptySet(), level:Int?=null, needsOffer:Set<Int> = emptySet(), offerBooster:Int?=null) =
            WgObservation(f.frameId,f.packageName,s,c,controls,selectedBoosters=selected,board=board,dartArmed=armed, price=price,coins=coins,currency=currency,boosterPrices=boosters,level=level,moves=moves,darts=darts,targets=targets,controlBounds=if(pixels!=null)boxes.mapValues{pixels.bounds(it.value)} else emptyMap(),boosterNeedsOffer=needsOffer,offerBooster=offerBooster)
        if(f.width<120 || f.height<120 || f.width.toLong()*f.height!=f.argb.size.toLong()) return result()
        if(f.packageName.startsWith("com.android.vending") || f.packageName.startsWith("com.google.android.gms")) return result(WgScene.PAYMENT,.99)
        val p=Pixels(f)
        val reds=p.components(::red);val greens=p.components(::green);val blues=p.components(::blue)
        val creams=p.components(::cream);val teals=p.components(::teal)
        val whites=p.components{c->(c shr 16 and 255)>215 && (c shr 8 and 255)>215 && (c and 255)>190}
        val golds=p.components(::gold)
        // Orange move-exhaustion popup is a different skin from red booster popups.
        // Require button fingerprint, nearby localized title, and a visually verified gold coin.
        for(button in greens.filter{it.w>p.w*.20 && it.h>p.h*.05 && it.h<p.h*.15}) {
            if(button.w/button.h.toDouble()<3.0)continue
            val coin=golds.firstOrNull{it.inside(button)&&it.w in (button.h*.35).toInt()..(button.h*.85).toInt()&&p.patchScore(it,coinPatch)<.18}
            if(coin==null)continue
            val title=p.locate(movesTitle,Box(button.x-button.w/3,button.y-button.h*5,button.r+button.w/3,button.y-button.h*2,0),(button.w*.62).roundToInt(),(button.h*.53).roundToInt())
            if(title!=null && title.second<.20){
                val price=p.digits(Box(coin.r+1,button.y+button.h/7,button.r-button.w/18,button.b-button.h/7,0))
                val balance=reds.firstOrNull{it.r<button.x && it.b<title.first.y && it.w>button.h*.8 && it.h in (button.h*.30).toInt()..(button.h*.65).toInt()}
                val coins=if(digitTemplates.map{it.first}.toSet().size==10)balance?.let{p.digits(Box(it.x+it.w/8,it.y+it.h/5,it.r-it.w/10,it.b-it.h/6,0))} else null
                return result(WgScene.OUT_OF_MOVES,.94,mapOf(WgControl.BUY_MOVES to p.p(button)),boxes=mapOf(WgControl.BUY_MOVES to button),pixels=p,price=price,coins=coins,currency=WgCurrency.COINS,moves=0)
            }
        }
        val modal=reds.firstOrNull { it.w>p.w*.30 && it.w<p.w*.62 && it.h>p.h*.40 && abs(it.cx-p.w*.5)<p.w*.13 }
        if(modal!=null) {
            val button=greens.firstOrNull { it.inside(modal) && it.w>modal.w*.33 && it.w<modal.w*.82 && it.h in (modal.h*.08).toInt()..(modal.h*.24).toInt() && it.cy>modal.y+modal.h*.64 }
            if(button!=null) {
                // Use either blue (unselected) or green (active) connected tile components.
                // Identify the art as the three actual boosters, not the nearby Magic Hats bar.
                val boosterTiles=(blues.map{it to false}+greens.map{it to true}).filter { (tile,_) ->
                    tile.inside(modal) && tile.w in (modal.w*.13).toInt()..(modal.w*.30).toInt() &&
                    tile.h in (modal.h*.12).toInt()..(modal.h*.30).toInt() &&
                    tile.cy>modal.y+modal.h*.40 && tile.b<button.y &&
                    tile.w.toDouble()/tile.h in .8..1.3
                }.sortedBy{it.first.x}
                val art=listOf(listOf(boosterBombBlue,boosterBombGreen),
                    listOf(boosterRainbowBlue,boosterRainbowGreen),listOf(boosterDynamiteBlue,boosterDynamiteGreen))
                fun artBox(tile:Box):Box {
                    // The green component may include its connected badge; height provides
                    // a more consistent side length. This is the art-search area, not a tap.
                    val side=tile.h
                    return Box(tile.x+(side*.17).roundToInt(),tile.y+(side*.11).roundToInt(),
                        tile.x+(side*.83).roundToInt()-1,tile.y+(side*.70).roundToInt()-1,0)
                }
                if(boosterTiles.size==3 && boosterTiles.maxOf{it.first.cy}-boosterTiles.minOf{it.first.cy}<modal.h*.07 &&
                    boosterTiles.mapIndexed{i,(tile,_) -> art[i].minOf{p.patchScore(artBox(tile),it)} }.all{it<.19}) {
                    val boosters=boosterTiles.map{it.first}
                    val boxes=mapOf(WgControl.PLAY to button,WgControl.BOOSTER_1 to boosters[0],WgControl.BOOSTER_2 to boosters[1],WgControl.BOOSTER_3 to boosters[2])
                    val stock=mutableMapOf<Int,Int>()
                    val selected=mutableSetOf<Int>()
                    val needsOffer=mutableSetOf<Int>()
                    for((i,pair) in boosterTiles.withIndex()){
                        val (tile,isGreen)=pair
                        val side=tile.h
                        val roi=Box(tile.x+side/2,tile.y+side/2,tile.x+side+(side*.35).roundToInt(),tile.b+tile.h/4,0)
                        val size=(side*.40).roundToInt()
                        fun score(pattern:String)=p.locate(pattern,roi,size,size)?.second ?: 1.0
                        val owned=min(score(ownedOne),score(ownedTwo))
                        val check=minOf(score(boosterCheck),score(newCheck1),score(newCheck2),score(newCheck3))
                        val plus=minOf(score(newPlus1),score(newPlus3))
                        val infinity=score(boosterInfinity)
                        // The red numeric badge is a stock receipt, including the x3
                        // bundle just bought. Read the number; never interpret + as stock.
                        val ownedBadge=p.locate(newOwnedBadge,roi,size,size,ring=true)?.takeIf{it.second<.10}?.first
                        val count=ownedBadge?.let{b->p.digits(Box(b.x+max(1,b.w/5),b.y+max(1,b.h/8),b.r-max(1,b.w/5),b.b-max(1,b.h/8),0))}                        // Positive evidence only: the same green tile alone is not enough.
                        // Infinity also requires a separately detected timer component; the
                        // timer value may change and is deliberately not encoded as a template.
                        val timer=blues.any { t->t.x>=tile.x-side/6 && t.x<=tile.x+side/5 &&
                            t.cy>tile.y+side*.65 && t.cy<tile.b && t.w in (side*.45).toInt()..(side*.95).toInt() &&
                            t.h in (side*.18).toInt()..(side*.45).toInt() }
                        when {
                            isGreen && check<.14 && check+.025<infinity && check+.025<owned && check+.020<plus -> selected+=i+1
                            isGreen && i==1 && timer && infinity<.13 && infinity+.035<check && infinity+.035<owned -> selected+=i+1
                            !isGreen && plus<.13 && plus+.025<check && plus+.025<owned -> needsOffer+=i+1
                            !isGreen && (count!=null && count>0 || owned<.11 && owned+.025<check && owned+.025<infinity) -> stock[i+1]=0
                        }
                    }
                    return result(WgScene.LEVEL_PREP,.94,boxes.mapValues{p.p(it.value)},boxes=boxes,pixels=p,boosters=stock,selected=selected,needsOffer=needsOffer)
                }
                // Match actual visible purchase button art and separately decode coin glyph and price.
                val roi=Box(modal.x,modal.y-modal.h/4,modal.r,modal.y+modal.h/6,0)
                val scale=modal.w/194.0
                val names=listOf(Triple(WgScene.COIN_CONFIRM,rainbowTitle,124),Triple(WgScene.OUT_OF_DARTS,dartsTitle,54))
                val ranked=names.mapNotNull{(scene,pattern,ww)->p.locate(pattern,roi,(ww*scale).roundToInt(),(17*scale).roundToInt())?.let{scene to it.second}}.sortedBy{it.second}
                val coin=golds.firstOrNull { it.inside(button) && it.w in (button.h*.35).toInt()..(button.h*.85).toInt() && abs(it.cy-button.cy)<button.h*.2 && p.patchScore(it,coinPatch)<.15 }
                if(coin!=null){
                    val titleRoi=Box(modal.x,modal.y-modal.h/4,modal.r,modal.y+modal.h/5,0)
                    val titleScale=button.w/101.0
                    val offers=listOf(Triple(1,bombOfferTitle,60),Triple(3,dynamiteOfferTitle,96))
                    val matches=offers.mapNotNull{(index,pattern,ww)->
                        val title=p.locate(pattern,titleRoi,(ww*titleScale).roundToInt(),(20*titleScale).roundToInt()) ?: return@mapNotNull null
                        val art=if(index==1)bombOfferArt else dynamiteOfferArt
                        val artRoi=Box((modal.cx-modal.w*.27).toInt(),(button.y-button.h*3.7).toInt(),
                            (modal.cx+modal.w*.27).toInt(),(button.y-button.h*.65).toInt(),0)
                        val image=p.locate(art,artRoi,(65*titleScale).roundToInt(),(60*titleScale).roundToInt()) ?: return@mapNotNull null
                        Triple(index,title.second,image.second)
                    }.filter{it.second<.12 && it.third<.14}
                    if(matches.size==1){
                        val price=p.digits(Box(coin.r+1,button.y+button.h/7,button.r-button.w/18,button.b-button.h/7,0))
                        val coins=readOfferBalance(p,golds,modal.x)
                        val control=WgControl.CONFIRM_COINS
                        return result(WgScene.BOOSTER_OFFER,.96,mapOf(control to p.p(button)),boxes=mapOf(control to button),pixels=p,
                            price=price,coins=coins,currency=WgCurrency.COINS,offerBooster=matches.single().first)
                    }
                }
                if(ranked.size==2 && ranked[0].second<.21 && ranked[1].second-ranked[0].second>.025 && coin!=null){
                    val price=p.digits(Box(coin.r+1,button.y+button.h/7,button.r-button.w/18,button.b-button.h/7,0))
                    val balance=reds.firstOrNull{it.r<modal.x && it.b<modal.y && it.w>button.h*.8 && it.h in (button.h*.30).toInt()..(button.h*.65).toInt()}
                    val coins=if(digitTemplates.map{it.first}.toSet().size==10)balance?.let{p.digits(Box(it.x+it.w/8,it.y+it.h/5,it.r-it.w/10,it.b-it.h/6,0))} else null
                    val scene=ranked[0].first
                    val control=when(scene){WgScene.OUT_OF_MOVES->WgControl.BUY_MOVES;WgScene.OUT_OF_DARTS->WgControl.BUY_DARTS;else->WgControl.CONFIRM_COINS}
                    return result(scene,.94,mapOf(control to p.p(button)),boxes=mapOf(control to button),pixels=p,price=price,
                        coins=coins?:if(scene==WgScene.COIN_CONFIRM)readOfferBalance(p,golds,modal.x) else null,
                        currency=WgCurrency.COINS,offerBooster=if(scene==WgScene.COIN_CONFIRM)2 else null)
                }
                return result(WgScene.UNKNOWN,.35)
            }
            return result()
        }
        // HOME has a right-pointing level-number button: red or warm gold with red edging.
        // Verify the silhouette and gold rim, read the changing level digits, and
        // corroborate with independent top HUD star and coin icons. Never match garden art.
        // Try the legacy red skin first; only pay for the mixed-color component pass if needed.
        val homeButtons=sequence {
            yieldAll(reds.asSequence().map { it to false })
            yieldAll(p.components { c->red(c)||gold(c) }.asSequence().map { it to true })
        }.filter{(it,_)->it.cx>p.w*.74 && it.cy>p.h*.68 &&
            it.w in (p.w*.045).toInt()..(p.w*.14).toInt() &&
            it.h in (p.h*.06).toInt()..(p.h*.18).toInt() &&
            it.w.toDouble()/it.h in .75..1.65 && it.n.toDouble()/(it.w*it.h) in .42.. .82}
        for((button,warm) in homeButtons){
            fun bodyColor(c:Int)=red(c)||(warm&&gold(c))
            if(warm){
                // The warm variant must have both actual gold fill and red edging.
                // Never substitute a pure yellow button or an unverified number.
                var redCount=0;var goldCount=0
                for(y in button.y..button.b)for(x in button.x..button.r){
                    val c=p.rgb(x,y);if(red(c))redCount++;if(gold(c))goldCount++
                }
                if(redCount<button.n*.15 || goldCount<button.n*.45)continue
            }
            val silhouette=listOf("01110000","00111100","01111110","10000111","10000011","11111110","11111100","11110000")
            var checks=0;var mismatch=0
            for(j in 0 until 8)for(i in 0 until 8){
                // Ignore the changing white level text and optional upper-left x2 badge.
                if(j in 2..5 && i in 1..6 || j<2 && i<2)continue
                val x=(button.x+(i+.5)*button.w/8).toInt();val y=(button.y+(j+.5)*button.h/8).toInt()
                if(bodyColor(p.rgb(x,y))!=(silhouette[j][i]=='1'))mismatch++
                checks++
            }
            // The edge is animated and the gold fill changes sampling at the silhouette;
            // keep the red-skin threshold unchanged and still require rim, OCR and both HUD icons.
            if(mismatch>checks*(if(warm) .28 else .22))continue
            val rim=max(2,(button.h*.10).roundToInt())
            val ring=Box(button.x-rim,button.y-rim,button.r+rim,button.b+rim,0)
            var goldRim=0;var ringPixels=0
            for(y in ring.y..ring.b)for(x in ring.x..ring.r){
                if(red(p.rgb(x,y)))continue
                if(x in button.x+button.w/8..button.r-button.w/8 && y in button.y+button.h/3..button.b-button.h/3)continue
                var nearRed=false
                for(dy in -rim..rim)for(dx in -rim..rim)if(red(p.rgb(x+dx,y+dy)))nearRed=true
                if(!nearRed)continue
                ringPixels++;if(gold(p.rgb(x,y)))goldRim++
            }
            if(goldRim<ringPixels*.06 || ringPixels==0)continue
            val digits=Box(button.x+(button.w*.10).roundToInt(),button.y+(button.h*.31).roundToInt(),
                button.x+(button.w*.83).roundToInt(),button.y+(button.h*.66).roundToInt(),0)
            val level=p.digits(digits)?.takeIf{it>0} ?: continue
            val hud=golds.filter{it.y<p.h*.34 && it.b<button.y && it.cx>p.w*.45 &&
                it.h in (p.h*.026).toInt()..(p.h*.10).toInt() && it.w>it.h*1.5}
            fun hudScore(tile:Box,pattern:String):Double{
                val side=tile.h
                val roi=Box(tile.x-side/4,tile.y-side/4,tile.x+side*5/4,tile.b+side/4,0)
                return p.locate(pattern,roi,side,side)?.second?:1.0
            }
            val stars=hud.filter{hudScore(it,homeStar)<.17}
            val coins=hud.filter{hudScore(it,homeCoin)<.17}
            if(stars.none{star->coins.any{coin->coin.cx>star.cx && abs(coin.cy-star.cy)<max(star.h,coin.h)*.65}})continue
            return result(WgScene.HOME,.93,mapOf(WgControl.START to p.p(button)),boxes=mapOf(WgControl.START to button),pixels=p,level=level)
        }
        // The sampled board has a large cyan playfield, cream square cells and a vertical
        // right-side stack of separate cream buttons. These relationships scale with capture size.
        val field=teals.firstOrNull { it.w>p.w*.53 && it.h>p.h*.48 }
        if(field==null){
            val arm=reds.firstOrNull{it.w in (p.w*.07).toInt()..(p.w*.17).toInt() && min(p.patchScore(it,armPatch),p.patchScore(it,armPatchNew))<.10}
            val base=creams.firstOrNull{it.w>p.w*.20 && it.h>p.h*.45}
            if(arm!=null && base!=null && base.x>arm.x && abs(base.y-arm.y)<base.h*.35){
                // The overlay hides counters; retain only immediately preceding stable board
                // goals if the unchanged visible board is matched below. Otherwise fail closed.
                return result(WgScene.BOARD,.93,armed=true)
            }
        }
        if(field!=null) {
            val side=creams.filter { it.w in (field.w*.065).toInt()..(field.w*.14).toInt() &&
                it.h in (field.h*.09).toInt()..(field.h*.18).toInt() && it.cx>field.x+field.w*.86 && it.cy>field.y }
            val base=creams.firstOrNull{it.w>field.w*.30 && it.h>field.h*.60 && it.x>field.x && it.r<field.r}
            val panel=reds.firstOrNull { it.x<field.x+field.w*.12 && it.w<field.w*.25 && it.h>field.h*.50 }
            val armIcon=reds.firstOrNull { it.x<field.x+field.w*.15 && it.w in (field.w*.07).toInt()..(field.w*.19).toInt() && it.h in (field.h*.12).toInt()..(field.h*.27).toInt() }
            val stack=side.sortedBy{it.cy}
            val normal=panel!=null && stack.size>=4 && stack.take(4).maxOf{it.cx}-stack.take(4).minOf{it.cx}<field.w*.04
            val armed=panel==null && armIcon!=null && stack.size==1
            if((normal||armed) && base!=null) {
                val boxes=if(normal)mapOf(WgControl.DART to stack[1]) else emptyMap()
                val moves=panel?.let{p.digits(Box(it.x+it.w*2/5,it.y+it.h*83/100,it.r,it.b-it.h/30,0))}
                val goalPanel=panel?.let{pan->whites.firstOrNull{it.x>=pan.x && it.r<=pan.r && it.y>pan.y+pan.h*.3 && it.b<pan.b && it.w>pan.w*.6 && it.h>pan.h*.25}}
                val targets=mutableMapOf<String,Int>()
                var completeGoals=false
                if(goalPanel!=null){
                    val scale=goalPanel.w/46.0
                    val definitions=listOf("rainbow" to goalRainbow,"ice" to goalIce,"bow" to goalBow,
                        "box" to goalBox,"owl" to goalOwl,"bone" to goalBone,"fish" to goalFish)
                    val hits=definitions.mapNotNull{(id,patch)->
                        p.locate(patch,goalPanel,(19*scale).roundToInt(),(13*scale).roundToInt())?.takeIf{it.second<.14}?.let{Triple(id,it.first,it.second)}
                    }.sortedBy{it.third}
                    val accepted=ArrayList<Pair<String,Box>>()
                    for((id,b,score) in hits){
                        // Distinct visual target icons must not claim the same slot.
                        if(accepted.any{(_,prev)->hypot(prev.cx-b.cx,prev.cy-b.cy)<b.w*.65})continue
                        if(hits.any{(other,q,error)->other!=id && hypot(q.cx-b.cx,q.cy-b.cy)<b.w*.65 && abs(error-score)<.025})continue
                        accepted+=id to b
                        val tickRoi=Box(b.x+b.w/3,b.y+b.h/2,min(goalPanel.r,b.r+b.w/3),min(goalPanel.b,b.b+b.h),0)
                        val tick=p.locate(goalTick,tickRoi,(13*scale).roundToInt(),(10*scale).roundToInt())
                        val count=if(tick!=null && tick.second<.12)0 else p.digits(
                            Box(b.x+(b.w*.58).roundToInt(),b.b+(if(id=="owl")2 else 1)*max(1,(scale).roundToInt()),min(goalPanel.r,b.r+b.w/6),min(goalPanel.b,b.b+(b.h*.62).roundToInt()),0),
                            goalDigitTemplates+digitTemplates,ignoreTiny=true)?.takeIf{it>0}
                        if(count!=null)targets[id]=count
                    }
                    // Reject a partial readout if any substantial non-background artwork
                    // remains unexplained by observed icon+badge regions. A missing slot is
                    // not zero; only a localized positive tick establishes completion.
                    var unexplained=0
                    for(y in goalPanel.y+4..goalPanel.b-4)for(x in goalPanel.x+2..goalPanel.r-2){
                        val c=p.rgb(x,y);val rr=c shr 16 and 255;val gg=c shr 8 and 255;val bb=c and 255
                        if(maxOf(rr,gg,bb)-minOf(rr,gg,bb)<70 && rr>180 && gg>145 && bb>130)continue
                        if(accepted.none{(_,b)->x in b.x-2..b.r+b.w/4 && y in b.y-2..b.b+b.h})unexplained++
                    }
                    completeGoals=accepted.isNotEmpty() && accepted.size==targets.size && unexplained<goalPanel.w*goalPanel.h*.025
                }
                val dartTile=boxes[WgControl.DART]
                val darts=dartTile?.let{ tile->
                    val nearby={b:Box->b.cx>tile.cx && b.cx<tile.r+tile.w*.22 && b.cy>tile.cy && b.cy<tile.b+tile.h*.25 && b.w<tile.w*.6}
                    val plus=greens.firstOrNull{nearby(it) && it.w>=tile.w*.2 && p.patchScore(it,dartPlusPatch)<.14}
                    if(plus!=null)0 else blues.firstOrNull{nearby(it)}?.let{p.digits(it)}
                }
                val cells=ArrayList<WgCell>()
                run {
                    val pieces=(reds+greens+golds).filter{it.inside(base) && it.w in (base.h*.075).toInt()..(base.h*.13).toInt() && it.h in (base.h*.065).toInt()..(base.h*.13).toInt()}
                    val pitches=pieces.flatMap{a->pieces.mapNotNull{b->abs(a.cx-b.cx).takeIf{abs(a.cy-b.cy)<base.h*.018 && it in (base.h*.09)..(base.h*.15)}}}
                    if(pitches.size>=4){
                        val pitch=pitches.sorted()[pitches.size/2]
                        val originX=pieces.minOf{it.cx};val originY=pieces.minOf{it.cy}
                        for(b in pieces){
                            val row=((b.cy-originY)/pitch).roundToInt();val col=((b.cx-originX)/pitch).roundToInt()
                            if(row<0 || col<0 || abs((b.cx-originX)/pitch-col)>.22 || abs((b.cy-originY)/pitch-row)>.22)continue
                            val ranked=listOf("red" to applePatch,"green" to leafPatch,"yellow" to pearPatch).map{it.first to p.patchScore(b,it.second)}.sortedBy{it.second}
                            if(ranked[0].second<.11 && ranked[1].second-ranked[0].second>.025 && cells.none{it.row==row&&it.col==col})
                                cells+=WgCell(row,col,p.p(b),ranked[0].first,.92,bounds=p.bounds(b))
                        }
                        for(b in reds.filter{it.x>=base.x && it.r<base.x+pitch*6 && it.y>=base.y && it.b<=base.b && it.w in (pitch*.35).toInt()..(pitch*.9).toInt() && it.h in (pitch*.25).toInt()..(pitch*.75).toInt()}){
                            val bw=pitch.roundToInt();val x=(b.cx-bw/2).roundToInt();val y=(b.cy-bw/2).roundToInt()
                            val patch=Box(x,y,x+bw-1,y+bw-1,0)
                            if(p.patchScore(patch,bowPatch)<.11){
                                val row=((b.cy-originY)/pitch).roundToInt();val col=((b.cx-originX)/pitch).roundToInt()
                                if(row>=0 && col>=0 && cells.none{it.row==row&&it.col==col})cells+=WgCell(row,col,p.p(b),"bow",.92,targetIds=setOf("bow"),bounds=p.bounds(b))
                            }
                        }
                        // The lattice is measured from repeated visible piece components.
                        // Search actual small patches on its intersections, including the
                        // bottom obstacle rows. Never emit a lattice guess without a match.
                        val learnedCells=listOf("owl_house" to owlHouseCell,"purple_lock" to purpleLockCell,
                            "purple_crate" to purpleCrateCell,"purple" to purpleGrapeCell)
                        val size=pitch.roundToInt()
                        val maxRow=((min(field.b-4,base.b+size*2)-originY)/pitch).roundToInt().coerceAtMost(15)
                        val maxCol=((base.r-originX)/pitch).roundToInt().coerceAtMost(15)
                        for(row in 0..maxRow)for(col in 0..maxCol){
                            if(cells.any{it.row==row&&it.col==col})continue
                            val xx=(originX+col*pitch).roundToInt();val yy=(originY+row*pitch).roundToInt()
                            if(xx-size/2<base.x-4 || xx+size/2>base.r+4 || yy-size/2<base.y-4)continue
                            val roi=Box(xx-size/2-2,yy-size/2-2,xx+size/2+2,yy+size/2+2,0)
                            val ranked=learnedCells.mapNotNull{(name,patch)->p.locate(patch,roi,size,size)?.let{Triple(name,it.first,it.second)}}.sortedBy{it.third}
                            if(ranked.size>=2 && ranked[0].third<.12 && ranked[1].third-ranked[0].third>.025){
                                val (name,b,_)=ranked[0]
                                // Artwork alone does not prove how a blocker advances a goal.
                                // The planner must learn observed left-HUD progress, not guess.
                                val target=when(name){
                                    "owl_house"->setOf("owl")
                                    "purple_crate"->setOf("box")
                                    else->emptySet()
                                }
                                // Different visible fish container stages retain distinct labels;
                                // one obstacle layer records a visible blocker, not inferred hits.
                                cells+=WgCell(row,col,p.p(b),name,.91,obstacleLayers=if(target.isNotEmpty())1 else 0,targetIds=target,bounds=p.bounds(b))
                            }
                        }
                        // Fish pieces need their whole artwork: locked/closed/open crate,
                        // sealed/open released packet, then separate individual fish.
                        // The ordinal records visual ordering, not an inferred hit count.
                        data class FishHit(val stage:FishStagePattern,val row:Int,val col:Int,val bounds:Box,val score:Double)
                        val fishHits=ArrayList<FishHit>()
                        for(row in 0..maxRow)for(col in 0..maxCol){
                            val xx=(originX+col*pitch-size/2).roundToInt();val yy=(originY+row*pitch-size/2).roundToInt()
                            for((cols,rows) in fishStages.map{it.cols to it.rows}.distinct()){
                                val ww=size*cols;val hh=size*rows
                                if(xx<base.x-5 || xx+ww>base.r+5 || yy<base.y-5 || yy+hh>field.b+1)continue
                                var blueCount=0
                                for(y in yy until yy+hh step 2)for(x in xx until xx+ww step 2)if(blue(p.rgb(x,y)))blueCount++
                                if(blueCount<ww*hh*(if(cols==1).012 else .025))continue
                                val roi=Box(xx-3,yy-3,xx+ww+2,yy+hh+2,0)
                                val ranked=fishStages.filter{it.cols==cols && it.rows==rows}.mapNotNull{stage->
                                    // Measured pitch can round one pixel high or low;
                                    // match the actual current artwork at nearby scale
                                    // rather than loosening the match threshold.
                                    (size-1..size+1).mapNotNull{pitchPx->
                                        p.locate(stage.board,roi,pitchPx*cols,pitchPx*rows)?.let{FishHit(stage,row,col,it.first,it.second)}
                                    }.minByOrNull{it.score}
                                }.sortedBy{it.score}
                                val hit=ranked.firstOrNull()?:continue
                                if(hit.score<.075 && (ranked.size==1 || ranked[1].score-hit.score>.023))fishHits+=hit
                            }
                        }
                        val used=mutableSetOf<Pair<Int,Int>>()
                        // Non-overlapping best match wins. A 2×2 crate gets one actual
                        // matching patch point per covered row, rather than four duplicate
                        // goal guesses; the two escaped 1×2 packs remain separate objects.
                        for(hit in fishHits.sortedBy{it.score}){
                            val slots=(hit.row until hit.row+hit.stage.rows).flatMap{r->(hit.col until hit.col+hit.stage.cols).map{c->r to c}}
                            if(slots.any{it in used})continue
                            used+=slots
                            cells.removeAll{(it.row to it.col) in slots}
                            for(ry in 0 until hit.stage.rows){
                                val cellWidth=hit.bounds.w/hit.stage.cols
                                val cellHeight=hit.bounds.h/hit.stage.rows
                                val b=Box(hit.bounds.x,hit.bounds.y+ry*cellHeight,hit.bounds.x+cellWidth-1,hit.bounds.y+(ry+1)*cellHeight-1,0)
                                cells+=WgCell(hit.row+ry,hit.col,p.p(b),hit.stage.label,.94,
                                    obstacleLayers=hit.stage.ordinal,targetIds=setOf("fish"),bounds=p.bounds(b))
                            }
                        }
                        // Unrecognized visual objects can receive an anonymous stable
                        // fingerprint. This never asserts a target association. Require
                        // a real compact foreground component at a free measured lattice
                        // position; blank cream or giant teal field components cannot qualify.
                        val anonymous=p.components{c->
                            val rr=c shr 16 and 255;val gg=c shr 8 and 255;val bb=c and 255
                            maxOf(rr,gg,bb)>115 && maxOf(rr,gg,bb)-minOf(rr,gg,bb)>78
                        }
                        for(b in anonymous){
                            if(!b.inside(base) || b.w.toDouble()/pitch !in .52..1.08 ||
                                b.h.toDouble()/pitch !in .52..1.08 || b.n<pitch*pitch*.24)continue
                            val row=((b.cy-originY)/pitch).roundToInt(); val col=((b.cx-originX)/pitch).roundToInt()
                            if(row<0 || col<0 || row>maxRow || col>maxCol ||
                                abs((b.cx-originX)/pitch-col)>.20 || abs((b.cy-originY)/pitch-row)>.20 ||
                                (row to col) in used || cells.any{it.row==row&&it.col==col})continue
                            // At most 16 coarse color categories sampled on the actual
                            // component. No raw pixels or semantic label are persisted.
                            var fingerprint=0L
                            val colors=IntArray(8)
                            var saturatedCorners=0
                            for(j in 0 until 4)for(i in 0 until 4){
                                val c=p.rgb((b.x+(i+.5)*b.w/4).toInt(),(b.y+(j+.5)*b.h/4).toInt())
                                val rr=c shr 16 and 255;val gg=c shr 8 and 255;val bb=c and 255
                                val hi=maxOf(rr,gg,bb);val lo=minOf(rr,gg,bb)
                                val category=if(hi-lo<46)if(hi>160)7 else 0 else
                                    (if(rr>lo+(hi-lo)/2)4 else 0) or (if(gg>lo+(hi-lo)/2)2 else 0) or (if(bb>lo+(hi-lo)/2)1 else 0)
                                colors[category]++
                                if((i==0||i==3)&&(j==0||j==3)&&hi-lo>78)saturatedCorners++
                                fingerprint=(fingerprint shl 3) or category.toLong()
                            }
                            // Anonymous geometry alone must never imply a special object.
                            // A generic nonordinary indication needs positive structure:
                            // a compact rectangular silhouette with filled corners, or
                            // multiple separated saturated hues including blue/cyan. A
                            // broad ordinary-piece similarity veto prevents plain fruit.
                            val tile=Box((b.cx-size/2).roundToInt(),(b.cy-size/2).roundToInt(),
                                (b.cx-size/2).roundToInt()+size-1,(b.cy-size/2).roundToInt()+size-1,0)
                            val ordinarySimilarity=minOf(p.patchScore(b,applePatch),p.patchScore(b,leafPatch),
                                p.patchScore(b,pearPatch),p.patchScore(tile,purpleGrapeCell))
                            val rectangular=b.n.toDouble()/(b.w*b.h)>.80 && saturatedCorners==4 &&
                                b.w.toDouble()/b.h in .80..1.25
                            val multicolor=(1..6).count{colors[it]>=3}>=3 && (colors[1]+colors[3]>=3)
                            val prefix=if(ordinarySimilarity>.19 && (rectangular||multicolor))"obstacle_" else "visual_"
                            cells+=WgCell(row,col,p.p(b),prefix+fingerprint.toString(16).padStart(12,'0'),.88,bounds=p.bounds(b))
                        }
                    }
                }
                return result(WgScene.BOARD,.92,boxes.mapValues{p.p(it.value)},board=cells.sortedWith(compareBy<WgCell>{it.row}.thenBy{it.col}),armed=armed,boxes=boxes,pixels=p,moves=moves,darts=darts,targets=if(completeGoals)targets else emptyMap())
            }
        }
        val star=golds.firstOrNull{it.w>p.w*.12 && it.h>p.h*.17 && it.h< p.h*.36 && it.w<p.w*.28 && it.w.toDouble()/it.h in .7..1.5 && p.patchScore(it,victoryPatch)<.24}
        if(star!=null){
            val title=p.locate(victoryTitle,Box(star.x-star.w,star.y-star.h,star.r+star.w,star.y-star.h/5,0),(star.w*1.65).toInt(),(star.h*.39).toInt())
            val tap=p.locate(continueText,Box(star.x-star.w/2,star.b+star.h/4,star.r+star.w/2,star.b+star.h,0),(star.w*1.28).toInt(),(star.h*.19).toInt())
            if(title!=null && title.second<.21 && tap!=null && tap.second<.24)
                return result(WgScene.VICTORY,.95,mapOf(WgControl.CONTINUE to p.p(tap.first)),boxes=mapOf(WgControl.CONTINUE to tap.first),pixels=p)
        }
        return result()
    }
}

// Small UI-only colour fingerprints and isolated numeric glyph masks learned from provided references.
private val victoryPatch = "171e142a2a1838341a423b1a5a4a178b721dd8bc3bf8d729f7b711ce9c228b6d1a5d4b193f381a3230191d22150e18133331144c4216715d1b997921b89328e3c74afbe046fee436feb609fba00ce2aa38b18c278c6f1d655419443c152d2d13a68921d0a71be5b619f2bc1afabf1efdcc2dfee455fee759feb70ffea701fdb40ef8bf1cf0b818e4b019cd9d1aa17e1de5b932fbb712feb502feb603feb805feba08fec621fddd52fdc413fec203ffbb02ffaf01fea501fe9f02faa10fdca52d94771dd5aa34f5b127fda80affb409ffc819fed32cfdbe1ffeb406fea502fe9a01ff9501fb9609f2ab27ce9f2b886c184e4316876811d9b535facd28fed824fed230fea617fd8c03ff9c01fe9f01fe9301ff8801f7911ad2a8318566124f43173330166a5511d2ae2cfbd029fec323fc940df57c05f07f0ef9920efd9305fe9401ff8d01f98b0cc69725614e102f2e162a2916544513b39025eeb42bf0981ae8911dd69322c99524ce9c26e0a424eea619f29c11e68c14a27d1a473d101f2314"
private val armPatch = "239ccc1084d0155e932c3b46553725772d11a5320fd04417e24d1eea521feb521edc4d18b64a25702f2038131021100e0bacf60c87f30879eb086cd34d5580cd4b2aed815df3aa91f0b39ef1bba6f4baa5f27e5af9551ef15a29ba3925521d150aa3f5018bf70176ed035ed31768c95080addbbc70f49a4af75e2cf3784ff5bfaef8ded1f46d45fd4e13ef4423ae34222f5975256ba659639184627c6b8baa99885fea8f10e97705eb3c03f9430df09b82fadccff56b42fa460eda320ea62b16704916834b1ad7380dea6b4dd7bbb5cb7f60c44310c4360ce6431cf18266f6cbbef38f77f84211e43508c028066f220e584a1e6b4d21c2350eeb4921ce8681c7a5adc69493d6998fecac9ef2a395f36d50f13c0edd2e04c129069934147545233f2c174f361c7f3614ca330ce63c12e64f2ee2593dea5a3aee4c25eb3a0fdd2f05ca2a07ac290d752c165e321a57341c3f2f1e4f381f5c3e22724326903d1db83b18d13913ce310fc22c0cb22a0e9c2c1483371d6b40244d3522381c1326120f"
private val coinPatch = "05c60441ae0e95d04fccd551fbe852fddc3efac729fac428fac71ffcd127fedb2fcdc2248eba1739b3030cbe0003c60249b210d6d84cf6e154f7c732f5ad17f4a513f3b025f3b328f2aa16f7a30cfbac11fcc018f5cb22d0c11c76ae0b17b704dccf36fee32df2a711f59f0afcbb1cfdde3efbe63cfce630fcdc28f1b210ffb00efca107f8b512fecf21f2c018739309fddd2ffecd1ff49b05feb613ffdd31fbe935e9ae12f9c01cfcbe17f4b10dfebb0cfeb60aeca103ffd326fec214cea922fbd226ffd42bf6ad0ffdb60ef5bb12f8d221f6d01effd823ffd621f4ba0effb90dfeb008f1b30dfdcc1efabb0ecc961bd3a218ffd222ffd42ef6b918f9b20df9ae0ffcc318facb1cf9b818f7a30cfdb515f9ba1dfbd027fbbb13efa51274710c4e7405d69e12f4b616fcc624fac827fdc320fcbc1bf8b41afbba1afcbe1bfac021fbc123f5b011cf8f0f7873061c8a0f07980d41770b8c730ece860eec9611f8a812fbaf0efdaf0dfead0cf8a408f1990ac67f0d89720c3c760b128e0a02a009"
private val digitTemplates=listOf(
Pair(1, "000111100111111111111111000111110000011100011111000111110001111100000110000001110001111100000010"),
Pair(9, "001111000111111101100111111000110110001101111111001111110000111000001110000011100001110000000000"),
Pair(0, "000010000011111001111110011001100100001011000010010000110100001001100010011011100111111000111100"),
Pair(0, "000110000111111001111110111001101100001111000011110000111100001101000010011111100111111000111100"),
Pair(2, "000111000111111101111111000001110000011100001110000011100001110000111100011110000111110001111111"),
Pair(7, "111111101111111111111111000001100000111000001100000011000001110000011000001110000011100001110000"),
Pair(9, "001111000111111011111111111001111110011101111111011111110000111000001110000111000011100000111000"),
Pair(0, "001111000111111001111110111001111110011111100111111001111110011111100111111111100111111000111100"),
Pair(0, "001111000111111001111110111011111110011111100111110001111110011111100111111111100111111000111100"),
Pair(9, "001111000111111011101111111001111110011101111111001111110001111000011110000111000011110000111000"),
Pair(0, "001111000111111001111110111001111110011111000111110001111100011111100111111111100111111000111100"),
Pair(0, "001111000111111001111110111001111110011111000111110001111100011111100111011111100111111000111100"),
Pair(3, "001111000111111001111111010001110000011100000110000111100000011101000111111001110111111000111100"),
Pair(9, "001111000111111011101111110001111110011101111111001111110001111000011110000111000011100000111000"),
Pair(0, "001111000111111001111110111001111100011111000111110001111100011111100111111111110111111000111100"),
Pair(0, "001111000111111001111110111001111100011111000111110001111100011111100111111111100111111000111100"),
Pair(1, "000001000011111111111111001111110000011100000111000001110000011100000111000001110000011100000100"),
Pair(0, "001111000111111001111110111001101100011111000111110001111100011011100110011011100111110000111000"),
Pair(4, "100000001000000010001100100011001100110011111111111111111111111000001100000011000000110000001100"),
Pair(8, "001110000111111011000110110001100110111001111100011111101100001011000011110000100110011000111100"),
Pair(8, "001111000110011011000011110000111100011101111110011111100110011111000011110000011100000111000011"),
Pair(4, "100000001000000010000100100011001110110011111111111111111111111100001100000011000000110000001100"),
Pair(5, "011111100111100001100000111000001111000001111110000011110000011100000111111001111111111101111110"),
Pair(1, "000111110011111111111111000111110000011100000111000001110000011100000111000001110000011100000100"),
Pair(0, "000110000111110001111110011111101110011111000111110001111100011111100111011011100111111000111100"),
Pair(4, "110000001100010011001100110011001110111011111111111111110111111000001100000011000000110000001100"),
Pair(8, "001111000100011001000010110001100111111001111110011001101100001011000011110000111110011000111100"),
Pair(6, "000111000011110001111000011110001111100011111110111111111100001111000011111000110111111100111100"),
Pair(0, "000110000111110001111110111111101110011111000111110001111100011111100110111011100111111000111000"),
Pair(3, "001111000111111011111111000000110000001100000110000111100000001100000011100001111111111001111100"),
Pair(2, "011111001111111001111111000011110000111000001110000111000011110001111000111111111111111111111111"),
Pair(1, "000011100011111111111111111111110001111100001111000111110001111100011111000111110001111100011111"),
Pair(3, "000110000111111001001111000001110000011100001110000111100000011100000011100001111111111000111000"),
Pair(6, "000010000011110000111000011100000111110011111110111111111100011111000011011101110111111000011100"),
Pair(2, "011111001111111101111111000011110000111100001110000111000011110001110000111111001111111111111110"),
Pair(0, "001111000111111001111110111001111100001111000011110000111100001101000011011001100111111000111100"),
)
private val victoryTitle = "03111104130e061510021010f9b812fcb702a4881bfec10ef0c42d04101002101003111103111102101006121201120affb406f8c31dd7c2a507100fd98b1ed78716f7aa0cac5f07fbfde7392b001b1600050e17041213050d0f0a1215914d04ffefe6f6f4e5fffeecb79278f5a11af2a523faab08af5f0a71351bcd820bfbe3d7c9937bc6927af6bb09f4b505fef9e5663517fbf5dffff9e3f9d6c3f1a23bf5a42fffb30d9e5101fbaa1dcda88efdf7dff6f1defdf6e3ffe8e1fff8e1fff0dc9c4307fff4dcfff4dcffefd19e4815f9aa4effb410974900e9983d602209865537f9eed8fff1d7fbf3dcfff7e0ac846bfca90ff9efd6fdf3d8fdf0ced68222dc8945fdae09974900f8ebcbfeae11f8ecd4fceed1fbe6cbfeeed57527005a1c03f6b118fddec1fce8c55d1808792800f2a032fca901de8b15d37c129c45027721106e280f9d634b883700f9e2c0814b292c1900ffb200fca90dad4900b14804aa4b07471f05582a06662a06091114b45304af5107bc4d06a44c1cffb005ffb305"
private val continueText = "02152604131a0311110311110e1d24031111031111061512021013031111051314031219091217031112031111031111fcfae31b30410410100311112434430412150311119fb3b209111c06111500110707273c09171a081211051111051012102e4a6a7c940d2237031114dce8de687274061113fdf7dd12213416292f4c5359ddecf3e1e7e33c474de5e6d4dde9df04131a505d6319344546575e47544dfff7dd051316f9edd7fbf1e7172838fff9e9607381fffee5718085fff2d5bec0bb06131bfee6c0122c3bb1bab9273945faecd107151efffbd9fcf2cf263646f9e9c802203afffee0798883feefd0dedccf041213f3eac31b2d3716344e324448fcf7d1051316e5e6d6a0b1ab0e2c48f9edc3051e34f9f5d2001a30fff0d4f5edc8000f1613324716293a0013180b1e240a263c04131002141e03172201151e1632480111281f3250001a271937530f325002110e090d0e111d2905111103131304100e02110e05101402101003120f05111d021211061012021019031111031114"
private val goalRainbow = "fedbd7ffded9fddddeffdbdff9dfdefee1ddffe1deffdbd3ffd9d1fcdfdbffdbdbffe2e0fde1e0ffdedcfedfddfedfddffdddcfddedcffe3e0c53614dc340de73b0bf04519ff7544fe8a59ea623ad1320bd43812a23520ffe3e1fedfddffe0dbffdce2ffcec2d94b25fb7d28f78930f28329f88623fc891cfe7c0cfd760bf7720df76d14f75a15b7401effd9c6ffe9e5ffdad5d26c44e4540bffa91efcba2effc637fec72fffc523fdb805ffaf04ffa504ff9803ff8506dc5a0ed98761fcded4e4bd9ccda61be4b40ae0dc18e3e11de0dd1cdfdb1adbd914d8d709d6d406d5ce02d8cb03dcc400d2b104c49d28ecc8b8bfa282a5a91ea6b303a5ce12a5d217a1d3189cd11d98d21e8ecc138cc80e8bc60a91c3089abc069fb209a0a82ee4c7b7e4cdc7327b36269e3029b75124b75e15c07125cd821acb8342de9428c0732dc47372e79932c2532a99332e7237ebd8d1ffdcd6cfc9cb285b5c0192a305a0b42bb6d33bcfe938d4e34ec7cf47d8e937b7c23cb5c8438291447177dac0c9fad1d7"
private val goalIce = "fedfdcfedee1ffdde3ffdedcfedcdbffdcd8fadedafbdfdbfcdfdbfde0d8ffe1dcffddddffdfe0ffdeddfddedcffded9f9dbe3d4dbf593bbdf9acaee96d0f69ad5fd95d3fa9ad4f9a1e2f4a7e6f7afe3f9b2e1fd9fdbf776b1d1d2ddeffedada90b4d69cd1f3bae8ffcceefaa5dfff65bffb3fabf43cb1f680d4ff75cfff41b9f61ea1f1109cf316aaf43dcbfb98bccc64a6d68fd2ff97cfff70c9ff319cec1196f50692f40998f60494ea089aed12a0f610a6fb0da8f807abf330cbff57a5c962bbf30f98f60f90eb0c8fe70b91e80e96ee0b97ef0a96ed099bee0ba1ee1aa6f12bb8fd10aaf40bacf214c3fc23a9dc5bb6ed1294f41394f20c91ee0b92ec0c96ee0a9bee0a9cef069fed07a3ee0fa7f20ba5ed14abf40baef30ebef71eaadf89d3ff2797e3269aef0f9aed0f9def0ca1f10aa3f107a7f304aef906adf408abf60bb0f211b5f20ab6f40ac3fc1dafe070c4e866c9ff2398e80d9aec0ba1ee07a5ef08acf304aff402b8f717b3ec4fa1d96081b44db5dc18bff347d0fe4baed8"
private val goalBow = "ffded9ffded9ffded9ffded9ffded9ffded9ffded9ffded9ffded9ffded9ffded9ffded9ffded9ffded9ffded9ffded9ffdbdbffdddafaddd5ffdcd8fbdedafeddd4fdded9fdded9ffdddbffded7ffded9ffe0deffdedcffdeddffdddaffdadbfcdedcfcdcddffd4d7cf5564eb98a0fcdad9fcd9d5fedfddffdce0fedcdbfedcddffdee2fadadbcb6a75c64257c8737affdbddffd3d4b04451ff8590ff787fcb4f51ffbabaffddd9fbd9d7fbdcd7fde2dbfcdfd7e09194ff778bfd7c8efc6a74f9dcd4b54845f75c58fe9badfb859bf35765ff5c63d85155d65864cf525ade5356fd767df65b63ff8ba0ff8592f95249ffd0cbc73b3cf34f45fe646efc7383fe798aff737df2656eff8fa5ff8198fd6572f56066fe7c84fa7179fe585cf84741f5aca6e63e3efa4637ff524bfc5350fd5552ff5959e7434eff7d90ff7582f75457f94d49ff5756fd504afb4a44f53b2ffdb0aad23934f63f2ffa4437f84436f94336f03a36e53235fb433bf84139ec3934da2f28f5352af84038f63f31f9392e"
private val applePatch = "d6b793d9b38edda27be1946bde7e59df7451d06336e27744dd7041cc6039d97456d97d5fdd9173d3a380d9b794d8b994dc9c78e7774af36d32fa7435fc7438f86d33ef6126ee5f23eb581ff05522fa5329f84c28ef4628db5035d17e62d7ad8adb592cfc601cfe7629fe8b42ff9552ff924bfe8234fe7522ff6c1cfe6017fc5014f84615f03c17e43419d03724c86b52e34b1dfc5918fe651afe6e1eff7322fe7424fe6d1dfe6518ff5e16fd5514fa4714f53f15eb3716e22f17d22d1eb0412ec73f1bf24213fb4b14fd5115fe5515fe5616fd5214fd4d13fc4913f94314f23914ec3414e62f16de2b19c72b1dbe614dc06e50d1391ee93716f23a13f43b11f63c12f83c12f63911f33711ee3312e72e13e12b12da2914d22a1bbb4734ca987cd3af8dc18164c1462ed22f15db2d10e12d12e22c10e12b10de2910da2811d32611cd2713c32e1abb543acb9d7cd4b692d6b994d4b594c69c7ab76e50b24a32bc3925bd2c18ba2613bc2716ba2f1db23e2bb3563fbc8263cda985d5b894d8b893"
private val leafPatch = "d3b691d4b894c3b78aadb7789bb96c97bb6895b96aa0b572a6b67554b2372aa81d67a147c0b686d6b993d6b995d4b691c9ba8d8fb36844b52d33c01d35c61b2fc7171bbf0f19b6102ebb1e1eb40f0ea008239c175aac4192af65c3b98ad4ba9478a75715a61106bc050cc20516c40715c60906be0407b80511b40b0eb0081dc00b1ac30b0ebd060faf0a39a42895ac6a3a902504a80303b80205bf030cc1040bc00503b70304b1030fbe090fc70806c00304bd0205ba0302b40203a4031d841513880a01a30202aa0301b20202b80204ba0302b20303b50305ba0306bd0403bd0202b70101b00101a6020390032779183d882907930701a00302aa0302ad0102ad0201b20103b70302af0101aa0102aa0201a70201a2010390022e7d219da16eada87a608943178712039505019802019b0102a30201a40101a101019a01039502039402078e082e8522929c69d1b792d6ba97ceb59181945b217c19048504028b01019203019004038a070c7b091f7716357923668948b1a77dd2b793d5b893"
private val pearPatch = "d5b893d5b792d6b993d5b890d6b478ddb35ed69e38d38a29cb8320d79835dca855dab077d6b78ed5b995d5b997d5b895d5b893d5b792d7b790dab15cefc326fad92ffbde3ff5cb18f6c311fcbe16f8af15ed9f25dca75dd7b78fd5b895d5b794d3b893d5b485dcb25cf3c623fedd21fee538ffe233ffd514fecc12ffbe0ffeb10efca510ed9819dc9e4dd7b287d5b795d6b27adfac3cf8c61cfedb25fee848feee6cffe958fedd23fed318ffc711feb90cfcab0af79c0aee8e11d68b34d3a877d6a854f2b018ffc410ffd01afed822ffda27ffd823fed218fecc13ffc20ffeb50afca809f69906f18b07e37b11d09150d1a055ea9e14fcad09fdb80cfdbe0dfebf0dfebe0dfeb90afcb509fcac07fba305f99807f38c03ee8105dc7511cb8d51d0ac81c68c43da8614ee9206f79905f89c04f79b04f79803f69403f49002f18901f08204e97a04db7612c48040d0a87ed5b894ceb28dc39b6cc57e31d47816db760ae17907e57706e57605e17307d97009cf7016c3782fc69565cfaf8dd5b793"
private val bowPatch = "ceb18bd1b490ccb391b8af959da28f879b8b7d988c7b97897b988682998795a08aaea88cc0ac8ed3b492d2b28dcfb089d3b794a6a48953857d1e89920f95a60697ac0396ae0295ac0293a90490a60a8c9c167d8635747089907cc6b08ed1b38d9ea38a256c6c047380028395028ba0028da3018ea3018ea4018ea6028da401889c017c8a0369720f5d5d68806ec4ad8c3f706703656a016c7501717f01748402768602778601778601788601798601768201727d026b73036062225f5a9692783c66461d6f64146e6d0c6a6a0f6d6a347c655a805d6a80506780514a7f601a706c0c6a6a136d681c6b5f2f5f43877b4edb9e18daae26caae26bfad27c1a824d8822ce7605aec4150ed3b46e1552fc8961fbea21dc99e1bd8981cdc8c12bc8028847d4e676f337a78278c882c958f30a07f31ba582ed54431cb412caa602d95842f8d842c80712469642a6965399f8763b4a78b617c6d215d58055959035f65045f62145f5629604b205b4b0a5a57025c5e0356590f555245685b938d76c7aa8a"

private val movesTitle = "cc5e1fc46330bf5f2fc55f2fc5602cca6128a6491dbd5c2fc86629ca6127c66227c9662fc9662fc76025c16035aa5224c15725fff9e9bf5e29c86127c56125c96227fdf8e4f5d3baa9521dc66227c65f25c25c1ec1591cc45d22fef7e4f9f3e5ce9f81fffbe9bc5723b0532894451c914418fdf2e06e230393411c8e401a9f431ca85020bd5822af582df8fae4fef7edfdefe27d2a0c8e3f20f8f4d9faf3e0f7efdcfdf6e4b67e5b875437fdfeeef7ebd1fff0d9944e2afff9e1b2745dfef2e4fdf5e0b05529ffe5c8f9f3d9faeddafdf1d7fff3ddb47e628a4e36dcba9ffae7d6ffebd6e8c1a4fff2dba6502de9c7acfff1da8d3a0efdecd2ffeed9fbeeddfdf6dcffefd5b0795b8d4b35c89f83ffe9dbffe6cfebc1a9ebc1a893613e81330cba8b6ffeefd8c7937bfff4dbfee8d1fdeed7ffecd1b4775b8a482ed0a384e1bba4fbf1d68d42238d573b792606a84e1c9d4e25fedcc18c3613c79978d7aa8bd6a98ad1a485a35830773513a96f4a7e2805d4a182a74923efccae8f532eb3521f"

private val rainbowTitle = "8b143ca8103fa913418d1437a8123f974961a91545a91341a81542aa1241841535a2113c97133ba91341aa14428c5666fff6fa97163da4113e753146a0113dcba6aea91343a51342a31641a61340fcf2f3711b3490163da4113ea4113ef9d3defff3f5ffebf0a67181600c24dcb6c1dbbdc5990e379a173f99123b921138faf4f4fff6f7861235721c35c098a3eed7ddfdf1f1fbefeffff0f1570f23fceeeefcf0f0945b6e6f2a3cf8f4f57b0f2ffcf2f1ffedf1861235fbeceffdf1f3fcf4f2ffeceecd97a5ffeef0550d216d2f3edbb3beffebf0ffe3e8fcedf07b0f2ffcecedffeef27f1430ffecf1b9919afcd1dafee8eb6a1029fadbe0580f236f2439dfbac2ffeceef8d5dbffdbe37f1031fde7eaf7e3e55f1025fae7e9fbe7e6f8d4d8ffe3e8bf8d98ffe4e9570e21782a40ffe7eca169767c3e4d5a1021831133fde2e7ffd7e0641229fde2e7fde3e6f9cfdb4c0d1e4f0f204c0719610d24670722550a1f7e12346a0a256b0d288610326223366f0a287a0f2d4e0b1d874254560f21"

private val dartsTitle = "a1163f831434a21442a91340aa1241a71641aa1441aa1442a91340a716418a4a628a455aa91341a61441a61340a5123ca31140fdf4f7fff8fe8b143aa41543a91341a41541a71542a31442a41445dbb5c4d6aeb9a21341a31140a2103da3103c9f123dfff3f3efd1d9fff7f9950f32cba3ae8d485d8322419c4963771232e2cbd1d0b7bd7e0d2bd1b0b9730e2ca10f3c9e133cfbf1f25b0e20fdefef9f576bffe3e9feeff4bb8190fcf0f0f3dce4faf2f0f8f2f2ffeff2fcf0f0f9f0f39f103c981439fceced680e27ffedf3551223ffeaf1fdedeeb87a87f8eaea56071dddb3bfd9b1bcffe6edffe3e8540b1c9c113b971038fee8eb714554fdeaecfde8efe7b9c4ffe3e9b27886ffe9ec850e2eeab7c8e1b2bc630b24e1abb8fbe4ec98113a931135ffe4e9ffe6ebba8396ffe0e7ffe5ebfce1e6b57786ffe1e7941139ecbac5deb0bdffdfecffebefffe6ea9310388f103960182c630f26741130660e265205195315245c081f4a091d910f3b5d0b22580f23610c239a55675d0b22910e36"

private val ownedOne = "0092f1009ffd009dfe009cff0294f74279af695f77b35645ec572cf05f30ef5028e7452cd03435d1354bcc374bcc374b009afe009aff0097fb3d75b0ff764ffd7f4dfa7242ff6d41f26947891402a8341de95e47fd8050ff7c46df3118cd32380496ff0f8be36e4253f04f23fa632afc602fae3019a9665efff2e9f7f8f2fbf8efad635afd6029fd612efe7644e83e0d018dfc574b63e9411cff5f28ff5420f4522b76130dffebe2fde6e0faf9e7fcefe7a6564fff5317ff5317fd5b1dff65321981e2b32716fa4412fc4b08ff4907ff4a09ff460bfb5025872017fdf0e8fbf1e79f4d42ff490aff4908ff4908ff4d13136fd2872b3ae82f01ff4106ff3d00ff3e04ff4100f444128e2c21fff0e9f8efe69e453ffc4302fe4004fd4401fe44070258c9293d86961b16d32000ff3d00fb3b00fa3b04ee3f148c0700761914791d1e870900fa3b04fa3c00f0370bce1f029421409c2135951931991719c41a01ee340bf83d0afb3a03f23500ee3700f73900f43902e22c04ca1800a91a12a11b26"

private val ownedTwo = "009dfe019dff019eff049afb3282c7646883bc5449eb5b26f55e2ff35731df432dd7362ccf3744cb354ed0384fd0384f009cfd0696f73f71acc04d38fe8b5fff7250da5439921a09830900921906ef684bff734ffb733fe83f18ca333ccb374d0a8fee843a47eb5b29fc6c37e8502bf9ded3f6f9f0f6f7f1fbf7eefbf6f0f5f4f2b47f71fe6136fb6f3eeb3f11cd29275a6593e54219fe622fff5b1ffe592c6e0800d69790682218702927fff9f7fff6edffebeafe5625fe5a27ff6c33dc2a04603553ff4b16fe4c10fc480bff450ac834169e5b4bf7f0eaf7f0eafbeee580231ec12911fd4708ff4609fa4e0ef13809652e58e93400ff4605ff3e00d43a16fae7e1f8f0e5f8f0e5f5f1e5f7ede4f9e7e7ffe2e5fb4408ff4208ff4a11da28041b439aa31c16d72100fa3b04d82e0baa655eae756cb07672af7573af7470ad7371aa696df03c01fc3c0bcc1d02aa1614952032901d2c98130eb01501e92e05ec4018e93e13e83d11e4390de6390feb3e14e53c11c31a00ac1b0aa0202fb72e3e"

private val boosterBombBlue = "05d1f600c3fd10c2f23ab5bd09c4fb01c2fd03c1fd00c3ff00c3ff01c3ff00c2ff02c2ff01c3ff01c3ff00c0fe01c4fe00bffff6b53dffdc3ff4ad17ffd534ffe546d3b56d7c7ea57e81ac75799e255d8c00c0ff00bdff00bdff03bcff00bdff00b8fe03b1f81172a58e8cb3474866744938685163797c9d8486ac3a3657353453474364505278277e9200b6ff00b7fd00b1fd00b1ff175c86595c7f66668a56567841405f3b3b573939555e5e845f5e805250773e4363b88a4e58877704b5ff01adff0ca4ed6f72958a8cb29b9ebdaeaeca989bbe8487aa7d7da3656589565978524c70f2bd4de77707e18e2e01adff00a7ff9dbd8c595a788385aca6a6c2b9bacf9492b7777b9e6e6c9180724dfac134f8970ae5800ae1740b5d4f4203a8ff00a3ff178ac3f29b16fdb719fec923fdcd21ffc21afbbb13fcb211f59d08ec860adb790e4830302b2e4d0491e303a2fd029cfe05a0fd0f84c7a97b3df48c0ff08f0cf18b0dcf7b25be72365a415447415d383a513838540f7abe019eff029cfe"

private val boosterBombGreen = "2fde0713d40031c2052ec30504d20505d10001d20402d20402d10003d10205d00205d00203d10202d20203d2000cd70126b400f8b92efac527fed339ebba1fffe343c8b6628085a5797c9b7275961cb62204cf0301cc0101cc0002cb0101cc0101c50100b0007a969a63658c432d39734837684f627c7ea47173993430493d3c5b474366515674338d1100c60100c60101c00003b605474c6a6464885d5d7f56567a4241613b3a593837575d5d7f56537e5151753e4066bd8b565b8c0000c30101bb003768557c7fa29494b8a6a7c3abacc89a9dc08588ab7174975e5e8452547a554e70f4ba4fe87906de902100bc0201af0054504774729a9696bab7b7d3bdbdd79894b579799d676374ebc86af7aa10f19b0ae9840ede76075e512701b40000b0059d8811f8a517fdc319fdce20fdce1efdc41bffba14fca90ff09307e67d08df7a104d2f2f2a2e49049c0b00b20100ab0501aa092f580cea8819f48d0af48f0dee8b0cd4802a93562a474163413c5a3d3954353a5008821300ab0502a806"

private val boosterRainbowBlue = "0acff900cbf401c4fc02c5ff00bfff01bdfc2aaab5fcdb10fcdf17fbda11549a7809c1f300c4ff02c2ff02c2ff01c4fe00c0ff02c0fe02befe19b4ea645d868a7ea6746f97fbc436fcac00fabf1952507858548749426c1299c901bdfd00bdff01b7ff03b8ff655e886d6a97645a75885387f6c5c1ff94b4ee79a3fd89dee190dfedb6f04821564d406b45406905b4f700affe07396c64618e4a2d4bdea37bffae68ffcac2fff4fafecfe1f896e3e657e4ec45eaae48b55a2f743d3b6314366405a6f73c385d504973805775ffc13cffae29fdd1a2ffbc9ff8ab7fcfb28688bdcf76bbe4a087ef8951be3b3561373e6c03a3fb2b3968454069604764edcb2beecb0df1cc0afcc304edcd08c4da3a89f5d538d9e34dcafa67488c3a315c2d3a67049bf4d4a62cfdc300fec303ffef68e9f1b6a9d478a2dc2f3ad14e10ceb58ffbfe72cccdfff1a7fcbd00fb9b06e5a426009dfe0797eef6a0196632033c3f6a3730662b2b4d5a6ba37785d05b77cb5059907980aa2e326255261eff8e0d0d8bdf"

private val boosterRainbowGreen = "21d9000ad5000ad10202d00311cd0637b307feda12fdde12f7d71069a10800d30000d30501d10301d10100ce0016d70402cd0200cd061c4e31b5abd06665915a5281e8c247f4b400f8c9175d487160507d59527e293b3d01c50000cd0000cc0000ca06645c81726b95665172c69fb2f9c2bfff9cbaea76a5ff84dbde8bdb723c7a4b235549426b433c6606bf0900c6000a4122605f8b442f4edea87cffa982ffcac0fffbfffccbe1f595dce658e2e74bedb74fbe562b733e3961193b2b03c1053c3b5b47446f806087fbbf23fdc23afec05bffaf5df9b143c3c04d6fc8c459c3ea7ba6f59756ca39305f3c426607b20b18391e453f3ff7e873ecdb65f2d20df0d91bf2cf03e8d00ac3e45948e1c55adce98ce6eef2de8742373334353004b503d6a815fec202ffc205ffea6abddcb0a6d57797dc2940cf4f0fcab591f8fdd0ebf2fff0a8fdc101faa100e8a61405ac060298127c83113e20223738703e3d7637376d292353262255262159302e6032386c323369372325ab7312019f0d019913"

private val boosterDynamiteBlue = "04d5fe00c9fd01c5ff04c1ff00c5ff01c3ff02c2ff01c1ff00c2ff01c3ff03bffc00c5f800c2fc02c1f800c4ff00c4fe01c1ff00c0fe16b6eafa9344f3610efd8338c98348f46c2ef36729d2972fffef66fcef41f7c413aba34e06bcfd00bbfe01b7ff00baff57606fff4b04fc3f05e34805fb8525ff8019f87f0affd437f0801ed73b0a8f5f550cb1f504bafc00b6ff01b1fd04aefcd28b6fff4e02e93002fe5504ffbd62fbb61dffca11fdc01aff8e27ff8f2dfdb815e56e06db7f3e01b1ff02adff1092d0d0d6e6cf7f66d22600fe5301fa6d13ff5400fd4d01eb4400ec4300c62200e83306dd31039a432802abfc01a7fd43536ae1dfecd7d8eddcd9eae06f2dfc701bf54603eb3e02da2d03ab1a00b22104e22400b64026059cef00a8ff079bf3e45010f44601cb2e05e5e8efe1eaf1c4c9dfa6afce99a3c7898eb88e93bb9398c2a5aac70a81c502a3fe00a3ff009dfc088aea683838fb570fff7518fe6714d53e11a3656ab67e87ad8494b47e8b944d492871a8039af5019efb009dfe"

private val boosterDynamiteGreen = "2ddc0510d60309d30106d20000d40000d40002d20002d20203d10204d00005d00403d00500d20005cf0001d1010ad60101cf0002d00189780eff8735f2711dfe842fc48222f46b23dc6c16faf158fef05bfeef3ef1c80eaca61e04cb0001ca0001c50106bd01f4580dfe4705ee3b03e04902fe8a27fe7f18f7ae23ffbb26c63500d63c0a8b60010abe0302c60200c60100bf0091caa1f04e00fd4505e53001fa5708ffb961f3b719fbc906f5912ffc821ff8912affc11be46902de802804be0103bc07dadce8efe3e3d0320bf84908ff5402fa6e16ff5601f44904ee4504db3a03c62300e63201dd31019c430705b90005ac04ebbdbddfe1f0dbd9eeffe4d0e97135ff701af84503e13301d02c09a71b04b31f01e12404b8460800aa0300b701435600ff4604ea3d03de8871eaebf0e0e7edc5ccdea4adca9294bb8793bb9194bf9597bea6b2cc098a1400b00300b00305a5072a6305bf3600ff6209f88220fc6a15d43c13a86668b5838eb488978d515b974c4921740a00aa0300ab0400a906"

private val boosterCheck = "02a80600ab0500aa0902a80600a50b03a106019f020ba6041bb10722bd0921ad193e8819964534c7384ace364bce364b02a60902a80a00a008029c084ad7285de51f4bdd1837dd1133dc0d30dc0a31e1123cde1167e42462db343e791faf423d00a509049e0a008e0818b10719d30302d00100cb0000c90101cb0305c90300c70010b4171cb9121ed5075aea33079503009c0a03850900a20009cd0907b30f25752c317b300f9c1209c50c0eb9137fa782f4f3f1f5fbef42904409c7011ddb1702940d018a0903b10400b602005403edf4e4f6f3ecf0f2e7f6f4e8f8f6eaf5f0ece9f4e3007b0600b00700b30200ba01027a10036f0c00940e05b00c03a70a067f0e357135f3f6effaf0e7eff0e04f835303780603a70802a80809a30502ad090263120c4d1307641300860a01a207029f0a00a108069e0e0d961409951200a10e049e0a01a10d00a308009e0a0c7b128f2434a01f358c213146361d017a1000960d029f10009e09009d08029e0c039c0c019d0b068d14007f121955196b2c23"

private val boosterInfinity = "0b950a03a50401a90c05a60b029c0601a1030daf0422ba051cb0022a97185c7321804e2bd2344bcf374ccf374ccf374c01a6ac0c9e9b028d3015b20b4ce31841dd0f34de0c30dd0f2edf0b34dc0d43e01354dd1b1cae0b794c2bc53849cc374a0b96b300922049ea2c25d90416bd1713b41809c50e02c60003d10405c40517b61b16be1326d4013ac61f33781b9a4540008d2423d62303c20009960cfbf4eaf8f3eff6f6eccce2cb4b744af3ffeaf9f6edf5f7ea1164160dc70a16bf0c346f1b00960d00bb0a0bab0b106814b3d2b050874dd9ecceeaf3e2f4f7eeeefce361945c84ab7fc8e3c40dab1007b70a1a811804892003a80e01a80308a5104b865072a67622641d0067040c8b1a175e18639967538f59038e0d03b00907a0101b6e1c005761047a2200961001a60a0aa30a00a20801a10905a20b00a10701a00601a60e00a20906a00c008d0a1c6b1c73392e2755b3264564095725027615019c10009c09009d03009c0b029b0b019d0c069d120698130174152f3f1b963137ba3145"

private val homeStar = "63b0a85a7161817f73f7f7ffd9e6f7b5c6e2897a59ffec36ffe931ffb80ef1ac2d8f7e6e7e8ca98793ab8894ac8d97b0e2f4ffe2eafdd4e6fcbed4fb9cb3d38d7f4effec49fdf343ffee58f9bf15fbb100f9a811ea8a34ec8c35e88c37e98a369b8a76caa54cfbd74ffde64bfde52bffe22ffded36fef769fff293f6c82affc20ffcc60efcc513ffc212ffba1afbab20e5b030fbcd18fada23ffe83efdec3cfae443fae52afff256fff597f6d138ffdc27fbdc22ffcd21ffc313feb109ffa904a8bba79c8152d07910fda505f8c51cffe139feed6bfdd456f39d0af8b204fbcf18ffd426f28e04f68306f88518c55c09bab690acae87949a76d7c348fee147ffe95ffecc49fd9300f89901feac08fbab00ffc013ffc614fbaa13b55a09cf7330b0b189acaf90808c68fdd349ffe150f4a417ff9505ff870dfa8f05ffac04ffac04fda305fec10effb612db7a07d9742c8ea98859a99e4b7871f9ce4bfd9c0dfd8e0bf98113da6112a45417cc640feb8310ff9a12fc9508ff9f0ace670a8f3f1a"

private val homeCoin = "959796eef1fadee3f7d1c9befff678fdf346fbf336fbeb34ffe62fffe22fffe92bfee02affe33dc39f3f978b8b8191aabec8d4bfc7d2a18e42fff468ffcf2de78a00ed790aee810cee8f0ff69c10ec8100eb7d02ffc51cfbd71fffd123e89a1cc3a372f7d13effec39ffe934fba504f7b811f5d149fff359fbf235fcf135feea3de6ab13feaa0af4ae0effd11fffcd1cb8831dfedd36ffe222fabf19f4b60bfff04cfeee36ffec36dd9608e78c00e98c09f5ac0ffcb908f39b03ffca31fdc816c78122ffd427fdd923ffd936ffb617f4b917ffe72efbe226fbe225fee123fddc2fe2a902ffb605ec9900ffde3eefc822ab8254f29f1ffbcc1cffd828eea700ffb60bfba615e29200ffd92cffdc28ed9102ee8b00f9a504e4e85d45a90851e221a29e8395642ae98f17ffc01dffda37ffe64df6c022e89b00f29c0bef9e07db9400f8b823edd03614a1040bb50a5bb261afa989a49f829a8f718b5b2dfe9f0fffb70dfeba0dffbc13ffbb0effba16ffba07ffb90bdea0170c950906a709007905"

private val goalBox = "fdd5d3ffdad7ffded9ffdddbffdedcffe1dffee2defee1ddffdfe2fee0e0fce0ddfde1ddfee0defededffde0e4fddfddfed6d4ffdad7ffded9ffdfdae6c88af4d94afdd929fad524fcd123fed11efed018fdd013fecf0fffd10affcf11fdcb1cffd9d6fedcdbfedcdaf2c9a9ffce29fdcd0bf9be0ceea50aeea50beea40df2a813f4aa15f2a90fe8a70bffce1afac20dffdcd7ffddd9ffdddbefc4a4ffd028ffd511ffc320ab5c00a75700b56100ad5300b35f00ab5600ba6f00ffd419ffc50afbdae19ba6b880d6f146c5f03ec2f23fc4f137beed31bbea30beee2ebcec28bcec2dc1f145c1dde5a000fec919ffc40ecadbef58bde91ca9de21b7f221bbef21b8f11bb6ef1bb7e81aaeea1aaeea1eafe61cade623b3e8d8a00dffc50cfdc0108fabc135bdf122b7f10165a00e6ca2075c930c69a40463990a5c8c0e6fa6127ab125b7f220b6e8c9a024fbc30cfec0138fa5bc31b4e826bcf11395cf2bbaf41b9bd82abcf827bef728b0e421b7ec1298cd1ab3f621b4eac49722fbbd0afabc07"

private val goalOwl = "fedfddffe0deffe0deffe0deffe0deffdfe2fadeddfedfddffe1dcffe1dffee0e2ffe2e0ffe0deffdedcffdedcffdedcffddddffdedcffdedcffdfdaffdedcffe0e4f4d2c8ae6441ba602c92441ea159319b55337a4535ffdedcffdedcffdedcffded9ffded9ffded9fedfdcffded7ffe5ddb68372924b2dc76f41b35b2ba14923722b0d81432cffdedcffdddbffdddbffded9ffdddcffdddcfcdddafddbd28e472bb36439bf6a4bb55d35be6b43ac5a2bad5b36a9603de4baaefddedcffdfe1ffded9feddd4fedcda905945a95b343d120bfff7f5fff9f9b17455bf714da58a77fefffbf8fdf9a05d4a854f35ecc4b8ffded9fcdfdbffdfdd8e4b309f5633fff9f6fafefd807f7aeed2c4a7735bb2a89f3d3437fff8fb6f3a28955237724333feddd8fedbd9fad7d3944b2ba06440efebecd4d8e30c1c3536241aa573521c1d2f12203d252d389a7461a45e4483462affdcdafed5d17a3e24a35d39cfa180f8eadde1cebdd1b258ffd531fcd02ff8cd43d0ad51d4bca4f0d2c7bc896c935033"

private val goalBone = "ffd7d5ffdad7ffdfdaffded9ffded9ffded9ffded9fdded9ffded7ffd9c5f9c7a6ffd4b6ffdfd2ffded9ffded9ffded9ffd7d5ffd9d6ffded9ffded9ffdddbffdddcffdddefadbd8ee7e1aff901cff9824ff921fff8e24ffe1ceffe2e0fcdddbffd7d5ffdad7feddd8ffded9feddd8fddedbfddddeffe0e1fb8c20ff9c25ff9b25ff9b23fe9a20fe9424ed8b2aab540fffd7d5ffdad7feddd8ffded9fdded9ffdddcfeddd8ffd8c1fc9725ff9a24ff9d28fd9c27fc9b26ff9b29ff9829eb8020ffd7d7ffd9dafedcdafedbd7feddd8f2ba99d4761eff9422fe9e25ffa02afea02cffa234f89327fd9427ee801fc6560effd9d8ffdad9ffdbd2f7bea0d19e6fdd781efe9424faa025fe9f27ffa12dfea432f99526db6c12d15f09b64500a93c03ffd0c0ae5f1cf79125fd9f2eff9d23fe9f2bff9f2effa02affa53afc952cdb6d16ac40029f3d10b64e11a6450e833004f6b692d97517fd9826ffaa36ffa634ffa431ffa12dffa22ed06209a339079f3e148c311c8d4752fec5ce975f6883565b"

private val goalFish = "ffded9ffded9ffded9ffded9ffded9ffdddafedcdafee0e2fbddddf7dbdaffe1dffbdcd7fcdedefddcd7ffded9ffded9ffded9ffdbdbfeddd8fcdadbf1dde65b72c04569e33e70f74865f15b59ad8f6976d77b32e5791ec6641df0ad90ffded5ffded9ffdfd9fbdcdaa09dd2426ded336afb4966de94676aff9f10fec224dfbb67fff2dbefe6d5dc9940ffac24f48206ffded9feddd8fddedb3e4ca43968fe436af5845977f68a1effb50ef6bf2effedc4f6f0e0ada79bfbcd8fffae29fc8b13ffded9ffdfdefedcda4062d04270f98c6779f58e15ffa612febb14ffc123deb247f0d29eb4a07be4a62fffae19fb870cffded9fcdddbfddad63c63cc4a69f5c07555fc980fffa410fbb30ff9b60dffbf16e7ac34d09b35ffb81cfa9a07f67613ffded9fcdbd4fbdad53e56b84c68e5e07e33fe8c10ff9308ff9209fb8902ff8f0dff950bfe940cfb7907f86e13d8712efdded9ffdad7a49ccb507aff4361db846f82b89e9fcfab9bf56908ef670fee6b11e86714ec6c25b5493fee919c7b434c"

private val goalTick = "ffa332fd902bd5630dd5630db93e02a63d0e8e401c8a5d578a5d57905956966964d4a9a3f2c4c7f2c4c7ffe1dcffe2dafe9c2dca6610a33a01a33a01a63c1583371de1afa4e9cfd2e9cfd2ebcdcbf3ccc7d6c6a467913f67913f8f9d6cf7dccbfea63ce38d3863510f63510f71a04f567f33ebe3bcfee1d3fee1d3f5f0d04d8a2b74ce3966c90e66c90e6ac31b39841dfa9e3b84821db1ea7fb1ea7f90d9416dcb2c4d8427edeacbedeacb53832d72d23d65c71a60c40960c40953b1121e6916e0822a55981583dd2e83dd2e74d90f65cf0d55b21b3e85253e852564c42f5bc71154c90950c00650c00612711343663c9a3c002d6003329d00329d006ad00a60cb035ec40068c82068c8205cc2065cc0084ebb101f85061f85066f735aecd3ce8d4218c79a87a2a07aa2a07a23680b379e1154c30c5fc5095fc50952b61534931d1d5612b9b19cb9b19cfbd8d2fddad6d2aca1f2d0cef1d0c9f1d0c9b4b5951f58112b8a0c47b11d47b11d1e7c0c1c531aa7a896fcdbd2fcdbd2ffd8d3ffd9d6"

private val dartPlusPatch = "ce2800a82a0266490066490035980798f66288f34383f44283f44290fa5a6ce142319012cdb77dcdb77dce7162d94d5a58520641bc2546db1d46db1d25da032fc5254991476598536598530d78101ed70d2cdd0961e63761e6373d8a1a9d5d44138d0025e2120fd1000fd10002cc000a7610f6fff3fbfcf7fbfcf78ac59509ba1200cf0011d50511d50533dd242d6c1311ce0f0bb810569254569254f5fff0f9fff1f0f0e8f6f2e9f6f2e9fafaf0f5f9ead1f7d2088a0e088a0e00c20113c31801bd0610a913d3fbc9d3fbc9f7f2eefdf4edf6f3eafbf4ecfbf4ecfff1eef7efe4e6fae1006f01006f0107ba090ab10b00a80d00a70c008009008009005700184618f0f1e1f2f0e3f2f0e398bc98004e060065060f9f1b0f9f1b03ac0b0597120b881302ad0f0ba50f0ba50f02a6110a620ee5f2d8ecf1dbecf1db8dbc880e9a1503a40900a30600a30609a21413751273562c156413007e10007e10069917069d1002860c02820b02820b069612009c0d009215017512017512314719943b3d"

private val owlHouseCell = "d0b08aceb08aceb68ad6b999d4bb93d6b999deb889e1a332e4a227e0a652dab589d7b693d5b89ad5b991d3b38dc0aa92cbaf88dab78de2bc8df1ad28f7b516ffd616ffe019fdd408ffd109fecf07ffd10bfcad08fda50fd29447e6b781d4b694dd9f26ffd912fdd305fecf03ffd004fec80cffbd15b53704ab1b10e07115ffb40efec804ffc602fdc204fec806ffc614c88b38ffb21ce38720bc1a18dd2523d35546ffe0b1f8c99bf6cb9ef2cc9df5d9aac1291bd225219d2604da7614ffb720ccb48eab2526d92026ff262eed302efdcd9da968428c382d8f3b308632287b2612ffd0a2b9301edf2121bf2722e4baa4d3b092ae3930de2128f42434f32e38fecea0f8c590953525933128843318c49962ffbb9fc82b26dd2024c5292ad8b595d3b38dbe382fdb2027fd202ffc3039f52a2ed1241ef8aa86ffc89de58a6bc22921e9242bea252cdb2325c22d29e6b493d3a583d92129f32635ec3b41fa4d4fefc3a0edd2a5f1dcadf2dcadecd0a1dfc092e0534aef4246e2272ed6312fbe5849"

private val purpleLockCell = "d0b290ceb283d3b092d5b59cd9b6a0d2aba4d0a8a8cfa1abd0a0b0d3a3afd0a5acd5b1a3d7b4a1d9b59bd5b398d0b28ec8ac876f2c7c8c3bbc9744c89744c8953fc4943ec5913bc0913cbe8e38bd8d37be8a34bb8933ba8731b8802fb0ad7fa3cdaf8d6f2f7bc16beac262eac364e6c364e6bd5de2bd5ceabc5aefba58edb756e3b753e7b653e4b351e2a448d7ad809fcdae8f7b29959847bdea87ffe385e6e9ad01f4bc11b97196d571f8d2976fffd820fcce33b56a81ac51dc8839b9612a61cdad96ad5aceba66dfb659ceb6608decaf00ffc50cfdcf22fdcd13fac521ffca1cffbc0bfebd3b9538bd8838b57b349cd7ae9a8636b1953ec1973dc1a35469fdb302fdb400d27937ac552ade9256f9ae17f7ac00fca73a8332b27f2dab7333a5d1af938837af8a38b48735b18837afa34e65d97a36f69d39732555f39521f9962e7724587f319f7e2fa67628a0783390d0aa83f39100ffa701fcb201f9b70bfbbd2cf1b727f8bd35fabe42fcbe35fabc2bfab327feb413f9ae00f8a000d56b07"

private val purpleCrateCell = "cbac8fc2a59d8e77c9ac92ffaa8efca58afba58afbaa90fea78dfba388fda186fb9f84f9997df69977f29576eda2869ccdafad8873eca595f79a86f99480f1a090fda08fffa08fff9f8efe9e8bfe9986fc9782f99b82ff836ae9937dfc6b49d4c9ada96647d3977efe8f76de917bdf957cfe957cfe947aff9379fe9379ff937cff957bff9d80ff947cde987cf56042c8caafa47a5fe4856df98b70fd8d72fd8f74ff8e73ff8e71ff8e73ff8f72ff8e71ff8e71ff8e73fe8d6dfc8c6cfd5a43b7c9aea3876df29885f89e87fc9c85fa9d86fb9b86fb9886fc9885fb9781fd9781fd9482fc9d85ff9882ff937cfe7052d6c7afa5836cf09a82fed1c1deac9ab09980ff987fff947aff9278fd9379ff9379ff947aff694cc2a795a58267b85c44bcccb1a67c63e38c6ffb8e71ff8a6dfd8e6eff8c6cfe8d6dff8d6dff8c6cfb8d6dfc8e6efd8b70fd8867fc8868fa674ccfc4aa9b5645af6044cc654ad5654ad9674bd3664bd06749cf6749cf654bd0664cd1644acf624ad26349ce634acc533bad"


private val purpleGrapeCell = "264c59b7a786c4aa89cdb088d1b58eccaf8dd8b58bd4b78fd2b99ac3bb97d3b89bd0af8cd3b38cd0b48cd1b590d4b390a59e8ed4b28dd6b690cab48fd2b593a69bac2f737c0fa67b18ab8126b6852cb4901eab88178376d6bba8d4b692d5b994b09d7fd3b18ed0b48f664ba87c5cff8e78ff8a73ff4658ba4868b55f69da3558aa5145cb7666fa6c4cf5643de4cbb29eb1a082d2b18ecdad9e6739e26b3df56d46ef613ee27860ff7764fe7661fa7356fe6044e45334d76040e1603ae5623d8db3a491cdb39855316f7750f97a55fd8265ff8b74ff694fe85b3cdf5d3fdd664ddf8168ff7a5afd5c38e06640ed5f38e1a49c85cbae8cbc9e945d30e35e34de714df77352fb704cf46a47ec6c4bf07057f97051f56945ed6039e05733df582da39b998aceb388d0b28e684b835b2fca5933d65b2fda5c31d85b30d85f34dc6032db5d2fd85a2ed95c34d55b2fc0ddc2ad898b80d1b18ad3b58fd1b792c8b08e83657d5433785932cd5930d65a2cd75a2cd5542fa357368fac9186cbb38fd5b69a"


private val goalDigitTemplates=listOf(
Pair(1, "000011110111111111111111011111110000111100001110000011100000011000001110000011100000111000000100"),
Pair(0, "001111000111111001111110010000100100001111000011110000110100001001000010010001100111111000011000"),
Pair(1, "000111100111111111111111011111110000011100000110000011110000111000001110000011100000110000001100"),
Pair(2, "111111101111111100001111000011110000111000001110001111000011100001110000111100001111000011111110"),
Pair(5, "111111011111111011100000011000001110000001111110000111100000011100000001100000111111111110100011"),
Pair(4, "010000000110001001000010011001100111111101111111000001100000001000000010000000001000000010000000"),
Pair(4, "100000001100110011001100000011000000110001111110011111110000110000000100000011000000010000000000"),
Pair(7, "111111100000011000000110000001100001110000011000000100000000000000000000000000000000000000000000"),
)

private val armPatchNew = "0c66bc34252236281b572d15461a0dab2800ff4812fe4e15fe5214fd5315fe5512fb662479140a3d211e2f11131f0b0c0471f20172ea0374eaab4338fa3a09eba081f2e3ceefe8d6f5e9d9fff7e3fff4dcf42f0cff5112ff7e4bfb422e28110b0387f6005bda0049b60074d90a74beffe067ec861aff3c02fe671efbb39bf8ebdaffe9d9fd460afd5318ef3e1ce444360780f5c043416652771a72d3e99811fc9202ff9205df2e02ff3602dd3e20fdede0fce9daff4306fd4f1cd22401c3301ce0320dff5a22f0c5ccd8c7cfb42402b62101bc2200e52f00e9330bfeeae9fbe8e2f03f13fc3c0bd12b05c62b00590f06b83114ff3503ba350acbbec7cabdc7cbc2c7d8cfd2f8e7d7f7e2dfe67064fc3804fc3605c62400c727039b1d0449281557472dc23114f83300ff3400fc4003fd460aff4502ff3502fe3501e63104c22600c72906c7301b5132204825113b1d1263473164442d554128673d24cb331bcc2610c5250dc6260cd22a0fc1301f6e2a136d52375b432b473022371a12261110"

private data class FishStagePattern(val label:String,val ordinal:Int,val cols:Int,val rows:Int,val board:String,val crop:String)
private val fishStages=listOf(
FishStagePattern("fish_locked",5,2,2,"c9ac8cd7b9934d72da5377e95574e95576e95177e65175e55276e65074e45273e45074e45173e14c72dd4e6fe0d4b795cdaf895e649e6a7cc85072dd4e74e34e72e24e72e24d73e24e72e24d71e14d71e14d71e14d71e15a70e0a171654e4b76c9af945c61b3fea515ec7c265377e55175e55074e24d6be74c6ae44c6ae44c6ae44260dc5071e2f77c1cfea314585eaac5afa2607be4ffa214ea7d2b5273e4506ee84c6ae44f6de74e6ce64b69e3617df84664e05172e3f87d1ffea316546dcac0aea2c06f52fda216e37b245f83f15e80ee506ee6506ee64f6de74f6de74f6de75276e64f73e5f57e24ffa119d8712fcdad87a45b6e6183ef6581ec5d82ec5e83ee5d82ed5d81ef5a7eee5a7eec577be95478e85177e65273e65178df90556bcdac8bd8bb993a5cc85f81ef6286f65f83f35b7fef5c80f05b7fef5a7eee5a7eee5a7eec5a7eee557ae53759c5a18f81ccb089d4bb9247568f3d5ec93a5cc03555b83658ba3b5dc93c5ecc3e5ecb2e50b13652b33253b23e59cc3f56a2d6ba95","116e761c65741963701c64731a646f1c626a1c626e1e5f711d616e1d616e1c66731c64721a627118647119666e1c6171535f5fd4b586546ae15776e2587ae8597deb587eed5579e95278e5547ae75579e95276e45478e85272e9616894d7b993605d54cc7935fe9613fc85054d76e84f73e14e72e05174e84867e44c70e24d71e14c70e0686ba2fd9c11e97623d7bb93394b4d617ce3fe9714f9841b607cea4b68dd5d7af24e6ce64e6ce6617df84f6be64b68e6766792ff9b198b5d604148962a454e796797fd9115f9891d6280ee5c81ec516ee45471e7506ee64f6de74e71e75076e36f67a0ff9e1cf37924455183565950e3b1985f84ef5c7ae85c81eb5d82ec5d82ec5e80ec5d7feb5b7de9547ae75177e44f75e24f75e24b62cad6b5965d6059d7b6934d559d3654b6304dab2f47a73048aa334daa324eb12e4cac2d45a52c46a32b4eaa3155b5998c7cd7b993146c782d5557a09b88a39384a2917f918f826d79795f726e566c6a586b696d7a73918986a392827b868266727254696e"),
FishStagePattern("fish_closed",4,2,2,"c7b392d7bb965672dd5675e95278e55177e65478e85277e95475e85276e85175e55175e75074e25274e05274e0c9b594cdb0925a6592597deb4f73e34f73e34f73e34f73e34e72e24e72e24c70e04d71e14d71e14c70e04e74e35074e4454e85c8aa925f7aed567ae85377e55377e75276e45375e34c6ae64c6ae44e6ae5526be94563dd4e72e04d71e14e74e35071e2c0aa9f6181f2587cea587de84e72e2506eea506ee84f6de74d6be54e6ce6617ff94967e14f70e34e72e24f73e35273e4c4ac945779e75a7eec5e82f05d81ef6081f4516fe7516fe74f6de74f6de74e6ce45276e85175e54d73e25076e5496adbd1b58e6467945e80ee5d82ed5d82ed5d82ed5d82ed5d81ef5b7fed5a7eec567ae85478e85076e55076e55276e6374284cbad8bd0b3913656c35b7fed6387f56185f35e82f05e82f25d81f15b7fef5b7fed5c80ee5a7eec5377e74161cea09287cbab85d4b98e4b5e993b5bca385abe3556b73654b6375dc83c5ecc3d5dcc3451b73450b13855b93a5ac93b52a0d3b792","1a6c771e6e79176a721969741565701c6a761767721a6a751b6d791a66731868731c6c771769741a6c77186c761767721e66725a6465d0b290d1b38fc4b4bea694a2817d8b6d698a6b668e716690776d88968a98bda9b2d1b397d2b28bcfb18f1f5466c9aa8d5774da5278e55175e54f73e34e72e24b73e24e72e24c70e04d71e34d71e14f6fde486cdc4d6ad2d7b9931e5365c1afab5c80f24a70db5478e65377e55276e44f6de94c6ae44e6ae7536fec4763e04c72e1496ddd4a75de444b991c4f60baa7a95c80ee5276e45c81eb6383f4516fe7506ee84f6de74e6ce64f6de94d6be34f73e34b6fdf5076e1444a941d5566cdad845a7adf547be45d82ec5d82ec5d82ec5f81ed5d81f35b7de9547ae75377e75076e3496fdc5170dcd7ba981b5465c6ac89c5aea63658c4587cec6488f86084f46084f45d81ef5d81f35c80f25d81ef5074e43a5bc6535375d7b9951e646ec5aa8dd1b792a896824b54997a75797a71863e52a8405ab74157ac7f7b898c8388585fa38e848cd2b492d6b592"),
FishStagePattern("fish_open",3,2,2,"ceb08cceb3964f67c7577ce74d72dd4f70d94e6fda4d6fda4c6ed94b6ed6486ad54f71dc5271db5474e15465b7d8ba94ceae87666b95687ec9a3aae0d6dcfcd4ddfcd1d6febbc8ea3f57bbbec9f6d6dbf8dbe0ffdadffdaebbef3b50adb0a2afcfb0915a6fcca9b9f4bdc9f9ddcfc6dcd9ead2c9c28c99d0324a94cddbffddd2cedacfc9cecad9cec1bb596bb7646e9fd3b28f5c70cfa9b9f5c3d2f9c6d4fbc4d0f8aabaed95a5e045589dd3e0ffd0dcffc5d3f8a8bbe6c1d0f97f90d5595f99cfaf895c71ceb4bffdd2dbf8dbdceedfe5f5e1dbe9989fd54959a6d6e1ffdaddece3e4e9dedbeed8cbd27a8dd1535b99cfad884958b3a4b3f4d0d6f0eef0fce2dfeadddcee91a2ea3a519fd0dafef4f3fbe6e4efe2dff0b3bdf25269b5807a84ccb08bcdb29d516fd14e71d54d70d65275db4868cb4965c64a64c55b72d25574cf5775d75072d65075df405dc5b59b80ccaf87d8bc973953a03b5cd0375ac23354b33456b83b5dc93c5eca3d5dca3751ae3553ab3757bc3859c4545f8cd4b893","d6b9977072a35672d65474db5071e24f72d65172dd5372dc5170dc5172dd5172dd5274df5374db5070d5a699aad7b995cfb9ab415ac199a5dfcad2f6c4cef2cdceecced8fb8fa4dbd9e2ffd6dffec7cff3c2c9f3d3ddf8acbced4364cfceb395a59da83c56b796a1d9dfcdcbe2ccb4dfcba8d2b4b4c3d1ffb6beecc2c7eddeccbee1ccaddbc0a397a2e23a55bcad9e9798909b425bb7a3b3e7c3cff5b2c1eacccce4c8d1fcbdcafea4b2e1c9d6f9bdccf5b1bae5d2d4eb7d95d53c58b9a79895b1a9b4435fc29da7e2e8eaf6e0e0eadbdbddd7cdd8cad9ffcdd7f2ebeefde3e5f2dddce4dcd6d88693d94868cdb9a292d4ba95617fe15172d94a63b5788ed98092de7f93da8294dca2acf4afbcf18b9fdc758cd24d6bc34d72dd3d5ebbc9ac8cd5b7919993933b5cc7395ec83757bc3857b43c5ecc3d5cc83e5cca395ec93652b53650b1395cc43e5bc3af9879d7b9931b63711861701d6070195e6d1c5f6f1d60701b63711c64701763711d627117606f1d5f6f1c617018617018626f1a6471"),
FishStagePattern("fish_loose",2,1,2,"d0b597cbd1f1dae6fcc3ccf7a8b6e3afc0ecb2c3f1b3c2ebb3c2ebb5c2eeb2bfecafbdeeacb9e6cddcfdcedffbd0b598b4a5a2bcc8f28a95cbbecdf6b8c6f5c4c1d2d8c6c4ddd0c0d6d4d7d4d6ebb9bbcad5c1a9debca0bcb8db95a7e57574849c9398a7b4eb7d8bc8bccbf4cdc8dcdacdc7deccbee0c4aedfc4a9e4c0aae3c0a4deb19adab0a2ced1f292a3eb9199be8888949eaeec808ecfc9d3f6c9d2fdc2d1f8c4d1f4b6c2ecb3bfe9b4bfecb1beeaacbeecabbdedcbdaff93a3eea7add19d969e9aa9e48995cfd7e2f8d0def8d6dcf6daddeee2dde3e0dfe7dee4f4d4d7e8d7d1d5ddcdcdcdceea8fa2e6aaadd0c3afa6cfd8f7b6c1eef0f7fdf0f3fcedeffce7e9f6e0e2eededee8dedbe4ded8e2ded2dcdacddea3b0e797a9f18790b7ceb7a5cfd7eaf9fefff2f9ffeef2fedae0f6c4d2efafc1e9abbce7b0bde9b0bde9b2c0e7c7d5fcceddf4cfdefd71739ad0af8c696b913a59b44164e24169e299b1f1889bd6818fcc8292cd8094c7849bcd3c5494334e953856ae3f529fc2a789","cbad87d1b7968a8fb7d8def8c0d0f1b7bfedb5bff0b5c3f0b9c6f3bec2efb1c1e3c3cefcd4dff3cebab3d6ba93d6ba93c7ab86a9a0b1cad3f4cbd3f8b3c4fcb3bff1dac5c2ddd1bbdbdceed0cee4d9c3abd8bba98c9adbc0c7f5cbb9950da30ec4ac889891a3b2b9efd7e0ffc0c6e8dcd1cbdecdbbdfc6b2e0c5aadfbfa6e0b49bd9b0ae8d9cdfcbd3f8cfbc9c0f8513ccaf878a8393a4b3eadbe5ffc7d3f9c6d2fac0d2f8b3c5ebb1bce9b4bfecb0bde7aebfed8b9bd9ccd5fec8b29bd5b992d8bb93908c9ba6b4e5e5eeffd3dcf9d5dbfddfdee6e1e2e4dee4fcced6ebd7d1dbe0cacc8a91c8cfd7fbcdb7a0d8ba9498ac6db1a5b3e0e7f9c2c6ebedf1fcecf0fbe4e8f3e1e1ebdddce4e0dbe2ded1dad7cadb8799e3ccd6facab9a5e48a6fd6ba92cfb6a0bec7e4f8f9fdf4f7fee3eafdcbd2efb2bce0b0b9e4b4bfecc6d4ffd3dcfbd4dafaafb4ecd1b496c73621d4b690ceb08caca4b14262d3446bee5a73cf9298d48a96d08b96ce90a0d138508e324f9d3c5bb6b8a086cfb68ed6ba92"),
FishStagePattern("fish_packet_open",1,1,2,"d3b69489889aebf3ffb6c4e99ea9d6a3afdfa5b5e9a4b6e4a6b6e7a8b6e5a8b6e5a7b8e6b2c0e5f3fcffbabcd5d4b28fcfb590dde6ff6e82b73663da3866f0a46d59f1971cf2ba31f2d89de0d7d29b948adda129ffa01bcf6f47d8dffca79678d3b593daebfd4a5e9d3251bba66e55ff9b0bffa006ff9a0afc9508fe9915fe9516f77004f2701c7f6f94d1d8f59e8e7ecfaf88d3e3fd2a44912d48bd5170e45b7ddf7495e25d74ba5a6eb76e7cc36e7ec9607bc06e85c9b9cfffb1bde3908684d2b492e1eefe7584af3863cc3968ec865e81e48624ffc42cecc780f0eceb988f8ad2922effa518d76e34bfc0df8d8185d1b890e6f6ff6a7cae3659cf886c83ff9808fe9b0cff9205fe8e06fc8b07fd8c0afb6e05f66b1a8d7899d8dbfc9c9290d8b892aebae0d1e0ff374ebe2d48af5269b96680bd5b6aa56e7bb0808ebf7e8ebf606fb07283b79babcfceddfca39082cfb38e6268883e5dba4269e24168dd3e61c73a5dc1385ab33a59b43751a5354e9e344f9e34509a3755af3e5297bca586","ccae88ccaf85cdad86cdb48cd7b693d3b68ed3b792d5b795d7b997d8ba96d5b793d3b591d8b693d0b393cdb088ccae88d2b593ceb28acab7a8d4e2ff7b8dcb4066c7416efb3e6aeda56a64fc9b2afea11ef17d26be7353a6b4e5817c82d5b8964f2e85d1b295b9abab9da7da3757d28b616dffa221feb113fdb70affbb1dfeb41dfc9b0cfa720e94788e757378d4b795d7b993ccaf87a798935666a43658c46183e76d8df29abcfb586ab66d78b67386cb7381ca6881c37e92cd9b9ebfc7aa88d7b993ceb08a9f9498979fc42e54b94061ecc97e56ffad1dd39f3ac9c2b86b5e4eecae61ff960ea45e458c95bccdae8fdaba94ceb08cbcaeaee4ebfd2743a75f4d87e57826e9781cf7710ef56711dc6926a96751717db992a3db565e8cc9b590d6b292d2b490ceb7a54862c1d8eaffe9f0f6ecf6ffeef4ffebf2ffe6f2ffe8efffe4f0fed7e5ff9ab3eb636176d1b48cd6b892cdb088d2b58dd7ba92d5b795d7ba98d5ba9cd1a077e39c5addb68fd5b59cd5b791d6b79bd5b992cfb18bcdaf89"),
FishStagePattern("fish_individual",0,1,1,"ceae87cdaf89d2b48edab996d9b895d7b695d4b596d5bc94d6ba92d7b899d6b894d7b791d3b790d6ba95d6b892ceae87ceae88d6ba95d5ba8fdaba94ccb8af4f63aa4a6dd54672f9426ef3475ebc515a77cb966ed8b188d5b896d8b99ad8bb9bcdaf8bd3b998c5b7b73e72fc376cfa4262d3866474ff990bffb818f1b964f8f1d7edc482e59c29fe7b09ec6e19d3b38cd0b08ab3afc03855ca3c6fee5459abfe970cffa418fec516f8bf2ac4c1b0635643776750dcba8cffa013fb7f0db87e50d1ac91a09baf375ed55158c0da7b37ffa10effaa13ffb30ffeb50efdbf1cf4b625fec01dffbb18f9790bfc7523ba9372d0ae885961ac344ed65a57aede742afe830cfd8612ff8209fd7a08f47107f36e05f16c03f56d0ab35e25a8825ed5b896c6ab964473f73c66f0bfddf7d4eefd7fa4f27899dea3b0dda6afd6aab9e0bbc9f0bdd5ffbcd8ff84819cc1b1a2d9b897cfad884b5aad415fe33b64f24363da9ab1e38494c7b09b88c8b08ecdb8a5c1b3a8a69e9cc7b7a0bedcfe7a8bc3d3b996","ceae87d7b993d3bc92d6b79ac7bab2626e96496ee04e68f34c69f14d60a59a9697e0ad80d3ba92d6b997d5b791d6b892cfb28ad6ba927980ac3974ff346eff4565dec57250fb9d23feb721e6b769f6e1c6d99830fca61bf76f0bb26839d6b892cfb38bb3aac53363e93b6bf3785f86fe9721fead16ffc41ce0a8538e857667533bae9b7dd99530ff9219f47532c3a984cfb38b86809a4071fc535dbcff8c17ffa60afead13ffb511feba11ffbd29eeab29ffbe1dffa506fb780cce6023cab08fd5b292656aac305be65a56a3f67f1bfe8514ff8714ff840bfb7a12f87410f87410f16f01f46902b05a2bc2a587d8ba94b8aaa94a78ff375edfc0dafdbfdbff779aeeb1d6ffa0b6f0a1b7f0a9c3f4b3cfffbdd6feaec5fb8a8aa6d7b39dd6b997cdac8d4a5dbb395fe6385ee55b7bde97b0e974769cbca38dd6b999c8b29ab1a7a6c3aeab9292aabbd2fb978e91d5b793cbae86cdaf89d0b28cd4b690cfb88fd2b691d2b48ed0b894d2b89d9587847f9ce297acfb7788be908080c7b087cbad87"),
)

// Fingerprints from the owner’s actual WG offer screenshots, 30 Dec.
private val newPlus1 = "009dff009cff0099fb0095ba009c4408b91785f43b81f12e7ef22b82f32e7ee54737c81f16a8049e9233e58d3ee48d3d0098ff0096f501a11d4cd4286de52c3ee1142bc616177a12417e492670282fde0f34de0c4fdf1859da338b8523e18b3b008fda00930b05ce0000ca0000bc030898112f763af3faeaf7f7ebf7f9ef0f7320058c1407961000c90032dd19009504027e6e0db70900be00008b06b9dfbbf9f3e8f6f3e9f7f4eaf4f3e8f6f5eef5f3e7f5f1e6f8f7ea0b720d00c40006b70302755e00a10600ad0200ad06009a0c0067022d6d37f3f5e5f5f2e5f5f2e4005304006301006c0102a60d00b40400a3040e5f8c008a0d00a90600a60800a60700a806206b25f1f3e0f8efe5f2f1e102871100a80800a70500a50700a70901881274504672592d007c0e008b0a00a10d00a10c009f0d00a00b009f0b009c09009d0a009d0a00a10c0091110f5e09996e2fc67131cd7435845d2010560c006c1200721100920900960a00960900970b00850f00760e006f0e0f570ac47231dc843a"
private val newPlus3 = "009dff009cff0096f60094b900a23a09be1688f34881f22c85f22a83f42c7ceb4c2dc9161b9d0280891ee18036e48339009aff0099fe00a51c3fe52465e3253bdd142cd60e21712142814d1c741e2cd90e34de1047dd1267f02d88872cdc8039008ac200863502d10000c50001b305068f150e5514f5f4e9f4f5eaf3f9ed0783150b9318049e0d00c6072bde13058d02007f7d01980801bd05007508deefd8fdf6eef8f4e3f5f1e8f3f2e8f3f1e8f7f3ecf6f1e6f5fbe54e8a4e01c90301ad0a03726800950e00ae0200ac0b028b0f006703064810f1f0e2f2f1e3e9efde006103006602006e0703a31200b509009e0e0c5d75037a1c00a90600a50700a70800a507015e0af4f2e1f2efe0edf3e0019d1300a40400a40500a40600a31100830e7e51458b593a007e1100900f00a10b00a10900a00c009f0a00a10d00a00c00a10a00a20b00a20d00980c165e0ca06c2fc77132cc7130645e200a570e006a11007412008a0800950900960b00960b008410007916006d11056412c76d30dd7f3a"
private val newCheck1 = "00aa0600a90400a300009d0700a7050cc10884f53a78f32a77f2267ef42c7ae74333c41e19a80a9f9633e58d3ee68d3f00a50600a10700a00646d32d64e52c3adf111eda051eda041cda031ada0428d70333d6064dde185cdb36898720df8d40009a0d00920105cd0000c90000bc05049c0f00bb0000c30000c602008d01faf5fafaf6ebd1ecc9019e022cd9120093000084120bb90b00c202048405bfe6bdf9f4eb92b08c0c5f215d9361edf5d9f3f7e8f4f6e5e8f9db017a0200c40001b10004821400a30500ad0400a80b0781163a6f3bf3eedcf8f0e1f7f0e1f4f2e414541907931600af0e00b00500b30300a5080e6515008b1500a80600a80700a70500a30973a675cfdbb69cbe930d5b1200a30a00a50500a50400a50500a0050188116e56216e5620007f14008d0e009e1200a30e00a10c009b08009b07009d0800a00c00a00f00a00f008f14195d05a1712ec97235c97536855b1d15550800711800791700910a00940800950800940a00871100760c006d0a115d10c37334dc833d"
private val newCheck2 = "03900200a80400a30c00990900aa0411bb037eea4482f42e87f42b87f22f7de94434cb1d179e02af8a2be78d3de68b3e00a50700a30c05a10750dd2359e51c30da071fdb001dd8001dd80122db0530dd0b32dd114ddd1c38dd1f92862edf8e3f009a1200980405d30000c90200bc0404981205b71000cc0000c602009c05effae9fffaece5f6e10291121fde16018e0000830603b60c00bd00099006acd0a0f3fae2deefd804690b458b44e2f6daf8f0e9f5f1e5f1f8e4096d0d00c20302b21403760a00a20700af0609b4150589121e6225eef1e1eff0e2f1f3e7f1f5e71b5e1f048b1600ad0800ad0500b60100a30d09651200881000aa0500a70d00a70f00a210166320c5d1b2a2c19a125c1700a10900a30300a40500a70900a20e03890b7d582270551c007d10008d0f009b0f00a11100a00a00a00a009f0c009f0c009e11009e0f009f0900900f1b620b996925cb743bce79377a61250d560500670b00760b008e05009206009105009205008b0e00760f006b11105005c87434df823a"
private val newCheck3 = "00aa0700a70400a203009f0200a60213c5157aef4283f62d81f22780f12a72e54029ca1123a504818715df8239e17f3600a50500a40500a80239e3285be3243edc0f2bde0a25e10921e10523e0082ade103ee11358e31862f12b848421de803400920c008e0b00d00000ca0006bf0d00970900bf0200c40000bd05078b1bf9f7eaf2f8ebc7e3c8087a1429dd16058d03008e0d009d0c09c407167f14d8edd5f4f4efd4e4d00d77137db57ef8faf5eef0e9ecf1e3d9e7d318581b00c80200a30704810800971200af0b01a413006d07568c4ff2f0def4efe1f3f2e5ececdc05570a03971300ae0a00ae0800b301009b0609641000760a00ae0900a60600a8080099092e7235cfd4b984a87d08590c009f0100a20500a50b00a307009f0801850b794e1a815321007f0e008c0c00940e009c0b009e03009a03009903009a04009c05009d09009d0f0094131d620d9e6a2dc26d33c36d335a58110e5d01006a0900710a00830900930f00930d00900900830600770c007413086911d3733ce07e3e"
private val bombOfferTitle = "b75d28bd5c28bf6128c16328c86429cd6529cd6529cc652ac96526ca6227cd6529ce662ac05d27b25220cc6428cc6428c15e20f9f6f1cc9d7ab85620c65e26c46023c25f24c46025c46025c46025c46025c56128bf8968f3dec6c46026c46025bf5c25fff8e7782300fff9e8bf5c2390624aba5d298d390f8c3b12a3755e8a3b12863c13b47c5bfae7d2b55625c05c23be5b25fff7e7863d20fdf8e5a14821fef7e5fceed6dcc7aefffae6fff6e3fffbeafff6e5b07453fff9e9fdf9e6c15d24bd5923fff4e3fff5e0fff0dedfbea4a37457fff3e1dbc1a8f4d5baffefdc762201fdf0dda76a4efce7cefdf3db9f4619ba5a22ffefda873917feefdce1c1a3793417fff1dddabfa7f7d5bcfeecd58a350dfff2de995a37fce6cbfdefd78d380fb85a21fcebd2feeed6cf9c7b792704fceacff2d3b6d8ba9bf3d2b5fee7cb8e390efdebd3914e2cffefd5ffeed59c461ab45a1f7827056f21007e3412a850217e2f08762502752200732101722100913d0f702200771f00762400762300b15623"
private val dynamiteOfferTitle = "cf672ec06129b45720b45a22b75a23c66227cb6024cc6227cb662bcc6428cc652acc6529c66228b45321c5662ab85c25efdacb843b0fc76027c56227c86024c45f24c35e24c25f24c66225c66227c56126c16029e3ba9afff8ebc36025c46128f6e4cefff2ddbe5b2ec15a238f360cad7b5bc25c21b38a6dbb531f91593a893a14c05b2a7f2f0afff8e487492bc15e2bf6e4ce7e2c0b733d20b358278d5437fff9e0bc5c21f6eeda963f16fff7e4f6f5e1813a13ac7758fff9e7fff7ea8e4922f4ddc89a4724825233a8532a91522b7830059b4618fdecd4833b1e7a27036f2204f0d4baa67554fff4dafff3dbeed4bff3dcc2ddbea26a1e028738198f4f299a471e702200702b087d3517a24925742406f0d3b6a46c4bfdeed4fef2da772401f5d9baffebd09b4922fceacf944f2ea047217e2d0dfeeecf7b3313a04a24782807eac7aba76e4bffecd0f8e0c4d09f7f772704772601b556216e20037c24009a491b913e177222008d3717a34f267f2a097322007b23007724077a2502722500"
private val bombOfferArt = "ffe2bcd2a22bfff249e0ac23ce973dfedeb8ffe6bfffdfb8fedeb8ffe6bffee2bbfedeb8fedeb8ffe6bfffe6bfffe7bfb36422ffa01bea7c0dee7b10ffa31de8810d4c30297a7da473759a3c3c588e8177ffe4bfffe5bffdddb7fdddb7fdddb7ffe6bf4841559397bd8b8db19294b3b4b5d658597c3734523734514c4b6b4b4a6c4b4f71e99a1dffe6beffe6bfffe6bffdddb66e6f948082a47275958384a48e8fb17d80a57174976262865556774a496aeabc44e57708d9831dfdddb7fdddb7c98726606185878aabaaadcbc9cae09e9fc17c7fa46768896d665df9b91ef29308e87f06e676084c434effe6bfffe6bfe5c7a5f7a41cfdbf18fdd224ffd829ffcf1dfec317fdb411f69c08eb8b0ae1770843302d403c55fcf1e7f9f7ef6f3615ffe6bfddc5a47d563cee8509f38d0af08708e976016a483e513d46f7f2e5e4d8c9f8f4eaf1cda8a26a44fbf5e7e4cbbaffe6bfffdfbaffdeb8e8cca9c5ae91766e6b3d353b544c52c3a788f3eee2af9583f3f1df722200f4eee1f4efe1fae9d4"
private val dynamiteOfferArt = "ffe1baffe6bfffe8c2fee3bcfedeb8fedfb9ffe6bffddeb7ffdeb9f8ddb5cfa45cfadab8ffdeb9ffe7bfffe6bfffe7bffdddb7f0c3a0ff4e09ff9e4dffd314ffc906ff7f2affee3fffe745fcc40cf07514d2721bdfc89ffeddb7fdddb7fdddb7ffe6bfe88058fe4d00f53b06fe7b1fff9025fa4c01ff8e29ff7518f24a09fd920aff6319e26125ffe6c2ffe6bfffe6bfebd1b4d1d6e1e34207d62902ff4f00ff6d12ff5d06fd670cff881bfe7213f83f01f03f02f43f05b8350cfdddb7fdddb7b07150d8ddecd9deeddbe0ebff5701ff751cf94900e53700d82d009c1802c72500d82b00be3a11fbdbb7ffe6beffe6bffc4705f84704cd3709e1e5f1e3e8f1c6cfdfadb5d2949cc08a92b88c95bb8f96bdacb2d2eed2b0f9eee2f5f6eb75381dead1ae955434ff580bff6f0eff700ff94401a83925ae554d9a5449fbf3e5e5d8c8faf2e7fedeb29e633dfaf5e5e2cebcffe6c0ffe0bad5bc9de04503ff5600ef4500df36008e1a05bb2503f8f2e5b29d86f0eee1682000f7f0e2f6efe3f8e6ce"
private val offerHudCoin = "1b1c161c1d17ced2dbe2e8f4d9e0f3c4b3aed09a41d6a20ef4dc67f3d95ce6bf2ed59b48c9bbb9d0daf3cee0f8d1e2f71a1d17404346d8e3f8ab9f83e3c06bfcf458fef12effef31ffdf2fffe029ffe426ffe124ffe02bfeda377e8188838fa11b1b13211c12fff13effec2afcce1eef830effb40bfdbf12fef44bfff13ce4a808ffad03ef8601fda30cffd01cffc01a0b120099782bffe225f4ac06f89503f7cd2cfcef44fff131eea416f3a81cf9b21fffbf0effba07ffb304ffd220ffc918190d00e89b1bffdb25f0a812fca901fed324ffeb2dffea2dffcc1dffcd18ffc813ffc10cffbd06ffb601ffd927ffc7260b0f00825319ffd61fffdc32f8b71cffb913e88c02f6b010ffdf24ffdc24ffd827fcb607ffb501fba4026aa00c6cd2241d0f0c230b08ed8609ffca17ffd21dfee65bf9c929f9a50bf99305f59300f09a00fbd23dfae94a8bb42f0f8f1483ac6c1e0c0c250e0f1f0905b3571beb7e07ffba0cffc10cffc20cfebe0dfebc09febd0affb904f8b106527902017804175f19"

private val newOwnedBadge = "0486d7009bfe0198f9327dbf9e5550ef5b32ff9669ff9263ff8f61ff9262ff8e61fc642fed4b12e77b35e28a3be48c3d0097ff0793f2e94214fe7743ff7b4eff6e438b1f0da7544eb3605a9a453fcc4329fe6d3fff7545ff7640de692ae5893b2c82ced9360cff5e28ff5b21ff5826b5250efee7e0ca978fe2c3bdfcf8f4fef6efbe8176c83618ff591fff6c35df320146547efc4a12ff5317ff4f13ff4d13ff4e1897180d771912f3d9d1f5f3ebf5e4da791b0feb431aff4e14ff581ff54812663f56f53a05ff4606ff4503fd4508c93113feede1f1f0e4faf2e8c38f8b8a1203a21401ec3f0fff4405ff4d0cf53c083f4c83d82701ff4303fd3f00e93b097c261cf3efe2f5eee3f4ebdff2eee2f9f2e3d4a89e9b1e0bfe4000fc3d05d624007954499c4828c51800de2803f23b03d02903870e07850e08861009861204880f029f1001e83a09df2a02a61b01c3652ec77433ce7936ab4b21971802b41804c21c03dc2700e53000e83100e92e00d42100bf1600b514009b1802c97435dd843a"
