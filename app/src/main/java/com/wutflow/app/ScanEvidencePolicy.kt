package com.wutflow.app

/** Similarity is not probability. Lower the scan-only threshold only when an
 * independent, type-specific shape anchor or multi-anchor layout corroborates
 * the top visual result. Never infer a name from position alone. */
internal object ScanEvidencePolicy {
    fun verify(box:ScanBox,result:Neighbors,thresholds:Thresholds,fieldStructure:Boolean=false):Candidate? {
        val best=result.best ?: return null
        if(best.category !in setOf("machine","building","animal","product","crop","review"))return null
        if(box.hint==ScanHint.LAYOUT && box.expectedId!=best.id &&
            !(box.expectedId=="crop.*" && best.category=="crop"))return null
        if(box.hint==ScanHint.COOP && best.id!="animal.chicken")return null
        if(box.hint==ScanHint.COW && best.id!="animal.cow")return null
        if(best.id=="building.truck")return null
        // A manually taught generic planted state is read-only and may only
        // corroborate an already registered bed, never identify a plant or tool.
        if(best.id=="crop.field_planted" &&
            !(box.hint==ScanHint.LAYOUT && box.strongLayout && box.expectedId=="crop.*"))return null
        if(box.hint==ScanHint.BOARD && best.id!=OrderBoardEvidence.ID)return null
        if(best.id==OrderBoardEvidence.ID && box.hint !in setOf(ScanHint.BOARD,ScanHint.LAYOUT))return null
        if(box.hint==ScanHint.BAKERY && best.id!="machine.bakery")return null
        if(box.hint==ScanHint.SILO && best.id!="building.silo")return null
        if(box.hint==ScanHint.OBJECT && box.expectedId in setOf("building.barn","building.farmhouse","machine.salad_bar","machine.sushi_bar","building.shop") && best.id!=box.expectedId)return null
        if(box.hint==ScanHint.SUGAR && best.id!="machine.sugar_mill")return null
        if(box.hint==ScanHint.POPCORN && best.id!="machine.popcorn_pot")return null
        if(box.hint==ScanHint.DAIRY && best.id!="machine.dairy")return null
        if(box.hint==ScanHint.PRODUCT && best.category!="product")return null
        if(box.hint==ScanHint.FIELD && (best.category!="crop" || box.expectedId!=best.id))return null
        val candidate=result.choices.firstOrNull { it.label.id==best.id } ?: return null
        val runnerUp=result.choices.firstOrNull { it.label.id!=best.id }
        // Sugar mill is visually close to the unrelated red/blue machine.
        // It must have its distinctive body/roller proposal or verified farm
        // placement. Generic sliding-window similarity alone is not enough.
        if(best.id=="machine.sugar_mill" && box.hint!=ScanHint.SUGAR &&
            !(box.hint==ScanHint.LAYOUT && box.strongLayout && box.expectedId==best.id))return null
        if(best.id=="machine.dairy" && box.hint!=ScanHint.DAIRY && !(box.hint==ScanHint.LAYOUT && box.strongLayout && box.expectedId==best.id))return null
        val independent=box.hint in setOf(ScanHint.COOP,ScanHint.COW,ScanHint.BOARD,ScanHint.BAKERY,ScanHint.SILO,ScanHint.SUGAR,ScanHint.POPCORN,ScanHint.DAIRY) ||
            (box.hint==ScanHint.LAYOUT && box.strongLayout && (box.expectedId==best.id ||
                box.expectedId=="crop.*" && best.id=="crop.field_empty" && fieldStructure)) ||
            (box.hint==ScanHint.FIELD && box.expectedId==best.id)
        val wellSeparated=runnerUp!=null && result.choices.firstOrNull()?.label?.id==best.id &&
            candidate.cosine-runnerUp.cosine>=maxOf(if(box.hint==ScanHint.LAYOUT && box.strongLayout) .07 else .10,thresholds.margin)
        if(best.id in setOf("crop.cotton","crop.pumpkin") && !(box.hint==ScanHint.FIELD && box.expectedId==best.id || box.hint==ScanHint.LAYOUT && box.strongLayout && box.expectedId=="crop.*"))return null
        if(best.id in setOf("building.farmhouse","machine.sushi_bar","building.shop") && (!wellSeparated || box.expectedId!=best.id))return null
        if(best.id==BakeryEvidence.ID && (!independent || !wellSeparated))return null
        val floor=when {
            best.category=="review" -> .93
            independent && wellSeparated && best.category!="product" -> .85
            best.category=="product" && box.hint!=ScanHint.PRODUCT -> .93
            else -> .90
        }
        return candidate.takeIf { it.cosine>=maxOf(thresholds.high,floor) }
    }
}
