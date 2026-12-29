package com.wutflow.app

/** Saved-image scan uses the same visual evidence and farm registration as live scan.
 * No tracking votes are manufactured from repeated copies of the same frame. All hits are suggestions. */
internal object ReviewImageScan {
    fun scan(frame:HarvestFrame):List<ScanMatch> {
        val hits=mutableListOf<ScanMatch>()
        fun candidates(boxes:List<ScanBox>,limit:Int) {
            var remaining=boxes.distinct().take(limit)
            while(remaining.isNotEmpty()) {
                val result=VisionBrain.screenScan(frame,remaining)
                if(result.checked<=0)break
                hits+=result.matches
                remaining=remaining.drop(result.checked)
            }
        }
        candidates(VisionBrain.proposalBoxes(frame),180)
        candidates(ScreenObjectScan.windows(frame.w,frame.h),96)
        fun unique():List<ScanMatch> {
            val found=mutableListOf<ScanMatch>()
            for(hit in hits.sortedByDescending { it.score }) if(found.none { hit.box.sameObject(it.box) })found+=hit
            return found
        }
        val map=VisionBrain.farmTemplate()
        val first=unique()
        candidates(StandardFarmLayout.proposals(map,first,frame.w,frame.h),48)
        val visible=unique()
        val fit=StandardFarmLayout.fit(map,visible,frame.w,frame.h)
        val hitsBySlot=StandardFarmLayout.assign(map,visible,frame.w,frame.h,fit)
        val fragments=MappedPlotScan.fragments(frame,null,map,fit,hitsBySlot)
        val expanded=fragments.mapNotNull{it.layoutPoint?.slot}.toSet()
        return (hitsBySlot.filterNot{it.layoutPoint?.slot in expanded}+fragments)
            .sortedWith(compareBy({it.box.y},{it.box.x}))
    }
    fun crop(frame:HarvestFrame,b:CropRegion):HarvestFrame {
        require(b.width>=12 && b.height>=12 && b.x>=0 && b.y>=0 && b.x+b.width<=frame.w && b.y+b.height<=frame.h)
        return HarvestFrame(b.width,b.height,IntArray(b.width*b.height){i -> frame.rgb[(b.y+i/b.width)*frame.w+b.x+i%b.width]})
    }
    // Bound PNG size before computing the vector so the server sees the same crop as the model.
    fun forStorage(frame:HarvestFrame):HarvestFrame {
        val longest=maxOf(frame.w,frame.h)
        if(longest<=512)return frame
        val w=(frame.w.toLong()*512/longest).toInt();val h=(frame.h.toLong()*512/longest).toInt()
        require(minOf(w,h)>=12)
        return HarvestFrame(w,h,IntArray(w*h){i -> frame.rgb[((i/w).toLong()*frame.h/h).toInt()*frame.w+((i%w).toLong()*frame.w/w).toInt()]})
    }
    fun guess(frame:HarvestFrame,current:VisionState):Neighbors {
        val initial=current.explicitReview.search(current.release.key,current.release.engine.extract(frame))
        val result=MuffinColorReview.review(frame,initial,current.explicitReview.labels.map { it.id }.toSet(),current.explicitReview.thresholds)
        return TeachingLabels.nameNeighbors(BakeryEvidence.review(frame,result.neighbors),current.explicitReview.thresholds)
    }
    // Explicit corrections only. They become review examples after confirmation
    // and cannot alias the bakery's permanent machine ID.
    val ovenCorrections by lazy { listOf(
        custom("เตาอบพาย").copy(en="Pie oven"),
        custom("เตาอบเค้ก").copy(en="Cake oven")
    ) }

    fun custom(name:String):Identity {
        val value=name.trim(); require(value.length in 1..70 && value.none(Char::isISOControl))
        return Identity("review."+value.lowercase().toByteArray(Charsets.UTF_8).sha256().take(32),value,value,"review",Place.OTHER)
    }
}
