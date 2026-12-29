package com.wutflow.app

/** One visible crop name, separate visual representations underneath.
 * An inventory icon describes the product, not proof of a ripe bed.
 * The original IDs remain unchanged for existing models, local memory and relay. */
internal object TeachingLabels {
    private data class Crop(val id:String,val th:String,val en:String)
    private val crops=listOf(Crop("wheat","ข้าวสาลี","Wheat"),Crop("corn","ข้าวโพด","Corn"),
        Crop("soybean","ถั่วเหลือง","Soybean"),Crop("sugarcane","อ้อย","Sugarcane"),
        Crop("carrot","แครอท","Carrot"),Crop("tomato","มะเขือเทศ","Tomato"))
    val planted=Identity("crop.field_planted","แปลงปลูกแล้ว","Planted field","crop",Place.PLOT,listOf("planted"),"planted")
    val empty=Identity("crop.field_empty","แปลงว่าง","Empty field","crop",Place.SOIL,listOf("empty"),"empty")
    private fun crop(label:Identity)=crops.firstOrNull { label.id=="crop.${it.id}" || label.id=="review.inventory_${it.id}" }
    fun hasContext(label:Identity?)=label!=null && crop(label)!=null
    fun inventory(label:Identity?)=label?.category=="inventory"
    fun canonicalName(label:Identity,thai:Boolean)=crop(label)?.let { if(thai)it.th else it.en } ?: label.name(thai)
    fun context(label:Identity,icon:Boolean):Identity {
        val c=crop(label) ?: return label
        return if(icon) Identity("review.inventory_${c.id}","${c.th}ในยุ้งฉาง","Inventory ${c.en.lowercase()}","inventory",Place.MENU)
        else Identity("crop.${c.id}",c.th,c.en,"crop",Place.PLOT,listOf("soil","planted","growing","ripe"),"ripe")
    }
    fun normalize(label:Identity):Identity = when {
        crop(label)!=null && label.category=="crop" && label.state=="soil" -> empty
        crop(label)!=null && label.category=="crop" && label.state!="ripe" -> planted
        crop(label)!=null -> context(label,inventory(label))
        else -> label
    }
    private fun key(label:Identity)=crop(label)?.let{"crop.${it.id}"} ?: "${label.id}:${label.state}"
    fun options(known:List<Identity>,suggestions:List<Identity> = emptyList()):List<Identity> {
        val all=listOf(planted,empty)+suggestions+known
        val seen=mutableSetOf<String>()
        return all.filter { it.state!="preview" }.map(::normalize).filter { label ->
            seen.add(key(label))
        }
    }
    fun choose(label:Identity,prediction:Identity?):Identity {
        if(!hasContext(label))return label
        return context(label, if(hasContext(prediction))inventory(prediction) else false)
    }
    fun nameNeighbors(result:Neighbors,t:Thresholds):Neighbors {
        val ranked=result.choices.map { it.copy(label=normalize(it.label)) }.distinctBy { key(it.label) }
        // If two representations of one crop split the original margin, the
        // crop name may still be recognized. This is for deliberate review only.
        val first=ranked.firstOrNull()
        val best=if(first!=null && hasContext(first.label) && result.choices.size!=ranked.size &&
            first.cosine>=t.high && first.cosine-(ranked.getOrNull(1)?.cosine ?: -1.0)>=t.margin)
            first.label else result.best?.let(::normalize)
        return Neighbors(ranked,best)
    }
    fun optionName(label:Identity,thai:Boolean):String =
        canonicalName(label,thai)+if(label.category=="crop" || label.category=="inventory" || label.state.isBlank()) "" else " • "+label.state
}
