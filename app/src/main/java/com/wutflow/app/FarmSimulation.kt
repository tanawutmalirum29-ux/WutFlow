package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

/** Procedural, offline fixture. The observer receives pixels only, never the rendering geometry. */
internal class FarmSimulation(seed: Int = 73) {
    private val terrain = IntArray(960*600) { 0xFF7DA343.toInt() }

    init {
        val random = Random(seed)
        repeat(2600) {
            val x = random.nextInt(930)
            val y = random.nextInt(570)
            val dw = random.nextInt(4,23)
            val dh = random.nextInt(4,23)
            val green = random.nextInt(86,231)
            val color = (255 shl 24) or ((green*2/3) shl 16) or (green shl 8) or (green/3)
            for (j in y until y+dh) terrain.fill(color,960*j+x,960*j+x+dw)
        }
    }

    fun render(pose: FarmPose = FarmPose(), hidden: Boolean = false, harvested: Boolean = false,
               moved: Boolean = false): HarvestFrame {
        val pixels = IntArray(640*360)
        for (j in 0 until 360) for (i in 0 until 640) {
            val x = ((i-pose.x*640)/pose.scale).roundToInt()
            val y = ((j-pose.y*360)/pose.scale).roundToInt()
            val ridge = (x+y/2).mod(8)<4
            val light = (x*7+y*13).mod(11)<5
            val soil = if (ridge) 0xB5632A else 0x914722
            val color = when {
                !hidden && abs(x-178)+2*abs(y-140)<48 ->
                    if (harvested) soil else if (light) 0xFFDA3A else 0xDBA217
                abs(x-326)+2*abs(y-240)<46 -> soil
                abs(x-300)+2*abs(y-124)<47 -> if (x.mod(8)<2) 0x609820 else soil
                abs(x-451)<32 && abs(y-(if (moved) 226 else 125))<32 ->
                    if ((x/8+y/8).mod(2)==0) 0x4D388B else 0x9856CF
                else -> terrain[(y+120).coerceIn(0,599)*960+(x+160).coerceIn(0,959)]
            }
            pixels[j*640+i] = color or (255 shl 24)
        }
        return HarvestFrame(640,360,pixels)
    }
}
