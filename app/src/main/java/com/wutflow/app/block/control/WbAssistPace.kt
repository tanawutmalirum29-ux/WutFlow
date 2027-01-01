package com.wutflow.app.block.control

/** UI-selectable, local advisory budgets. Each pass must still return a
 * constructive sequence for every remaining piece. Faster is not less safe. */
internal enum class WbAssistPace(val label:String,val stableDelayMs:Long,val changingDelayMs:Long,
    val budgets:List<Pair<Long,Int>>) {
    FAST("เร็ว",180,100,listOf(100L to 50_000,350L to 150_000,1200L to 500_000,4000L to 1_500_000,12000L to 4_000_000,20000L to 10_000_000)),
    BALANCED("สมดุล",260,140,listOf(250L to 120_000,900L to 400_000,3000L to 1_200_000,8000L to 3_000_000,20000L to 10_000_000)),
    DEEP("คิดลึก",420,240,listOf(1000L to 400_000,3000L to 1_500_000,8000L to 3_000_000,20_000L to 10_000_000));
    /** Enough time for a person to see the ghost before the next clean read. */
    val ghostDwellMs:Long get()=when(this){FAST->600L;BALANCED->850L;DEEP->1050L}
    fun next()=entries[(ordinal+1)%entries.size]
    companion object { fun load(value:String?)=entries.firstOrNull{it.name==value}?:BALANCED }
}
