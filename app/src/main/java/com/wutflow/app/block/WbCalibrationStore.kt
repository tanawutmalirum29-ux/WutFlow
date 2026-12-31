package com.wutflow.app.block

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** App-private, per-installation profiles; exact package, geometry and
 * orientation form the identity. A manual save advances layout revision. */
internal class WbCalibrationStore(context:Context) {
    private val prefs=context.getSharedPreferences("wb-calibration-v1",Context.MODE_PRIVATE)
    private fun key(g:WbGeometry)=listOf(g.packageId,g.screenWidth,g.screenHeight,g.rotation,g.viewport.left,g.viewport.top,g.viewport.right,g.viewport.bottom).joinToString(":")
    fun load(g:WbGeometry):WbCalibration?=runCatching {
        val json=JSONObject(prefs.getString(key(g),null)?:return null)
        require(json.getInt("schema_version")==1)
        val saved=readRect(json.getJSONArray("viewport"))
        require(saved==g.viewport)
        val regions=json.getJSONObject("regions")
        val r=WbRegion.entries.mapNotNull { region ->
            if(regions.has(region.name))region to readRect(regions.getJSONArray(region.name)) else null
        }.toMap()
        WbCalibration(g,json.getInt("layout_revision"),r).takeIf{it.issue(requireCore=false)==null}
    }.getOrNull()
    fun save(g:WbGeometry,regions:Map<WbRegion,WbRect>):WbCalibration? {
        val revision=(load(g)?.layoutRevision?:0)+1
        val profile=WbCalibration(g,revision,regions.toMap())
        if(profile.issue()!=null)return null
        val data=JSONObject().put("schema_version",1).put("layout_revision",revision).put("viewport",g.viewport.toJson())
        val r=JSONObject()
        for((kind,area) in regions)r.put(kind.name,area.toJson())
        data.put("regions",r)
        return if(prefs.edit().putString(key(g),data.toString()).commit())profile else null
    }
    fun forget(g:WbGeometry){prefs.edit().remove(key(g)).apply()}
    private fun readRect(a:JSONArray):WbRect {
        require(a.length()==4)
        return WbRect(a.getDouble(0),a.getDouble(1),a.getDouble(2),a.getDouble(3)).also{require(it.valid)}
    }
}
internal fun WbRect.toJson()=JSONArray(listOf(left,top,right,bottom))
