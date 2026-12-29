package com.wutflow.app

/** The signed seed icon classes can assist explicit crop review only. They
 * are not interchangeable with full field crops or permission to plant. */
internal object SeedPickerKnowledge {
    val ids=setOf("review.seed_wheat","review.seed_corn","review.seed_soybean","review.seed_sugarcane","review.seed_carrot")
    fun isLabel(label:Identity)=label.category=="picker" && label.kind==Place.MENU && label.id in ids
}

internal object InventoryKnowledge {
    val ids=setOf("review.inventory_wheat","review.inventory_corn","review.inventory_soybean","review.inventory_sugarcane","review.inventory_carrot","review.inventory_tomato")
    fun isLabel(label:Identity)=label.category=="inventory" && label.kind==Place.MENU && label.id in ids
}
