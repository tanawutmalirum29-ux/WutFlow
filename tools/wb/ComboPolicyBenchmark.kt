import com.wutflow.app.block.simulator.*
import java.io.File
import java.util.Random
import java.util.concurrent.Executors
import java.util.concurrent.Callable
data class M(val complete:Int,val empty:Int,val censored:Int,val solverMiss:Int,val invalid:Int,val firstFit:Int,val rejected:Int,val medium:Int,val deep:Int,val nodes:Long,val emptyMoves:Int,val cells:Int,val lines:Int,val proxy:Long,val moveCombo:Long,val trayCombo:Long,val resets:Int,val maxCombo:Int)
fun main(args:Array<String>){
 val toks=File(args[0]).readText().trim().split(Regex("\\s+"))
 val n=toks[0].toInt();val shapes=toks.subList(1,n+1).map(SimShape::parse)
 val num=toks[n+1].toInt();val observed=List(num){i->List(3){j->SimPiece(j,shapes[toks[n+2+3*i+j].toInt()])}}
 val count=args[1].toInt();val rounds=args[2].toInt();val split=args[3].toInt()
 val base=EvalWeights();val conditioned=args[4]=="conditioned"
 fun feasible(b:SimBoard,p:List<SimPiece>):Boolean{
   if(p.isEmpty())return true
   for(a in WbBitboard.legalActions(b,p)){val shape=p.single{it.slot==a.slot}.shape;val after=WbBitboard.apply(b,shape,a.x,a.y)?:error("legal action conflict");if(feasible(after.board,p.filter{it.slot!=a.slot}))return true}
   return false
 }
 fun game(index:Int,w:EvalWeights,policy:WbComboPolicy?=null):M{
  var board=SimBoard.EMPTY;var complete=0;var empty=0;var censored=0;var solverMiss=0;var invalid=0;var firstFit=0;var rejected=0;var medium=0;var deep=0;var nodes=0L;var emptyMoves=0;var cells=0;var lines=0;var c=-1;var tc=-1;var gap=0;var moveCombo=0L;var trayCombo=0L;var resets=0;var maxCombo=0
  for(k in 0 until rounds){
   val rng=Random(20270101L+split*1000003L+index*7919L+k*20813137L)
   var accepted:List<SimPiece>?=null
   for(draw in 0 until 64){
     val p=if(index%2==0)observed[rng.nextInt(num)]else List(3){i->SimPiece(i,shapes[rng.nextInt(shapes.size)])}
     if(!conditioned||feasible(board,p)){accepted=p;if(draw==0)firstFit++;break}
     rejected++
   }
   val pieces=accepted?:run{censored++;break}
   var plan:SearchPlan?=null
   for(cap in listOf(100,500,2000,15000)){
      val result=WbSolver.plan(board,pieces,SearchOptions(timeBudgetMs=5000,nodeBudget=cap,maxAlternatives=0,weights=w,comboPolicy=policy),shapes);nodes+=result.visitedNodes
      if(result.completeBatch){plan=result;if(cap==500)medium++ else if(cap>=2000)deep++;break}
   }
   val full=plan?:run{solverMiss++;break}
   var check=board;var anyClear=false;val slots=mutableSetOf<Int>()
   for(step in full.steps){val shape=pieces.single{it.slot==step.action.slot}.shape;val oracle=WbReference.apply(check,shape,step.action.x,step.action.y)
     if(oracle==null||oracle!=step.result||!slots.add(step.action.slot)){invalid++;break};check=oracle.board;cells+=shape.cellCount;lines+=oracle.clearedLines;if(check.bits==0L)emptyMoves++
    val l=oracle.clearedLines;val extra=shape.cellCount+(if(check.bits==0L)300 else 0);moveCombo+=extra;trayCombo+=extra
    if(l>0){anyClear=true;c=if(c<0)l-1 else c+l;tc=if(tc<0)l-1 else tc+l;gap=0
       val f=if(l==1)1 else l*(l-1)
       fun k(z:Int)=if(z<5)10 else if(z<10)15 else 20
       moveCombo+=1L*k(c)*(c+1)*f;trayCombo+=1L*k(tc)*(tc+1)*f;maxCombo=maxOf(maxCombo,c)
    }else if(++gap>=3){if(c>=0)resets++;c=-1}
   }
   if(invalid>0||slots.size!=3){if(invalid==0)invalid++;break}
   if(!anyClear)tc=-1;board=check;complete++;if(board.bits==0L)empty++
  }
  return M(complete,empty,censored,solverMiss,invalid,firstFit,rejected,medium,deep,nodes,emptyMoves,cells,lines,cells+300L*emptyMoves,moveCombo,trayCombo,resets,maxCombo)
 }
 val pool=Executors.newFixedThreadPool(6)
 try{
  val records=pool.invokeAll((0 until count).map{index->Callable{Triple(game(index,base),game(index,base,WbComboPolicy(2)),game(index,base,WbComboPolicy(4)))}}).map{it.get()}
  fun summary(rows:List<M>)="{\"complete\":${rows.sumOf{it.complete}},\"empty\":${rows.sumOf{it.empty}},\"censored\":${rows.sumOf{it.censored}},\"solver_miss\":${rows.sumOf{it.solverMiss}},\"invalid\":${rows.sumOf{it.invalid}},\"first_fit\":${rows.sumOf{it.firstFit}},\"rejected\":${rows.sumOf{it.rejected}},\"needed_500_nodes\":${rows.sumOf{it.medium}},\"needed_2000_or_15000_nodes\":${rows.sumOf{it.deep}},\"nodes\":${rows.sumOf{it.nodes}},\"empty_moves\":${rows.sumOf{it.emptyMoves}},\"placed_cells\":${rows.sumOf{it.cells}},\"cleared_lines\":${rows.sumOf{it.lines}},\"score_proxy\":${rows.sumOf{it.proxy}},\"combo_move_proxy\":${rows.sumOf{it.moveCombo}},\"combo_tray_proxy\":${rows.sumOf{it.trayCombo}},\"combo_resets\":${rows.sumOf{it.resets}},\"sum_max_combo\":${rows.sumOf{it.maxCombo}}}"
  fun ci(x:List<M>,y:List<M>,metric:(M)->Long):String {val ds=x.indices.map{(metric(y[it])-metric(x[it])).toDouble()};val mean=ds.average();val se=kotlin.math.sqrt(ds.sumOf{(it-mean)*(it-mean)}/(count-1)/count);return "[${mean-1.96*se},${mean+1.96*se}]"}
  val a=records.map{it.first};val b=records.map{it.second};val c=records.map{it.third}
  println("{\"kind\":\"Kotlin_combo_policy_runtime\",\"mode\":\"${args[4]}\",\"seed_split\":$split,\"paired_episodes\":$count,\"round_limit\":$rounds,\"baseline\":${summary(records.map{it.first})},\"strength_2\":${summary(records.map{it.second})},\"strength_4\":${summary(records.map{it.third})},\"combo_move_vs_baseline_ci\":${ci(a,c){it.moveCombo}},\"combo_move_strength4_vs_strength2_ci\":${ci(b,c){it.moveCombo}},\"combo_tray_strength4_vs_strength2_ci\":${ci(b,c){it.trayCombo}},\"complete_strength4_vs_strength2_ci\":${ci(b,c){it.complete.toLong()}}}")
 }finally{pool.shutdown()}
}
