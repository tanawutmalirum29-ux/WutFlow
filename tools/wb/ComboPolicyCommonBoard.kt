import com.wutflow.app.block.simulator.*
import java.io.File
import java.util.Random
fun main(args:Array<String>){
 val t=File(args[0]).readText().trim().split(Regex("\\s+"))
 val n=t[0].toInt();val corpus=t.subList(1,n+1).map(SimShape::parse)
 val m=t[n+1].toInt();val observed=List(m){i->List(3){j->SimPiece(j,corpus[t[n+2+3*i+j].toInt()])}}
 var b=SimBoard.EMPTY;var matched=0;var confidence=0;var wins=0;var losses=0;var ties=0;var invalid=0;var skips=0;var empty=0
 val random=Random(20270101139)
 val p=WbComboPolicy(2)
 fun search(b:SimBoard,ps:List<SimPiece>,w:WbComboPolicy?)=WbSolver.plan(b,ps,SearchOptions(timeBudgetMs=5000,nodeBudget=2000,maxAlternatives=0,comboPolicy=w),corpus)
 repeat(2048){
   val ps=observed[random.nextInt(m)]
   val a=search(b,ps,null)
   if(!a.completeBatch){skips++;b=SimBoard.EMPTY;return@repeat}
   val c=search(b,ps,p)
   if(!c.completeBatch){invalid++;b=a.steps.last().result.board;return@repeat}
   matched++
   var x=b
   for(s in c.steps){val r=WbReference.apply(x,s.shape,s.action.x,s.action.y);if(r!=s.result){invalid++;break};x=s.result.board}
   if(a.emptyFinish&& !c.emptyFinish)empty++
   val sa=p.utility(a.steps.map{it.result.clearedLines});val sc=p.utility(c.steps.map{it.result.clearedLines})
   if(sc>sa)wins++ else if(sc<sa)losses++ else ties++
   if(a.steps.map{it.action}!=c.steps.map{it.action})confidence++
   b=a.steps.last().result.board
 }
 println("{\"same_board_tray\":$matched,\"skipped_baseline_cutoff_or_no_solution\":$skips,\"different_plans\":$confidence,\"proxy_improved\":$wins,\"proxy_lower\":$losses,\"proxy_same\":$ties,\"candidate_incomplete_or_invalid\":$invalid,\"baseline_empty_not_candidate\":$empty}")
}
