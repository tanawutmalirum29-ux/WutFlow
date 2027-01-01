package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test
import java.io.File

/** Optional host replay of the private pairs extracted by tools/wp_grid.py.
 * Android and this test execute the same simulator, fitter and error metrics. */
class GridReplayTest {
    @Test fun replayVerifiedClips() {
        val root=System.getenv("WP_GRID_DIR")
        assumeNotNull(root)
        val dir=File(requireNotNull(root))
        fun read(role:String)=JSONObject(File(dir,"$role.json").readText()).also {
            assertEquals(role,it.getString("role"))
        }
        val fit=read("fit")
        val s=fit.getJSONObject("survey")
        val px=s.getJSONArray("cloth_px")
        fun uv(a:JSONArray)=V(a.getDouble(0)*2,a.getDouble(1))
        val board=BoardSurvey(Bounds(px.getInt(0),px.getInt(1),px.getInt(2),px.getInt(3)),
            List(6){uv(s.getJSONArray("pockets_uv").getJSONArray(it))},
            List(18){s.getJSONArray("diamonds").getJSONObject(it).let{d->
                SurveyDiamond(d.getInt("rail"),d.getInt("step"),d.getJSONArray("pixel").let{V(it.getDouble(0),it.getDouble(1))})
            }},List(9){s.getJSONArray("columns_uv").getDouble(it)*2},List(5){s.getJSONArray("rows_uv").getDouble(it)},
            s.getJSONArray("resolution").getInt(0),s.getJSONArray("resolution").getInt(1))
        fun runs(input:JSONObject,score:(JSONObject,GridRun)->Unit):JSONArray {
            val rows=input.getJSONArray("shots")
            val model=parseModel(input.getJSONObject("model"))
            for(i in 0 until rows.length()) {
                val o=rows.getJSONObject(i)
                if(o.getJSONArray("exclude").length()!=0)continue
                val path=o.getJSONArray("path")
                val mouths=input.optJSONObject("survey")?.getJSONArray("pockets_uv") ?: o.getJSONArray("holes")
                val spin=o.optJSONArray("spin")?.let{V(it.getDouble(0),it.getDouble(1))} ?: V.ZERO
                val run=GridRun(List(path.length()){j->path.getJSONArray(j).let{
                    GridPoint(it.getInt(0),V(it.getDouble(1),it.getDouble(2)))
                }},o.getDouble("radius"),List(6){j->mouths.getJSONArray(j).let{V(it.getDouble(0)*2,it.getDouble(1))}},
                    Shot(o.getDouble("aim"),o.getDouble("measured")/100,spin),model)
                score(o,run)
            }
            return rows
        }
        val normal=JSONObject()
        val equations=GridEquations(normal)
        runs(fit){o,run->
            require(!o.isNull("spin") && run.shot.spin==V.ZERO)
            equations.observe(GridReplay(run,GridFit()))
        }
        val frozen=equations.solve()
        assertTrue(frozen.revision>0)
        val result=JSONObject().put("fit",frozen.json()).put("equations",normal)
        val seed=JSONObject().put("normal",normal).put("model",fit.getJSONObject("model"))
        val book=GridBook(seed)
        var n=0
        fun score(o:JSONObject,run:GridRun):GridReplay {
            val after=GridReplay(run,frozen)
            o.remove("path")
            o.put("observed",run.observed()).put("before",GridReplay(run,GridFit()).json())
                .put("after",after.json())
            return after
        }
        result.put("train",runs(fit){o,run->book.coverage(board,score(o,run));n++})
        seed.put("seed",n)
        seed.put("next",book.choose(board,.0295,model=parseModel(fit.getJSONObject("model")))?.let{"ถัดไป "+it.label()})
        File(dir,"wp-grid-v1.json").writeText(seed.toString(2)+"\n")
        val test=read("test")
        assertNotEquals(fit.getString("sha256"),test.getString("sha256"))
        result.put("test",runs(test){o,run->score(o,run)})
        File(dir,"results.json").writeText(result.toString())
    }
}
