package com.wutflow.app.block.simulator

import com.wutflow.app.block.wbObservedDiagonal

/** Screen-independent, upright logical grid. Bit y*8+x; row 0 is top. */
data class SimBoard(val bits: Long) {
    operator fun get(x: Int, y: Int): Boolean {
        require(x in 0..7 && y in 0..7)
        return bits and (1L shl (8*y+x)) != 0L
    }
    val occupiedCells: Int get() = java.lang.Long.bitCount(bits)
    fun toHex(): String = bits.toULong().toString(16).padStart(16, '0')
    fun toRows(): List<String> = List(8) { y -> (0..7).joinToString("") { x -> if (get(x,y)) "1" else "0" } }
    companion object {
        val EMPTY = SimBoard(0L)
        fun fromHex(hex: String): SimBoard {
            require(hex.matches(Regex("[0-9a-fA-F]{16}"))) { "Expected unsigned hex16" }
            return SimBoard(hex.toULong(16).toLong())
        }
        fun fromRows(rows: List<String>): SimBoard {
            require(rows.size==8 && rows.all { it.length==8 && it.all { c -> c=='0' || c=='1' } })
            var bits=0L
            for(y in 0..7) for(x in 0..7) if(rows[y][x]=='1') bits=bits or (1L shl (8*y+x))
            return SimBoard(bits)
        }
    }
}

/** Parses an exact supplied, normalized oriented mask. Never rotates, reflects,
 * manufactures an identity, or says the mask was seen in a real game. */
class SimShape private constructor(val mask:String, val rows:List<String>) {
    val width=rows[0].length
    val height=rows.size
    val cellCount=rows.sumOf { row -> row.count { it=='1' } }
    internal data class Anchor(val x:Int,val y:Int,val bits:Long)
    internal val anchors:List<Anchor> = buildList {
        for(y in 0..8-height) for(x in 0..8-width) {
            var b=0L
            for(dy in rows.indices) for(dx in rows[dy].indices) {
                if(rows[dy][dx]=='1') b=b or (1L shl ((y+dy)*8+x+dx))
            }
            add(Anchor(x,y,b))
        }
    }
    override fun equals(other:Any?) = other is SimShape && mask==other.mask
    override fun hashCode()=mask.hashCode()
    override fun toString()=mask
    companion object {
        fun parse(mask:String):SimShape {
            val rows=mask.split('/')
            require(rows.size in 1..8 && rows[0].length in 1..8 && rows.all { it.length==rows[0].length && it.all { c->c=='0'||c=='1' } }) { "Invalid mask dimensions or characters" }
            require(rows.first().contains('1') && rows.last().contains('1') &&
                rows.any{it.first()=='1'} && rows.any{it.last()=='1'}) { "Mask must be normalized and nonempty" }
            // Orthogonal geometry, except exact corner-chain orientations observed in real play.
            val on=rows.flatMapIndexed{y,row->row.mapIndexedNotNull{x,c->if(c=='1') 8*y+x else null}}.toSet()
            val seen=mutableSetOf(on.first())
            val queue=ArrayDeque<Int>();queue.add(on.first())
            while(queue.isNotEmpty()) {
                val p=queue.removeFirst();val x=p%8;val y=p/8
                for((dx,dy) in arrayOf(-1 to 0,1 to 0,0 to -1,0 to 1)) {
                    val nx=x+dx;val ny=y+dy
                    if(nx in 0..7 && ny in 0..7) {val n=ny*8+nx;if(n in on && seen.add(n))queue.add(n)}
                }
            }
            require(seen.size==on.size || wbObservedDiagonal(mask)) { "Disconnected mask" }
            return SimShape(mask, rows.toList())
        }
    }
}
data class SimPiece(val slot:Int,val shape:SimShape) { init {require(slot in 0..2)} }
data class SimAction(val slot:Int,val x:Int,val y:Int)
data class SimResult(val board:SimBoard,val clearedRowsMask:Int,val clearedColsMask:Int,val removedCells:Int) {
    val clearedLines:Int get()=Integer.bitCount(clearedRowsMask)+Integer.bitCount(clearedColsMask)
}

/** Optimized immutable rules: check both axes on the same post-placement board;
 * clear the union, so the intersection is counted exactly once. No score. */
object WbBitboard {
    private val rows=LongArray(8){0xffL shl (it*8)}
    private val cols=LongArray(8){0x0101010101010101L shl it}
    fun apply(board:SimBoard,shape:SimShape,x:Int,y:Int):SimResult? {
        if(x<0||y<0||x>8-shape.width||y>8-shape.height)return null
        val a=shape.anchors[y*(9-shape.width)+x]
        return applyAnchor(board,a)
    }
    internal fun applyAnchor(board:SimBoard,a:SimShape.Anchor):SimResult? {
        if(board.bits and a.bits != 0L)return null
        val placed=board.bits or a.bits
        var union=0L;var rm=0;var cm=0
        for(i in 0..7) {
            val r=rows[i];val c=cols[i]
            if(placed and r==r){rm=rm or (1 shl i);union=union or r}
            if(placed and c==c){cm=cm or (1 shl i);union=union or c}
        }
        return SimResult(SimBoard(placed and union.inv()),rm,cm,java.lang.Long.bitCount(union))
    }
    fun legalActions(board:SimBoard,pieces:List<SimPiece>):List<SimAction> = pieces.flatMap { p ->
        p.shape.anchors.filter { it.bits and board.bits==0L }.map { SimAction(p.slot,it.x,it.y) }
    }
    fun gameOver(board:SimBoard,pieces:List<SimPiece>):Boolean = pieces.isNotEmpty() &&
        pieces.none { p -> p.shape.anchors.any { it.bits and board.bits==0L } }
    /** Non-mutating replay. Reject duplicate slots and every illegal action. */
    fun replay(board:SimBoard,pieces:List<SimPiece>,actions:List<SimAction>):List<PlanStep>? {
        if(pieces.size>3 || pieces.map{it.slot}.distinct().size!=pieces.size)return null
        var state=board
        val remaining=pieces.associateBy{it.slot}.toMutableMap()
        val steps=mutableListOf<PlanStep>()
        for(action in actions) {
            val p=remaining.remove(action.slot)?:return null
            val result=apply(state,p.shape,action.x,action.y)?:return null
            val a=p.shape.anchors[action.y*(9-p.shape.width)+action.x]
            steps+=PlanStep(action,p.shape,state,SimBoard(state.bits or a.bits),result)
            state=result.board
        }
        return steps.toList()
    }
    internal fun lineReadiness(bits:Long):Int = rows.sumOf{r->java.lang.Long.bitCount(bits and r).let{it*it}}+
        cols.sumOf{c->java.lang.Long.bitCount(bits and c).let{it*it}}
}

/** Independent cell-matrix oracle for differential verification. */
object WbReference {
    fun apply(board:SimBoard,shape:SimShape,x:Int,y:Int):SimResult? {
        if(x<0||y<0||x>8-shape.width||y>8-shape.height)return null
        val cells=Array(8){yy->BooleanArray(8){xx->board[xx,yy]}}
        for(dy in shape.rows.indices) for(dx in shape.rows[dy].indices) {
            if(shape.rows[dy][dx]=='1') {
                if(cells[y+dy][x+dx])return null
                cells[y+dy][x+dx]=true
            }
        }
        val fullRows=BooleanArray(8){yy->cells[yy].all{it}}
        val fullCols=BooleanArray(8){xx->(0..7).all{yy->cells[yy][xx]}}
        var rm=0;var cm=0;var removed=0
        for(i in 0..7) {if(fullRows[i])rm=rm or (1 shl i);if(fullCols[i])cm=cm or (1 shl i)}
        for(yy in 0..7)for(xx in 0..7)if(fullRows[yy]||fullCols[xx]){
            if(cells[yy][xx])removed++
            cells[yy][xx]=false
        }
        val after=SimBoard.fromRows(cells.map{row->row.joinToString(""){if(it)"1" else "0"}})
        return SimResult(after,rm,cm,removed)
    }
}
