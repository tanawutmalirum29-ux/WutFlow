package com.wutflow.app

import kotlin.math.abs

/** Relative colour landmarks of production buildings. Inventory, queue contents, neighbours
 * and table contents are excluded from the identity check. No images or screen positions stored. */
internal object MachineVision {
    const val BREAD = "bread_visible"
    const val EMPTY = "empty_table"
    const val MENU = "menu_open"
    private val dairy = Identity("machine.dairy","โรงผลิตนม","Dairy","machine",Place.MACHINE,listOf(MENU))
    private val oven = Identity("machine.bakery","เตาอบเบเกอรี่","Bakery","machine",Place.BAKERY,
        listOf(BREAD,EMPTY,MENU))

    // x and y are percentages of the object's width, from its upper left. Sample each
    // landmark at four points. Check distinct materials, including both bags of flour.
    private data class Spot(val x: Int,val y: Int,val r: Int,val g: Int,val b: Int)
    private val landmarks = listOf(
        Spot(55,34,65,86,110), Spot(50,37,72,92,119), Spot(59,31,77,99,121), Spot(56,48,80,100,120),
        Spot(31,24,233,225,201), Spot(37,19,240,238,221), Spot(42,23,237,234,216),
        Spot(39,38,167,117,84), Spot(45,51,160,108,79), Spot(66,43,168,119,84),
        Spot(35,48,165,120,83), Spot(44,28,199,155,104), Spot(20,39,138,101,70),
        Spot(11,41,223,214,192), Spot(10,54,166,115,71), Spot(28,52,244,238,219),
        Spot(26,61,169,117,76), Spot(86,43,214,211,196), Spot(88,53,166,115,76))
    // Opening the production queue swings the blue door to the right and washes out the left side.
    private val selected = listOf(
        Spot(71,34,82,108,128), Spot(69,32,85,106,128), Spot(49,41,126,139,150), Spot(56,48,115,134,150),
        Spot(31,24,242,235,215), Spot(37,19,247,244,230), Spot(42,23,241,229,204),
        Spot(39,38,201,164,138), Spot(45,51,197,163,143), Spot(66,43,194,139,96),
        Spot(35,48,190,159,136), Spot(44,28,196,142,93), Spot(20,39,179,157,141),
        Spot(11,41,239,232,219), Spot(10,54,226,208,190), Spot(28,52,242,239,223),
        Spot(26,61,214,180,152), Spot(86,43,222,216,191), Spot(88,53,185,124,79))

    // Black conveyor opening, roof tiles, vents, plaster, brown side vent and silver milk cans.
    // Avoid the adjacent bakery, chicken coop and the wooden loading platform.
    private val milk = listOf(
        Spot(19,55,29,27,25), Spot(20,56,31,29,28), Spot(18,54,51,43,38),
        Spot(24,22,236,124,69), Spot(36,27,218,111,66), Spot(50,32,223,121,76),
        Spot(58,32,203,98,59), Spot(35,33,180,78,39), Spot(14,41,204,96,59),
        Spot(34,7,191,197,201), Spot(45,12,199,205,210), Spot(56,18,199,204,207),
        Spot(11,49,230,211,193), Spot(28,54,228,220,213), Spot(35,66,225,216,207),
        Spot(50,72,228,216,208), Spot(70,68,217,203,183), Spot(77,55,223,196,172),
        Spot(73,45,125,88,41), Spot(72,45,124,86,41), Spot(91,58,171,174,175),
        Spot(94,54,174,176,177), Spot(87,62,180,183,184))

    private fun steel(c: Int): Boolean {
        val r = c shr 16 and 255
        val g = c shr 8 and 255
        val b = c and 255
        return r in 26..135 && g-r in 8..45 && b-g in 8..49 && b-r>=26
    }

    private fun error(f: HarvestFrame,left: Int,top: Int,size: Int,points: List<Spot>,limit: Int): Int {
        val d = maxOf(1,size/80)
        var total = 0
        var steel = 0
        var white = 0
        var bags = 0
        var roof = 0
        var vents = 0
        var cans = 0
        for (i in points.indices) {
            val p = points[i]
            val x = left+(p.x*size+50)/100
            val y = top+(p.y*size+50)/100
            var red = 0
            var green = 0
            var blue = 0
            for (j in 0..3) {
                val c = f.rgb[(y+if (j<2) -d else d)*f.w+x+if (j%2==0) -d else d]
                red += c shr 16 and 255
                green += c shr 8 and 255
                blue += c and 255
            }
            val r = red/4
            val g = green/4
            val b = blue/4
            if (points===milk) {
                when (i) {
                    0 -> if (maxOf(r,g,b)>90) return limit
                    in 3..8 -> if (r-g>60 && g-b>=21 && r>=145) roof++
                    in 9..11 -> if (b>=r-12 && b>128 && abs(g-b)<26) vents++
                    in 12..17 -> if (r>=182 && g>=163 && b>=134) white++
                    in 18..19 -> if (r-b<38 || b>112) return limit
                    in 20..22 -> if (b>=r-13 && r>113 && abs(g-b)<19) cans++
                }
                if (i==8 && roof<5 || i==11 && vents<2 || i==17 && white<5) return limit
            } else {
                if (i<4 && b-r>=19 && g-r>=6 && b>g) steel++
                if (i==3 && steel<3) return limit
                if (i in 4..6 && r>=194 && g>=185 && b>=151) white++
                if (i==6 && white<3) return limit
                if ((i==13 || i==15 || i==17) && r>=181 && g>=166 && b>=138) bags++
            }
            total += abs(r-p.r)+abs(g-p.g)+abs(b-p.b)
            if (total>=limit) return limit
        }
        return if (cans>=2 || bags>=2) total else limit
    }

    /** Report only what is on the table. An empty table says nothing about the production queue. */
    private fun table(f: HarvestFrame,left: Int,top: Int,size: Int): String {
        var bread = 0
        var wood = 0
        var columns = 0
        for (i in 0 until 18) {
            var gold = 0
            for (j in 0 until 7) {
                val x = left+size*(34+2*i)/100
                val y = top+size*(73+2*j)/100
                val c = f.rgb[y*f.w+x]
                val r = c shr 16 and 255
                val g = c shr 8 and 255
                val b = c and 255
                if (r>165 && g>103 && b<85 && g-b>62) gold++
                if (r in 81..183 && g<130 && b<98 && r-g in 29..77 && g-b in 18..63) wood++
            }
            if (gold>=2) columns++
            bread += gold
        }
        return when {
            bread>=30 && columns>=6 && wood>=8 -> BREAD
            wood>=112 && bread<=1 -> EMPTY
            else -> ""
        }
    }

    /** One instance per supported production building. A menu can only describe a unique
     * machine located at its queue. On ambiguous menus callers still suspend mapping. */
    fun detect(f: HarvestFrame,mask: FrameMask?,slots: ProductionSlots?=null,photo: Boolean=false): List<Detection> {
        val hits = listOfNotNull(
            find(f,mask,slots,photo,if (slots==null) landmarks else selected),
            find(f,mask,slots,photo,milk))
        if (slots!=null && hits.size!=1) return emptyList()
        if (hits.size==2 && hits[0].box.iou(hits[1].box)>.4) return emptyList()
        return hits
    }

    private fun find(f: HarvestFrame,mask: FrameMask?,slots: ProductionSlots?,photo: Boolean,spots: List<Spot>): Detection? {
        val isDairy = spots===milk
        val height = if (isDairy) 86 else 95
        val anchor = spots.first()
        var best = 3*spots.size*21
        var bx = 0
        var by = 0
        var width = 0
        var size = 54
        fun box(x: Int,y: Int,w: Int) =
            ObjectBox((x+w*.5)/f.w,(y+w*height/200.0)/f.h,w.toDouble()/f.w,w*height/100.0/f.h)
        while (size<=f.w && size*height/100<=f.h) {
            val step = maxOf(1,size/(if (slots!=null) 78 else 42))
            val door = (anchor.y*size+50)/100*f.w+(anchor.x*size+50)/100
            val roof = if (isDairy) (size*22+50)/100*f.w+(size*24+50)/100
                else (size*19+50)/100*f.w+(size*37+50)/100
            for (y in 0..f.h-size*height/100 step step) {
                if (slots!=null && !slots.aligned(y,size)) continue
                for (x in 0..f.w-size step step) {
                    val i = y*f.w+x
                    val a = f.rgb[i+door]
                    if (isDairy) {
                        if ((a shr 16 and 255)>82 || (a shr 8 and 255)>78 || (a and 255)>80) continue
                        val c = f.rgb[i+roof]
                        if ((c shr 16 and 255)-(c shr 8 and 255)<62 || (c and 255)>128) continue
                    } else {
                        if (!steel(a)) continue
                        val c = f.rgb[i+roof]
                        if ((c shr 16 and 255)<190 || (c shr 8 and 255)<180 || (c and 255)<145) continue
                    }
                    if (slots!=null && !slots.beside(x,size)) continue
                    val e = error(f,x,y,size,spots,best)
                    if (e>=best) continue
                    // A complete dairy roof can be flush with the top edge. Still require all
                    // landmarks to lie inside the frame and reject any floating-window overlap.
                    val b = box(x,y,size)
                    if (!photo && !b.visible(f,mask,topMargin=if (isDairy) 0.0 else .065)) continue
                    best = e
                    bx = x
                    by = y
                    width = size
                }
            }
            size += maxOf(2,size/16)
        }
        if (width==0) return null
        val bounds = box(bx,by,width)
        val state = when {
            slots!=null -> MENU
            isDairy -> ""
            else -> table(f,bx,by,width)
        }
        val label = if (isDairy) dairy else oven
        return Detection(bounds,label.copy(state=state),WheatVisualState.UNKNOWN,0,Appearance.from(f,bounds.crop(f)))
    }

    fun describe(label: Identity,thai: Boolean): String {
        val type = when (label.id) {
            dairy.id -> dairy
            oven.id -> oven
            else -> return label.name(thai)
        }
        val status = when {
            label.state==MENU -> if (thai) "เปิดเมนูผลิตอยู่" else "Production menu open"
            type==oven && label.state==BREAD -> if (thai) "มีขนมปังบนโต๊ะ" else "Bread on table"
            type==oven && label.state==EMPTY -> if (thai) "โต๊ะว่าง" else "Empty table"
            else -> if (thai) "ยังไม่ทราบสถานะ" else "State unknown"
        }
        return type.name(thai)+" · "+status
    }
}
