package com.wutflow.app

import java.io.File
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import org.junit.Test

class MachineVisionTest {
    @Test fun queueIsScreenSpaceAndDoesNotEnterMemory() {
        val frame = FarmSimulation().render()
        val agent = VisionAgent(ObjectAtlas(),VisionTask.SURVEY)
        agent.observe(frame,null,0,0)
        val saved = agent.observe(frame,null,1500,1500).atlas
        check(saved.objects.size==4)
        for (x in 270..420) for (y in 190..240) {
            if (y==190 || y==240 || x%50==20) frame.rgb[y*640+x] = 0xFFFFEE
        }
        check(ProductionMenu.find(frame,null)!=null)
        val result = agent.observe(frame,null,3000,3000)
        check(result.fix==Fix.PRODUCTION_MENU && result.menu==null && result.scan==null && saved==result.atlas)
        check(ProductionMenu.find(frame,FrameMask(260,180,430,250))==null)
    }

    @Test fun aSingleObservationCannotChangeTheTableOrCreateANewMachine() {
        val memory = ObjectMemory(ObjectAtlas())
        val oven = Identity("machine.bakery","เตาอบ","Bakery","machine",Place.BAKERY,
            listOf(MachineVision.BREAD,MachineVision.EMPTY))
        val look = Appearance(ByteArray(Appearance.SIZE))
        fun observe(time: Long,state: String): Detection? {
            val hit = Detection(ObjectBox(.4,.4,.18,.3),oven.copy(state=state),WheatVisualState.UNKNOWN,0,look)
            val seen = memory.observe(VisionScan(listOf(hit),false,false),FarmPose(),time) { true }
            check(seen.recommendation()==WheatRecommendation.OBSERVE_AGAIN)
            return seen.objects.singleOrNull()
        }
        check(observe(0,MachineVision.BREAD)==null)
        val first = requireNotNull(observe(1,MachineVision.BREAD))
        check(first.title(true).contains("มีขนมปัง"))
        check(observe(2,MachineVision.EMPTY)==null)
        check(memory.snapshot(emptyList()).objects.single().label?.state==MachineVision.BREAD)
        val latest = requireNotNull(observe(3,MachineVision.EMPTY))
        check(first.id==latest.id && latest.title(true).contains("โต๊ะว่าง"))
        check(memory.snapshot(emptyList()).objects.single().label?.state==MachineVision.EMPTY)
        check(observe(4,"")==null)
        check(requireNotNull(observe(5,"")).title(true).contains("ยังไม่ทราบสถานะ"))
    }

    @Test fun colorAloneDoesNotIdentifyAnOven() {
        val frame = FarmSimulation().render()
        for (y in 120..155) for (x in 230..267) frame.rgb[y*640+x] = 0x405970
        check(MachineVision.detect(frame,null).isEmpty())
        check(MachineVision.detect(frame,null,ProductionSlots(130,320,46)).isEmpty())
    }

    /** Local calibration checks, not a held-out set. The six private JPEGs stay outside Git. */
    @Test fun referenceImagesIfProvided() {
        val dir = System.getenv("WUTFLOW_MACHINES")
        org.junit.Assume.assumeTrue("No local reference images",!dir.isNullOrBlank())
        val results = mutableListOf("image,view,expected_id,observed_id,expected_state,observed_state,iou,pass")
        fun image(file: String) = requireNotNull(ImageIO.read(File(dir,"$file.jpg")))
        fun frame(img: BufferedImage): HarvestFrame {
            val w = img.width
            val h = img.height
            return HarvestFrame(w,h,img.getRGB(0,0,w,h,null,0,w))
        }
        fun render(img: BufferedImage,w: Int,h: Int,x: Int=0,y: Int=0,dw: Int=w,dh: Int=h): HarvestFrame {
            val f = BufferedImage(w,h,BufferedImage.TYPE_INT_RGB)
            val g = f.createGraphics()
            try {
                g.color = java.awt.Color(96,166,48)
                g.fillRect(0,0,w,h)
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                g.drawImage(img,x,y,dw,dh,null)
            } finally { g.dispose() }
            return frame(f)
        }
        fun record(file: String,view: String,expected: String,hit: Detection?,truth: ObjectBox) {
            val actual = hit?.label?.state ?: "unknown"
            val iou = hit?.box?.iou(truth) ?: 0.0
            val id = if (file.startsWith("dairy")) "machine.dairy" else "machine.bakery"
            val pass = hit?.label?.id==id && expected==actual && iou>=.75
            results.add("$file,$view,$id,${hit?.label?.id},${expected.ifEmpty { "unspecified" }},"+
                "${actual.ifEmpty { "unspecified" }},$iou,$pass")
        }
        val memory = ObjectMemory(ObjectAtlas())
        for ((name,state) in listOf("bread" to MachineVision.BREAD,"empty" to MachineVision.EMPTY)) {
            val img = image(name)
            val f = frame(img)
            val truth = ObjectBox(.536,.491,.805,.856)
            check(ProductionMenu.find(f,null)==null)
            record(name,"original",state,MachineVision.detect(f,null,photo=true).singleOrNull(),truth)
            val covered = frame(img)
            for (y in f.h*7/10 until f.h) covered.rgb.fill(0x7F7F7F,y*f.w,(y+1)*f.w)
            check(MachineVision.detect(covered,null,photo=true).singleOrNull()?.label?.state=="")
            for (width in listOf(84,120,170,240,310)) for (x in listOf(70,252)) {
                val height = width*img.height/img.width
                val y = (360-height)/2
                val screen = render(img,640,360,x,y,width,height)
                val expected = ObjectBox((x+width*truth.cx)/640,(y+height*truth.cy)/360,
                    width*truth.width/640,height*truth.height/360)
                val scan = VisionCore.detect(screen,null,VisionTask.SURVEY)
                val hit = scan.objects.singleOrNull { it.label?.kind==Place.BAKERY }
                record(name,"width${width}_x$x",state,hit,expected)
                check(MachineVision.detect(screen,FrameMask(x,y,x+width,y+height)).isEmpty())
                if (width==170 && x==70) {
                    repeat(2) { memory.observe(scan,FarmPose(),it.toLong()) { true } }
                    val item = memory.snapshot(emptyList()).objects.single { it.label?.kind==Place.BAKERY }
                    check(item.id==1 && item.label?.state==state)
                }
                val wheat = VisionCore.detect(screen,null,VisionTask.WHEAT)
                check(wheat.objects.isEmpty()) { "$name $width $x ${wheat.objects}" }
            }
        }
        val screen = image("menu")
        val game = screen.getSubimage(50,198,1138,640)
        for ((type,f) in listOf("browser" to render(screen,640,445),"game" to render(game,640,360))) {
            val menu = ProductionMenu.find(f,null)
            val hit = if (menu!=null) MachineVision.detect(f,null,menu,photo=type=="browser").singleOrNull() else null
            record("menu",type,MachineVision.MENU,hit,if (type=="browser") ObjectBox(.41,.704,.204,.28)
                else ObjectBox(.417,.669,.230,.39))
            val result = VisionAgent(ObjectAtlas(),VisionTask.SURVEY).observe(f,null,0,0)
            check(result.fix==Fix.PRODUCTION_MENU && result.atlas==ObjectAtlas()) { "$type ${result.fix}" }
        }
        val milk = image("dairy1")
        val crop = frame(milk)
        record("dairy1","original","",MachineVision.detect(crop,null,photo=true).singleOrNull(),
            ObjectBox(.495,.460,.652,.895))
        for (width in listOf(110,156,220,310,410)) for (x in listOf(46,185)) {
            val height = width*milk.height/milk.width
            val y = (360-height)/2
            val f = render(milk,640,360,x,y,width,height)
            val hit = MachineVision.detect(f,null).singleOrNull()
            record("dairy1","width${width}_x$x","",hit,ObjectBox((x+width*.495)/640,(y+height*.46)/360,
                width*.652/640,height*.895/360))
            check(MachineVision.detect(f,FrameMask(x,y,x+width,y+height)).isEmpty())
        }
        for (i in 2..3) {
            val shot = image("dairy$i")
            val gameArea = shot.getSubimage(50,198,1138,640)
            val expected = if (i==2) MachineVision.MENU else ""
            for ((type,f) in listOf("browser" to render(shot,640,445),"game" to render(gameArea,640,360))) {
                val menu = ProductionMenu.find(f,null)
                val hit = MachineVision.detect(f,null,menu,photo=type=="browser").singleOrNull()
                val truth = if (i==2) {
                    if (type=="browser") ObjectBox(.460,.635,.301,.372) else ObjectBox(.474,.573,.338,.517)
                } else {
                    if (type=="browser") ObjectBox(.460,.380,.25,.310) else ObjectBox(.474,.218,.281,.43)
                }
                record("dairy$i",type,expected,hit,truth)
                if (type=="game") {
                    val agent = VisionAgent(ObjectAtlas(),VisionTask.SURVEY)
                    val first = agent.observe(f,null,0,0)
                    if (i==2) {
                        check(first.fix==Fix.PRODUCTION_MENU && first.atlas==ObjectAtlas())
                        check(first.menu?.id=="machine.dairy") { "Selected ${first.menu}" }
                    } else {
                        val stable = agent.observe(f,null,1600,1600)
                        val seen = stable.scan?.objects.orEmpty().filter { it.label?.id=="machine.dairy" }
                        check(seen.size==1 && seen.first().id!=null) { "Farm ${stable.fix} $seen, hit=$hit" }
                        check(stable.atlas.objects.none { it.label?.id=="machine.bakery" })
                        check(AtlasCodec.decode(AtlasCodec.encode(stable.atlas)).objects.single {
                            it.id==seen.first().id }.label?.id=="machine.dairy")
                    }
                }
            }
        }
        val report = File("build/reports/vision/machines.csv")
        requireNotNull(report.parentFile).mkdirs()
        report.writeText(results.joinToString("\n",postfix="\n"))
        check(results.drop(1).all { it.endsWith(",true") }) { results.joinToString("\n") }
    }
}
