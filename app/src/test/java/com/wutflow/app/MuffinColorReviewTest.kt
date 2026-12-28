package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class MuffinColorReviewTest {
    private val red = Identity("product.raspberry_muffin","แดง","Raspberry muffin","product",Place.OTHER)
    private val purple = Identity("product.blackberry_muffin","ม่วง","Blackberry muffin","product",Place.OTHER)
    private val blue = Identity("product.blueberry_muffin","น้ำเงิน","Blueberry muffin","product",Place.OTHER)
    private val pizza = Identity("product.pizza","พิซซ่า","Pizza","product",Place.OTHER)
    private val ids = setOf(red.id,purple.id,blue.id)
    private val t = Thresholds(.85,.74,.07)

    private fun frame(vararg colors: Int): HarvestFrame {
        val pixels = IntArray(100*100) { 0xffd9b87e.toInt() }
        colors.forEachIndexed { i,c ->
            for (y in 5 until 22) for (x in (22+i*24) until (42+i*24)) pixels[y*100+x] = c
        }
        return HarvestFrame(100,100,pixels)
    }
    private fun ranked(vararg rows: Pair<Identity,Double>) =
        VectorIndex.rank(rows.map { Candidate(it.first,it.second) },t)

    @Test fun distinguishesColorsFromAmbiguousEmbedding() {
        val ambiguous = ranked(red to .97,purple to .96,blue to .90)
        assertNull(ambiguous.best)
        for ((expected,rgb) in listOf(red to 0xffeb1530.toInt(),purple to 0xff6b214f.toInt(),blue to 0xff234ea1.toInt())) {
            val result = MuffinColorReview.review(frame(rgb),ambiguous,ids,t)
            assertTrue(result.colorReviewed)
            assertEquals(expected,result.neighbors.best)
            assertEquals(ambiguous.choices,result.neighbors.choices)
        }
    }

    @Test fun ambiguousColorOrConflictNeverForcesAName() {
        val certain = ranked(red to .99,purple to .88,blue to .80)
        assertEquals(red,certain.best)
        assertNull(MuffinColorReview.review(frame(0xff6b214f.toInt()),certain,ids,t).neighbors.best)
        assertEquals(red,MuffinColorReview.review(frame(),certain,ids,t).neighbors.best)
        val ambiguous = ranked(red to .96,purple to .95,blue to .89)
        assertNull(MuffinColorReview.review(frame(),ambiguous,ids,t).neighbors.best)
        assertNull(MuffinColorReview.review(frame(0xffeb1530.toInt(),0xff6b214f.toInt()),
            ambiguous,ids,t).neighbors.best)
        // Color evidence does not override the minimum embedding similarity.
        val below = ranked(red to .96,purple to .95,blue to .83)
        assertNull(MuffinColorReview.review(frame(0xff234ea1.toInt()),below,ids,t).neighbors.best)
    }

    @Test fun otherObjectsAndIncompleteMemoryAreUnchanged() {
        val nonMuffin = ranked(pizza to .95,red to .94,purple to .90)
        assertEquals(MuffinColorReview.Result(nonMuffin),MuffinColorReview.review(frame(0xffeb1530.toInt()),nonMuffin,ids,t))
        val incomplete = ranked(red to .96,purple to .95)
        assertEquals(MuffinColorReview.Result(incomplete),MuffinColorReview.review(frame(0xffeb1530.toInt()),incomplete,ids-blue.id,t))
        val low = ranked(red to .82,purple to .81,blue to .80)
        assertEquals(MuffinColorReview.Result(low),MuffinColorReview.review(frame(0xffeb1530.toInt()),low,ids,t))
        val empty = ranked()
        assertEquals(MuffinColorReview.Result(empty),MuffinColorReview.review(frame(),empty,ids,t))
    }
}
