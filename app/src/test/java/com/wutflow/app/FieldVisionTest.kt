package com.wutflow.app

import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import org.junit.Test

class FieldVisionTest {
    private fun sample(index: Int,game: Boolean,width: Int=640): HarvestFrame {
        val root = System.getenv("WUTFLOW_FIELDS")
        org.junit.Assume.assumeTrue(!root.isNullOrBlank())
        val photo = requireNotNull(ImageIO.read(File(root,"$index.jpg")))
        val source = if (game) photo.getSubimage(50,198,1138,640) else photo
        val height = (source.height*width+source.width/2)/source.width
        val result = BufferedImage(width,height,BufferedImage.TYPE_INT_RGB)
        val g = result.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.drawImage(source,0,0,width,height,null)
        } finally { g.dispose() }
        return HarvestFrame(width,height,result.getRGB(0,0,width,height,null,0,width))
    }

    @Test fun flatColorsAreNotEnough() {
        for (color in listOf(0xDE3722,0xF8BD08,0xB45E21)) {
            val f = HarvestFrame(640,360,IntArray(640*360) { color })
            check(FieldVision.detect(f,null).isEmpty())
            check(FieldMenu.find(f,null)==null)
        }
    }

    @Test fun adjacentAreasStaySeparateAndTomatoesCannotSuggestWheatWork() {
        val f = HarvestFrame(640,360,IntArray(640*360) { 0xFF599D2A.toInt() })
        for (y in 90..252) for (x in 70..569) {
            f.rgb[y*f.w+x] = when {
                x<235 -> if ((y-x/2).mod(9)<4) 0x9E481E else 0xBD672C
                x<406 -> if ((x*5+y*11).mod(15)<8) 0xF8CE08 else 0xE3B812
                (x%11 in 1..7 && y%12 in 1..7) -> 0xEE3A0B
                else -> 0x538B19
            }
        }
        val hits = FieldVision.detect(f,null)
        check(hits.map { it.label?.kind }.toSet()==setOf(Place.SOIL,Place.RIPE,Place.TOMATO))
        check(hits.single { it.shape!!.covers(395,160) }.label?.kind==Place.RIPE)
        val tomato = hits.single { it.shape!!.covers(421,160) }
        check(tomato.label?.id=="crop.tomato" && tomato.state==WheatVisualState.UNKNOWN)
        check(VisionScan(listOf(tomato),false,false).recommendation()==WheatRecommendation.OBSERVE_AGAIN)
        val masked = FieldVision.detect(f,FrameMask(110,130,142,165))
        check(masked.none { it.shape!!.covers(120,144) })
    }

    /** Reference frames stored outside the repository. Coordinates below are independent
     * labelled probes in the submitted photo, not inputs to the production detector. */
    @Test fun localViews() {
        val report = mutableListOf("photo,source,expected,observed,pass")
        fun record(i: Int,game: Boolean,expected: String,actual: String) {
            report.add("$i,${if (game) "game" else "browser"},$expected,$actual,${expected==actual}")
        }
        for (game in listOf(true,false)) {
            val f = sample(1,game)
            val agent = VisionAgent(ObjectAtlas(),VisionTask.SURVEY)
            agent.observe(f,null,0,0)
            val live = agent.observe(f,null,2000,2000)
            check(live.fix==Fix.TRACKED)
            val expected = mapOf(Place.SOIL to 2,Place.RIPE to 1,Place.TOMATO to 2)
            val plots = live.scan!!.objects.filter { it.plot }
            check(plots.groupingBy { it.label!!.kind }.eachCount()==expected) { plots.map { it.label?.kind }.toString() }
            check(plots.all { it.id!=null && it.shape!=null })
            val offline = requireNotNull(PhotoReview.inspect(f,true))
            check(offline.hits.groupingBy { it.label!!.kind }.eachCount()==expected)
            fun probe(x: Int,y: Int,kind: Place?) {
                val u = if (game) (x-50)*f.w/1138 else x*f.w/1280
                val v = if (game) (y-198)*f.h/640 else y*f.h/889
                val matches = plots.filter { it.shape!!.covers(u,v) }
                check(matches.size<=1)
                record(1,game,"${kind?.name ?: "background"}@$x-$y",
                    "${matches.firstOrNull()?.label?.kind?.name ?: "background"}@$x-$y")
            }
            probe(330,550,Place.SOIL)
            probe(480,309,Place.SOIL)
            probe(552,604,Place.SOIL)
            probe(380,390,Place.RIPE)
            probe(601,457,Place.RIPE)
            probe(646,615,Place.RIPE)
            probe(739,570,Place.TOMATO)
            probe(727,645,Place.TOMATO)
            probe(960,561,Place.TOMATO)
            probe(991,704,Place.TOMATO)
            probe(317,258,null)
            probe(851,284,null)
            for (i in 2..7) {
                val frame = sample(i,game)
                val result = agent.observe(frame,null,i*2000L,i*2000L)
                val active = result.controls
                val actual = if (active?.sickle==true) "sickle" else "page-${active?.page}"
                val target = if (i==7) "sickle" else "page-${i-1}"
                record(i,game,target,actual)
                check(result.fix==Fix.FIELD_MENU && result.scan==null && live.atlas==result.atlas) { "$game $i ${result.fix}" }
                val scan = VisionCore.detect(frame,null,VisionTask.WHEAT)
                check(scan.objects.isEmpty() && scan.seed==(i==2) && scan.sickle==(i==7))
                val preview = requireNotNull(PhotoReview.inspect(frame,true))
                check(preview.hits.isEmpty() && preview.note==active!!.text(true))
            }
            agent.observe(f,null,20000,20000)
            val after = agent.observe(f,null,22000,22000)
            check(after.fix==Fix.TRACKED && after.scan!!.objects.filter { it.plot }.map { it.id }==plots.map { it.id })
        }
        val file = File("build/reports/vision/fields.csv")
        requireNotNull(file.parentFile).mkdirs()
        file.writeText(report.joinToString("\n",postfix="\n"))
        check(report.drop(1).all { it.endsWith(",true") }) { report.filter { it.endsWith(",false") }.toString() }
    }
}
