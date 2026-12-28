package com.wutflow.app

/** Similarity is not probability. Lower the scan-only threshold only when an
 * independent, type-specific shape anchor or multi-anchor layout corroborates
 * the top visual result. Never infer a name from position alone. */
internal object ScanEvidencePolicy {
    fun verify(box:ScanBox,result:Neighbors,thresholds:Thresholds,fieldStructure:Boolean=false):Candidate? {
        val best=result.best ?: return null
        if(best.category !in setOf("machine","building","animal","product","crop"))return null
        if(box.hint==ScanHint.LAYOUT && box.expectedId!=best.id &&
            !(box.expectedId=="crop.*" && best.category=="crop"))return null
        if(box.hint==ScanHint.COOP && best.id!="animal.chicken")return null
        if(box.hint==ScanHint.BAKERY && best.id!="machine.bakery")return null
        if(box.hint==ScanHint.SILO && best.id!="building.silo")return null
        if(box.hint==ScanHint.SUGAR && best.id!="machine.sugar_mill")return null
        if(box.hint==ScanHint.POPCORN && best.id!="machine.popcorn_pot")return null
        if(box.hint==ScanHint.PRODUCT && best.category!="product")return null
        if(box.hint==ScanHint.FIELD && (best.category!="crop" || box.expectedId!=best.id))return null
        val candidate=result.choices.firstOrNull { it.label.id==best.id } ?: return null
        val runnerUp=result.choices.firstOrNull { it.label.id!=best.id }
        val independent=box.hint in setOf(ScanHint.COOP,ScanHint.BAKERY,ScanHint.SILO,ScanHint.SUGAR,ScanHint.POPCORN) ||
            (box.hint==ScanHint.LAYOUT && box.strongLayout && (box.expectedId==best.id ||
                box.expectedId=="crop.*" && best.id=="crop.field_empty" && fieldStructure)) ||
            (box.hint==ScanHint.FIELD && box.expectedId==best.id)
        val wellSeparated=runnerUp!=null && result.choices.firstOrNull()?.label?.id==best.id &&
            candidate.cosine-runnerUp.cosine>=maxOf(.10,thresholds.margin)
        val floor=when {
            independent && wellSeparated && best.category!="product" -> .85
            best.category=="product" && box.hint!=ScanHint.PRODUCT -> .93
            else -> .90
        }
        return candidate.takeIf { it.cosine>=maxOf(thresholds.high,floor) }
    }
}
