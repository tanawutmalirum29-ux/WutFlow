package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PoolBoardSurveyTest {
    // Geometric unit fixture only; not used as real visual or training data.
    private val t=Bounds(80,80,880,480)
    private val holes=PoolPhysics.pockets
    private fun fixture(markers:Boolean=true,omitRail:Int=-1):Pixels {
        val f=Pixels(960,560,IntArray(960*560){0x7a2817})
        fun dot(x:Int,y:Int) {
            for(dy in -2..2)for(dx in -2..2)
                if(dx*dx+dy*dy<=5)f.rgb[(y+dy)*f.w+x+dx]=0xd8d5cf
        }
        if(markers) {
            for(i in 1..7)if(i!=4) {
                if(omitRail!=0)dot(t.l+i*100,t.t-20)
                if(omitRail!=1)dot(t.l+i*100,t.b+20)
            }
            for(i in 1..3) {
                if(omitRail!=2)dot(t.l-20,t.t+i*100)
                if(omitRail!=3)dot(t.r+20,t.t+i*100)
            }
        }
        return f
    }
    private fun detect(f:Pixels=fixture(),pockets:List<V> = holes)=BoardSurvey.read(f,
        Detection(t,pockets,emptyList(),Indicators()))
    @Test fun measuresAllDiamondsAndGrid() {
        val grid=detect()!!
        assertTrue(grid.complete)
        assertEquals(18,grid.diamonds.size)
        assertEquals(9,grid.columns.size)
        assertEquals(5,grid.rows.size)
        assertEquals("A1",grid.cell(V(.1,.1)))
        assertEquals("E3",grid.cell(V(1.1,.6)))
        assertEquals("H4",grid.cell(V(2.0,1.0)))
        assertNull(grid.cell(V(-.01,.5)))
        assertEquals(6,grid.json().getJSONArray("pockets_uv").length())
    }
    @Test fun rejectsMissingPocketsAndUnsupportedRails() {
        assertNull(detect(pockets=holes.dropLast(1)))
        assertNull(detect(fixture(false)))
        assertNull(detect(fixture(omitRail=2)))
    }
    @Test fun maskedUpperRailStillAnchorsGridButDoesNotInventDiamonds() {
        val grid=detect(fixture(omitRail=0))!!
        assertEquals(12,grid.diamonds.size)
        assertFalse(grid.complete)
        assertEquals(0,grid.json().getJSONArray("rail_counts").getInt(0))
        assertEquals("H4",grid.cell(V(1.9,.9)))
    }
    @Test fun pocketOrderIndependent() {
        val a=detect()!!
        val b=detect(pockets=holes.reversed())!!
        assertEquals(a.diamonds,b.diamonds)
        assertEquals(a.columns,b.columns)
    }
    @Test fun painterAndMaskShareTenGridSegments() {
        val grid=detect()!!
        val drawing=RouteDrawing(t,960,560,PoolRoute(emptyList(),"SURVEY"),survey=grid)
        val lines=mutableListOf<Pair<V,V>>()
        GuideInk.lines(drawing){a,b,c->if(c==GuideInk.SURVEY)lines+=a to b}
        assertEquals(10,lines.size)
        assertTrue(lines.all{(a,b)->a.x in t.l.toDouble()..t.r.toDouble() &&
            b.x in t.l.toDouble()..t.r.toDouble() && a.y in t.t.toDouble()..t.b.toDouble() &&
            b.y in t.t.toDouble()..t.b.toDouble()})
    }
    @Test fun countsOnlyMeasuredShotsWithPowerBarAndObservedStroke() {
        val grid=detect()!!
        val state=BoardSurveyCoverage()
        val record=JSONObject().put("observations",JSONObject().put("balls",JSONArray()
            .put(JSONArray(listOf(0,.1,.2,.03,.95)))))
            .put("actual_results",JSONObject()).put("failed_cases","none")
        state.observe(grid,record,true)
        assertEquals(0,state.count)
        record.put("stroke",JSONObject().put("pull",.25))
        state.observe(grid,record,false)
        assertEquals(0,state.count)
        state.observe(grid,record,true)
        assertEquals("A1",record.getString("survey_start_cell"))
        assertEquals(1,state.count)
        state.observe(grid,record,true)
        assertEquals(1,state.count)
    }
}
