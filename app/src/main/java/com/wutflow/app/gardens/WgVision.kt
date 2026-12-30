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
                if(cells.size==reference.first.board.size && cells.size>=4 && reference.first.targets.isNotEmpty() && reference.first.darts!=null) current=current.copy(board=cells,targets=reference.first.targets,darts=reference.first.darts,moves=reference.first.moves)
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
            current.controlBounds.keys==previous.controlBounds.keys &&
            current.controlBounds.all{(k,v)->previous.controlBounds[k]?.let{b->abs(v.left-b.left)<.01 && abs(v.right-b.right)<.01 && abs(v.top-b.top)<.01 && abs(v.bottom-b.bottom)<.01}==true} &&
            current.board.size==previous.board.size && current.board.zip(previous.board).all{(a,b)->a.row==b.row && a.col==b.col && a.label==b.label && a.targetIds==b.targetIds && a.obstacleLayers==b.obstacleLayers && a.bounds?.let{v->b.bounds?.let{q->abs(v.left-q.left)<.01 && abs(v.right-q.right)<.01 && abs(v.top-q.top)<.01 && abs(v.bottom-q.bottom)<.01}}==true && abs(a.confidence-b.confidence)<.06 && hypot(a.point.x-b.point.x,a.point.y-b.point.y)<.012}
        repeats = if (same) repeats+1 else 1
        prior = current
        val stable=current.copy(stable = repeats >= 2 && current.scene != WgScene.UNKNOWN)
        if(stable.stable && stable.scene==WgScene.BOARD && !stable.dartArmed && stable.board.size>=4 && stable.targets.isNotEmpty() && stable.darts!=null)boardReference=stable to Pixels(frame).compact()
        return stable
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
        fun patchScore(box:Box, hex:String, cols:Int=16,rows:Int=8):Double {
            val template=templateCache.getOrPut(hex){IntArray(hex.length/2){i->hex.substring(i*2,i*2+2).toInt(16)}}
            if(box.x<0 || box.y<0 || box.r>=w || box.b>=h) return 1.0
            var score=0.0
            for (j in 0 until rows) for (i in 0 until cols) {
                val rgb=rgb((box.x+(i+.5)*box.w/cols).toInt(),(box.y+(j+.5)*box.h/rows).toInt())
                val k=(j*cols+i)*3
                for(channel in 0..2) { val a=(rgb shr (16-channel*8)) and 255; val b=template[k+channel]; score+=abs(a-b) }
            }
            return score/(cols*rows*3*255)
        }
        fun locate(hex:String, roi:Box, ww:Int,hh:Int):Pair<Box,Double>? {
            if(ww<4 || hh<4) return null
            var best:Pair<Box,Double>?=null
            for (y in roi.y.coerceAtLeast(0)..min(roi.b-hh+1,h-hh)) for(x in roi.x.coerceAtLeast(0)..min(roi.r-ww+1,w-ww)) {
                val box=Box(x,y,x+ww-1,y+hh-1,0);val score=patchScore(box,hex)
                if(best==null || score<best.second)best=box to score
            }
            return best
        }
        fun digits(box:Box):Int? {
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
                if(ys.isEmpty() || run.count()<2 || ys.last()-ys.first()<4)return null
                val height=ys.last()-ys.first()+1
                if(height<(y1-y0)*.20 || height>(y1-y0)*.98 || run.count()>height*1.2)return null
                val mask=buildString { for(j in 0 until 12)for(i in 0 until 8) append(if(white(run.first+((i+.5)*run.count()/8).toInt(),ys.first()+((j+.5)*height/12).toInt()))'1' else '0') }
                val scores=digitTemplates.groupBy{it.first}.mapValues{(_,variants)->variants.minOf{(_,v)->v.indices.count{v[it]!=mask[it]}}}.toList().sortedBy{it.second}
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

    private fun recognize(f:WgFrame):WgObservation {
        fun result(s:WgScene=WgScene.UNKNOWN,c:Double=0.0, controls:Map<WgControl,WgPoint> = emptyMap(),
                   board:List<WgCell> = emptyList(), armed:Boolean=false, boxes:Map<WgControl,Box> = emptyMap(), pixels:Pixels?=null, price:Int?=null, coins:Int?=null, currency:WgCurrency=WgCurrency.UNKNOWN, boosters:Map<Int,Int> = emptyMap(), moves:Int?=null, darts:Int?=null, targets:Map<String,Int> = emptyMap(), selected:Set<Int> = emptySet(), level:Int?=null) =
            WgObservation(f.frameId,f.packageName,s,c,controls,selectedBoosters=selected,board=board,dartArmed=armed, price=price,coins=coins,currency=currency,boosterPrices=boosters,level=level,moves=moves,darts=darts,targets=targets,controlBounds=if(pixels!=null)boxes.mapValues{pixels.bounds(it.value)} else emptyMap())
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
                    for((i,pair) in boosterTiles.withIndex()){
                        val (tile,isGreen)=pair
                        val side=tile.h
                        val roi=Box(tile.x+side/2,tile.y+side/2,tile.x+side+(side*.35).roundToInt(),tile.b+tile.h/4,0)
                        val size=(side*.40).roundToInt()
                        fun score(pattern:String)=p.locate(pattern,roi,size,size)?.second ?: 1.0
                        val owned=min(score(ownedOne),score(ownedTwo))
                        val check=score(boosterCheck)
                        val infinity=score(boosterInfinity)
                        // Positive evidence only: the same green tile alone is not enough.
                        // Infinity also requires a separately detected timer component; the
                        // timer value may change and is deliberately not encoded as a template.
                        val timer=blues.any { t->t.x>=tile.x-side/6 && t.x<=tile.x+side/5 &&
                            t.cy>tile.y+side*.65 && t.cy<tile.b && t.w in (side*.45).toInt()..(side*.95).toInt() &&
                            t.h in (side*.18).toInt()..(side*.45).toInt() }
                        when {
                            isGreen && check<.13 && check+.035<infinity && check+.035<owned -> selected+=i+1
                            isGreen && i==1 && timer && infinity<.13 && infinity+.035<check && infinity+.035<owned -> selected+=i+1
                            !isGreen && owned<.11 && owned+.025<check && owned+.025<infinity -> stock[i+1]=0
                        }
                    }
                    return result(WgScene.LEVEL_PREP,.94,boxes.mapValues{p.p(it.value)},boxes=boxes,pixels=p,boosters=stock,selected=selected)
                }
                // Match actual visible purchase button art and separately decode coin glyph and price.
                val roi=Box(modal.x,modal.y-modal.h/4,modal.r,modal.y+modal.h/6,0)
                val scale=modal.w/194.0
                val names=listOf(Triple(WgScene.COIN_CONFIRM,rainbowTitle,124),Triple(WgScene.OUT_OF_DARTS,dartsTitle,54))
                val ranked=names.mapNotNull{(scene,pattern,ww)->p.locate(pattern,roi,(ww*scale).roundToInt(),(17*scale).roundToInt())?.let{scene to it.second}}.sortedBy{it.second}
                val coin=golds.firstOrNull { it.inside(button) && it.w in (button.h*.35).toInt()..(button.h*.85).toInt() && abs(it.cy-button.cy)<button.h*.2 && p.patchScore(it,coinPatch)<.15 }
                if(ranked.size==2 && ranked[0].second<.21 && ranked[1].second-ranked[0].second>.025 && coin!=null){
                    val price=p.digits(Box(coin.r+1,button.y+button.h/7,button.r-button.w/18,button.b-button.h/7,0))
                    val balance=reds.firstOrNull{it.r<modal.x && it.b<modal.y && it.w>button.h*.8 && it.h in (button.h*.30).toInt()..(button.h*.65).toInt()}
                    val coins=if(digitTemplates.map{it.first}.toSet().size==10)balance?.let{p.digits(Box(it.x+it.w/8,it.y+it.h/5,it.r-it.w/10,it.b-it.h/6,0))} else null
                    val scene=ranked[0].first
                    val control=when(scene){WgScene.OUT_OF_MOVES->WgControl.BUY_MOVES;WgScene.OUT_OF_DARTS->WgControl.BUY_DARTS;else->WgControl.CONFIRM_COINS}
                    return result(scene,.94,mapOf(control to p.p(button)),boxes=mapOf(control to button),pixels=p,price=price,coins=coins,currency=WgCurrency.COINS)
                }
                return result(WgScene.UNKNOWN,.35)
            }
            return result()
        }
        // HOME has a red, right-pointing level-number button at the lower right.
        // Verify the silhouette and gold rim, read the changing level digits, and
        // corroborate with independent top HUD star and coin icons. Never match garden art.
        val homeButtons=reds.filter{it.cx>p.w*.74 && it.cy>p.h*.68 &&
            it.w in (p.w*.045).toInt()..(p.w*.14).toInt() &&
            it.h in (p.h*.06).toInt()..(p.h*.18).toInt() &&
            it.w.toDouble()/it.h in .75..1.65 && it.n.toDouble()/(it.w*it.h) in .42.. .82}
        for(button in homeButtons){
            val silhouette=listOf("01110000","00111100","01111110","10000111","10000011","11111110","11111100","11110000")
            var checks=0;var mismatch=0
            for(j in 0 until 8)for(i in 0 until 8){
                // Ignore the changing white level text and optional upper-left x2 badge.
                if(j in 2..5 && i in 1..6 || j<2 && i<2)continue
                val x=(button.x+(i+.5)*button.w/8).toInt();val y=(button.y+(j+.5)*button.h/8).toInt()
                if(red(p.rgb(x,y))!=(silhouette[j][i]=='1'))mismatch++
                checks++
            }
            if(mismatch>checks*.22)continue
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
            val arm=reds.firstOrNull{it.w in (p.w*.07).toInt()..(p.w*.17).toInt() && p.patchScore(it,armPatch)<.10}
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
            val rack=teals.firstOrNull { it.x>field.x+field.w*.58 && it.r<field.r && it.w>field.w*.14 && it.h>field.h*.22 && it.n<field.n }
            val panel=reds.firstOrNull { it.x<field.x+field.w*.12 && it.w<field.w*.25 && it.h>field.h*.50 }
            val armIcon=reds.firstOrNull { it.x<field.x+field.w*.15 && it.w in (field.w*.07).toInt()..(field.w*.19).toInt() && it.h in (field.h*.12).toInt()..(field.h*.27).toInt() }
            val stack=side.sortedBy{it.cy}
            val normal=panel!=null && stack.size>=4 && stack.take(4).maxOf{it.cx}-stack.take(4).minOf{it.cx}<field.w*.04
            val armed=panel==null && armIcon!=null && stack.size==1
            if((normal||armed) && rack!=null) {
                // The target labels/counts cannot be inferred from colour alone. Keep them empty;
                // no dart activation or fallback move is issued without positively decoded goals.
                val boxes=if(normal)mapOf(WgControl.DART to stack[1]) else emptyMap()
                val moves=panel?.let{p.digits(Box(it.x+it.w*2/5,it.y+it.h*83/100,it.r,it.b-it.h/30,0))}
                val goalPanel=panel?.let{pan->whites.firstOrNull{it.x>=pan.x && it.r<=pan.r && it.y>pan.y+pan.h*.3 && it.b<pan.b && it.w>pan.w*.6 && it.h>pan.h*.25}}
                val targets=mutableMapOf<String,Int>()
                if(goalPanel!=null){
                    for((id,patch) in listOf("rainbow" to goalRainbow,"ice" to goalIce,"bow" to goalBow)){
                        val scale=goalPanel.w/46.0
                        val hit=p.locate(patch,goalPanel,(19*scale).roundToInt(),(13*scale).roundToInt())
                        if(hit!=null && hit.second<.17){
                            val b=hit.first
                            val count=p.digits(Box(b.x+(b.w*.58).roundToInt(),b.b,min(goalPanel.r,b.r+b.w/6),min(goalPanel.b,b.b+(b.h*.7).roundToInt()),0))
                            if(count!=null)targets[id]=count
                        }
                    }
                }
                val dartTile=boxes[WgControl.DART]
                val darts=dartTile?.let{ tile->blues.firstOrNull{it.cx>tile.cx && it.cx<tile.r+tile.w*.15 && it.cy>tile.cy && it.cy<tile.b+tile.h*.25 && it.w<tile.w*.6}?.let{p.digits(it)}}
                val base=creams.firstOrNull{it.w>field.w*.30 && it.h>field.h*.60}
                val cells=ArrayList<WgCell>()
                if(base!=null){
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
                    }
                }
                return result(WgScene.BOARD,.92,boxes.mapValues{p.p(it.value)},board=cells.sortedWith(compareBy<WgCell>{it.row}.thenBy{it.col}),armed=armed,boxes=boxes,pixels=p,moves=moves,darts=darts,targets=if(targets.size==3)targets else emptyMap())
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
