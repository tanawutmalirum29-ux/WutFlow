package com.wutflow.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/** Coordinates belong only to a particular calibrated viewport/reference image,
 * in millionths of its width/height. They are NOT Android touch coordinates.
 */
data class CalibrationPoint(val x:Int,val y:Int)
data class CalibrationQuad(val corners:List<CalibrationPoint>)
data class CalibrationSample(val point:CalibrationPoint,val elapsedMs:Int)
enum class CalibrationPathKind { NONE, MANUAL, SERPENTINE }
enum class CalibrationAxis { ROWS, COLUMNS }
data class CalibrationGroup(
    val id:String,val name:String,val quad:CalibrationQuad,
    val firstPlot:CalibrationPoint?=null,val cropChoice:CalibrationPoint?=null,
    val path:List<CalibrationSample> = emptyList(),
    val pathKind:CalibrationPathKind=CalibrationPathKind.NONE,
    val rows:Int=3,val columns:Int=5,val axis:CalibrationAxis=CalibrationAxis.ROWS,val startCorner:Int=0
)
data class CalibrationViewport(
    val id:String,val name:String,val referenceId:String?,val width:Int,val height:Int,
    val zoomNote:String="",val groups:List<CalibrationGroup> = emptyList()
)
data class CalibrationBook(val viewports:List<CalibrationViewport> = emptyList())

object CalibrationGeometry {
    const val SCALE=1_000_000
    const val MAX_SAMPLES=512
    const val MAX_PATH_MS=30_000
    const val MAX_GRID_POINTS=144
    fun pointValid(p:CalibrationPoint)=p.x in 0..SCALE&&p.y in 0..SCALE
    private fun cross(a:CalibrationPoint,b:CalibrationPoint,c:CalibrationPoint):Long=
        (b.x-a.x).toLong()*(c.y-a.y).toLong()-(b.y-a.y).toLong()*(c.x-a.x).toLong()
    fun valid(quad:CalibrationQuad):Boolean{
        val p=quad.corners
        if(p.size!=4||p.any{!pointValid(it)}||p.distinct().size!=4)return false
        val turns=p.indices.map{cross(p[it],p[(it+1)%4],p[(it+2)%4])}
        if(!(turns.all{it>0}||turns.all{it<0}))return false
        val area=p.indices.sumOf{p[it].x.toLong()*p[(it+1)%4].y-p[(it+1)%4].x.toLong()*p[it].y}
        if(abs(area)<40_000_000L)return false
        return p.indices.all{idx->
            val a=p[idx];val b=p[(idx+1)%4]
            val dx=(a.x-b.x).toLong();val dy=(a.y-b.y).toLong()
            dx*dx+dy*dy>=1_000_000L
        }
    }
    fun contains(quad:CalibrationQuad,point:CalibrationPoint):Boolean{
        if(!valid(quad)||!pointValid(point))return false
        val p=quad.corners
        val edges=p.indices.map{cross(p[it],p[(it+1)%4],point)}
        return edges.all{it>=0L}||edges.all{it<=0L}
    }
    fun defaultQuad()=CalibrationQuad(listOf(
        CalibrationPoint(280_000,320_000),CalibrationPoint(720_000,320_000),
        CalibrationPoint(720_000,680_000),CalibrationPoint(280_000,680_000)))
    fun corner(quad:CalibrationQuad,index:Int,value:CalibrationPoint):CalibrationQuad {
        if(index !in 0..3||!pointValid(value)||!valid(quad))return quad
        val changed=CalibrationQuad(quad.corners.mapIndexed{i,p->if(i==index)value else p})
        return if(valid(changed))changed else quad
    }
    fun translate(quad:CalibrationQuad,deltaX:Int,deltaY:Int):CalibrationQuad{
        if(!valid(quad))return quad
        val corners=quad.corners
        val dx=deltaX.coerceIn(-corners.minOf{it.x},SCALE-corners.maxOf{it.x})
        val dy=deltaY.coerceIn(-corners.minOf{it.y},SCALE-corners.maxOf{it.y})
        return CalibrationQuad(corners.map{CalibrationPoint(it.x+dx,it.y+dy)})
    }
    private fun bilinear(q:CalibrationQuad,u:Double,v:Double):CalibrationPoint{
        val a=q.corners[0];val b=q.corners[1];val c=q.corners[2];val d=q.corners[3]
        fun coordinate(x0:Int,x1:Int,x2:Int,x3:Int)=
            ((1-u)*(1-v)*x0+u*(1-v)*x1+u*v*x2+(1-u)*v*x3).roundToInt()
        return CalibrationPoint(coordinate(a.x,b.x,c.x,d.x),coordinate(a.y,b.y,c.y,d.y))
    }
    fun serpentine(group:CalibrationGroup):List<CalibrationSample>{
        require(valid(group.quad))
        require(group.rows in 1..20&&group.columns in 1..20&&group.rows*group.columns<=MAX_GRID_POINTS)
        require(group.startCorner in 0..3)
        val rowStartTop=group.startCorner==0||group.startCorner==1
        val colStartLeft=group.startCorner==0||group.startCorner==3
        fun indices(n:Int,ascending:Boolean)=if(ascending)(0 until n).toList()else(n-1 downTo 0).toList()
        val cells=mutableListOf<CalibrationPoint>()
        fun add(r:Int,c:Int){cells+=bilinear(group.quad,(c+.5)/group.columns,(r+.5)/group.rows)}
        if(group.axis==CalibrationAxis.ROWS){
            indices(group.rows,rowStartTop).forEachIndexed{i,r->
                indices(group.columns,if(i%2==0)colStartLeft else !colStartLeft).forEach{c->add(r,c)}
            }
        }else{
            indices(group.columns,colStartLeft).forEachIndexed{i,c->
                indices(group.rows,if(i%2==0)rowStartTop else !rowStartTop).forEach{r->add(r,c)}
            }
        }
        val start=group.firstPlot?.takeIf{contains(group.quad,it)}
        val ordered=if(start==null)cells else listOf(start)+cells.filter{it!=start}
        return ordered.mapIndexed{i,p->CalibrationSample(p,i*120)}
    }
}

object CalibrationValidation {
    const val MAX_VIEWPORTS=12
    const val MAX_GROUPS_PER_VIEW=12
    const val MAX_GROUPS_TOTAL=48
    const val MAX_TOTAL_SAMPLES=6_000
    const val MAX_FILE_BYTES=384_000
    private val id=Regex("[A-Za-z0-9_-]{1,80}")
    private val imageId=Regex("[A-Za-z0-9_-]{1,180}\\.png")
    private fun name(n:String)=n.isNotBlank()&&n.length<=64&&n.none{it.isISOControl()}
    fun check(book:CalibrationBook):Boolean {
        val views=book.viewports
        if(views.size>MAX_VIEWPORTS||views.map{it.id}.distinct().size!=views.size)return false
        var groups=0
        var samples=0
        val groupIds=mutableSetOf<String>()
        for(view in views){
            if(!id.matches(view.id)||!name(view.name)||view.width !in 1..8192||view.height !in 1..8192||
                view.referenceId?.let{!imageId.matches(it)}==true||view.zoomNote.length>80||view.zoomNote.any{it.isISOControl()}||
                view.groups.size>MAX_GROUPS_PER_VIEW)return false
            for(group in view.groups){
                groups++;samples+=group.path.size
                if(groups>MAX_GROUPS_TOTAL||samples>MAX_TOTAL_SAMPLES||!id.matches(group.id)||!groupIds.add(group.id)||!name(group.name)||
                    !CalibrationGeometry.valid(group.quad)||group.rows !in 1..20||group.columns !in 1..20||
                    group.rows*group.columns>CalibrationGeometry.MAX_GRID_POINTS||group.startCorner !in 0..3)return false
                if(group.firstPlot?.let{!CalibrationGeometry.contains(group.quad,it)}==true||
                    group.cropChoice?.let{!CalibrationGeometry.pointValid(it)}==true)return false
                val path=group.path
                if(group.pathKind==CalibrationPathKind.NONE){if(path.isNotEmpty())return false}
                else{
                    if(path.isEmpty()||path.size>CalibrationGeometry.MAX_SAMPLES||path.first().elapsedMs!=0||
                        path.any{!CalibrationGeometry.pointValid(it.point)||it.elapsedMs !in 0..CalibrationGeometry.MAX_PATH_MS}||
                        path.zipWithNext().any{(a,b)->a.elapsedMs>b.elapsedMs})return false
                    if(group.pathKind==CalibrationPathKind.SERPENTINE&&path.any{!CalibrationGeometry.contains(group.quad,it.point)})return false
                    if(group.pathKind==CalibrationPathKind.MANUAL&&(path.size<2||path.none{CalibrationGeometry.contains(group.quad,it.point)}))return false
                }
            }
        }
        return true
    }
}

/** Versioned JSON, strict types, bounded collection sizes and no external paths. */
object CalibrationJson {
    fun encode(book:CalibrationBook):String{
        require(CalibrationValidation.check(book)){"Invalid calibration"}
        val json=JSONObject().put("version",1).put("viewports",JSONArray(book.viewports.map(::viewportJson))).toString()
        require(json.toByteArray(Charsets.UTF_8).size<=CalibrationValidation.MAX_FILE_BYTES)
        return json
    }
    fun decode(source:String):CalibrationBook?{
        if(source.toByteArray(Charsets.UTF_8).size>CalibrationValidation.MAX_FILE_BYTES||!safeDepth(source))return null
        return try{
            val t=JSONTokener(source);val root=t.nextValue() as JSONObject
            require(t.nextClean()=='\u0000');root.exact("version","viewports");require(root.integer("version")==1)
            val a=root.getJSONArray("viewports");require(a.length()<=CalibrationValidation.MAX_VIEWPORTS)
            val book=CalibrationBook(List(a.length()){parseViewport(a.getJSONObject(it))})
            book.takeIf(CalibrationValidation::check)
        }catch(_:Exception){null}
    }
    private fun safeDepth(s:String):Boolean{
        var quoted=false;var escaped=false;val stack=ArrayDeque<Char>()
        for(c in s){
            if(quoted){when{escaped->escaped=false;c=='\\'->escaped=true;c=='"'->quoted=false};continue}
            when(c){'"'->quoted=true
                '{','['->{stack.addLast(c);if(stack.size>12)return false}
                '}',']'->{val a=stack.removeLastOrNull()?:return false;if((c=='}'&&a!='{')||(c==']'&&a!='['))return false}
            }
        }
        return !quoted&&stack.isEmpty()
    }
    private fun JSONObject.exact(vararg keys:String){require(this.keys().asSequence().toSet()==keys.toSet())}
    private fun JSONObject.string(k:String)=get(k) as String
    private fun JSONObject.integer(k:String):Int{
        val n=get(k) as Number;require(n.toDouble().isFinite()&&n.toDouble()==n.toInt().toDouble());return n.toInt()
    }
    private fun pointJson(p:CalibrationPoint)=JSONObject().put("x",p.x).put("y",p.y)
    private fun parsePoint(o:JSONObject):CalibrationPoint{o.exact("x","y");return CalibrationPoint(o.integer("x"),o.integer("y"))}
    private fun JSONObject.optionalPoint(k:String)=if(isNull(k))null else parsePoint(getJSONObject(k))
    private fun viewportJson(v:CalibrationViewport)=JSONObject().put("id",v.id).put("name",v.name)
        .put("referenceId",v.referenceId?:JSONObject.NULL).put("width",v.width).put("height",v.height)
        .put("zoomNote",v.zoomNote).put("groups",JSONArray(v.groups.map(::groupJson)))
    private fun groupJson(g:CalibrationGroup)=JSONObject().put("id",g.id).put("name",g.name)
        .put("quad",JSONArray(g.quad.corners.map(::pointJson))).put("firstPlot",g.firstPlot?.let(::pointJson)?:JSONObject.NULL)
        .put("cropChoice",g.cropChoice?.let(::pointJson)?:JSONObject.NULL)
        .put("path",JSONArray(g.path.map{JSONObject().put("point",pointJson(it.point)).put("elapsedMs",it.elapsedMs)}))
        .put("pathKind",g.pathKind.name).put("rows",g.rows).put("columns",g.columns).put("axis",g.axis.name).put("startCorner",g.startCorner)
    private fun parseViewport(o:JSONObject):CalibrationViewport{
        o.exact("id","name","referenceId","width","height","zoomNote","groups")
        val a=o.getJSONArray("groups");require(a.length()<=CalibrationValidation.MAX_GROUPS_PER_VIEW)
        return CalibrationViewport(o.string("id"),o.string("name"),if(o.isNull("referenceId"))null else o.string("referenceId"),
            o.integer("width"),o.integer("height"),o.string("zoomNote"),List(a.length()){parseGroup(a.getJSONObject(it))})
    }
    private fun parseGroup(o:JSONObject):CalibrationGroup{
        o.exact("id","name","quad","firstPlot","cropChoice","path","pathKind","rows","columns","axis","startCorner")
        val q=o.getJSONArray("quad");require(q.length()==4)
        val p=o.getJSONArray("path");require(p.length()<=CalibrationGeometry.MAX_SAMPLES)
        return CalibrationGroup(o.string("id"),o.string("name"),CalibrationQuad(List(4){parsePoint(q.getJSONObject(it))}),
            o.optionalPoint("firstPlot"),o.optionalPoint("cropChoice"),List(p.length()){i->
                val s=p.getJSONObject(i);s.exact("point","elapsedMs");CalibrationSample(parsePoint(s.getJSONObject("point")),s.integer("elapsedMs"))
            },CalibrationPathKind.valueOf(o.string("pathKind")),o.integer("rows"),o.integer("columns"),
            CalibrationAxis.valueOf(o.string("axis")),o.integer("startCorner"))
    }
}

/** Single app-private metadata file. Overlay and image editor share update(),
 * which serializes read-modify-write so a concurrent viewport is not lost.
 */
class CalibrationStore(context:Context){
    private val data=File(context.filesDir,"plot-calibration-v1.json")
    companion object{private val gate=Any()}
    fun load():CalibrationBook=synchronized(gate){read()}
    fun save(book:CalibrationBook)=synchronized(gate){write(book)}
    fun update(transform:(CalibrationBook)->CalibrationBook):CalibrationBook=synchronized(gate){
        val changed=transform(read());write(changed);changed
    }
    private fun read():CalibrationBook{
        if(!data.isFile)return CalibrationBook()
        require(data.length()<=CalibrationValidation.MAX_FILE_BYTES){"Calibration metadata too large"}
        return CalibrationJson.decode(data.readText(Charsets.UTF_8))?:error("Invalid calibration metadata")
    }
    private fun write(book:CalibrationBook){
        val json=CalibrationJson.encode(book)
        val temp=File(data.parentFile,"plot-calibration-v1.tmp")
        try{temp.writeText(json,Charsets.UTF_8);check(temp.renameTo(data)){"Calibration save failed"}}
        finally{temp.delete()}
    }
}
