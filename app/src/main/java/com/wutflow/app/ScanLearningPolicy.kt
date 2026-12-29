package com.wutflow.app

/** Pure gate for local unconfirmed evidence; no model writes or network. */
internal object ScanLearningPolicy {
    fun eligible(hit:ScanMatch,fit:LayoutFit?,w:Int,h:Int,mask:ScanBox?):Boolean {
        val b=hit.box
        return fit?.stable==true && fit.anchors>=2 && fit.residual<=.15 &&
            hit.layoutPoint!=null && (if(hit.layoutPoint.field) hit.label.category=="crop" else hit.layoutPoint.id==hit.label.id) &&
            hit.vector!=null && hit.score>=.93 &&
            hit.label.category in setOf("machine","building","animal","crop") &&
            hit.label.id!="building.truck" && hit.label.state!="preview" &&
            (hit.label.category!="crop" || hit.label.id=="crop.field_empty" || hit.label.state in setOf("ripe","soil")) &&
            b.x>=3 && b.y>=3 && b.right<=w-3 && b.bottom<=h-3 &&
            b.fits(w,h) && b.w.toLong()*b.h<=w.toLong()*h*.28 && mask?.overlaps(b)!=true
    }
    // One example per class, state and distinct visual scale, not every frame.
    fun bucket(hit:ScanMatch,w:Int,h:Int):String =
        (hit.label.id+"|"+hit.label.state+"|"+(hit.box.w*12/w)+"|"+(hit.box.h*12/h))
            .toByteArray(Charsets.UTF_8).sha256()
}

