package com.wutflow.app

enum class FlowMode { SANDBOX, OBSERVE_ONLY }
enum class FarmFact { STORAGE_FREE, CROP_READY, FEED_AVAILABLE, EGG_READY, HEN_HUNGRY }
sealed interface FlowPredicate {
    data class Farm(val fact: FarmFact, val expected: Boolean = true) : FlowPredicate
    data class Template(val templateId: String, val expected: Boolean = true) : FlowPredicate
}
sealed interface FlowNode {
    data class Action(val action: FarmAction) : FlowNode
    data class Wait(val milliseconds: Int) : FlowNode
    // Coordinates 0..1000 map ONLY to the local studio's virtual gesture pad.
    data class Tap(val x: Int, val y: Int) : FlowNode
    data class Swipe(val x: Int, val y: Int, val endX: Int, val endY: Int, val milliseconds: Int) : FlowNode
    data class Detect(val templateId: String) : FlowNode
    data class If(val predicate: FlowPredicate, val children: List<FlowNode>) : FlowNode
    data class Repeat(val times: Int, val children: List<FlowNode>) : FlowNode
}
data class FlowProfile(
    val id: String,
    val name: String,
    val mode: FlowMode = FlowMode.SANDBOX,
    val nodes: List<FlowNode> = emptyList()
)
object FlowLimits {
    const val MAX_NODES = 48
    const val MAX_DEPTH = 3
    const val MAX_EXECUTED = 128
    const val MAX_WAIT_TOTAL_MS = 60_000L
    const val MAX_WAIT_MS = 10_000
    const val MAX_REPEAT = 5
    const val MAX_PROFILE_BYTES = 65_536
    const val MAX_PROFILES = 24
    val idPattern = Regex("[A-Za-z0-9._-]{1,100}")
}
data class FlowValidation(val valid: Boolean, val message: String? = null)
object FlowCompiler {
    fun validate(profile: FlowProfile): FlowValidation = try {
        require(FlowLimits.idPattern.matches(profile.id)) { "Invalid profile ID" }
        require(profile.name.isNotBlank() && profile.name.length <= 48 && profile.name.none { it.isISOControl() }) { "Invalid profile name" }
        var count = 0
        fun walk(nodes: List<FlowNode>, depth: Int, multiplier: Int): Pair<Int, Long> {
            require(depth <= FlowLimits.MAX_DEPTH) { "Nesting too deep" }
            var expanded = 0
            var waitTotal = 0L
            for (node in nodes) {
                require(++count <= FlowLimits.MAX_NODES) { "Too many nodes" }
                val isSandbox = node is FlowNode.Action || node is FlowNode.Tap || node is FlowNode.Swipe ||
                    (node is FlowNode.If && node.predicate is FlowPredicate.Farm)
                require(profile.mode == FlowMode.SANDBOX || !isSandbox) { "Observation profiles cannot contain sandbox actions or facts" }
                fun point(x: Int, y: Int) = require(x in 0..1000 && y in 0..1000) { "Coordinates out of range" }
                fun template(id: String) = require(FlowLimits.idPattern.matches(id)) { "Invalid template ID" }
                when (node) {
                    is FlowNode.Action -> expanded += multiplier
                    is FlowNode.Wait -> {
                        require(node.milliseconds in 100..FlowLimits.MAX_WAIT_MS) { "Wait must be 0.1–10 s" }
                        expanded += multiplier
                        waitTotal += node.milliseconds.toLong() * multiplier
                    }
                    is FlowNode.Tap -> { point(node.x,node.y); expanded += multiplier }
                    is FlowNode.Swipe -> {
                        point(node.x,node.y); point(node.endX,node.endY)
                        require(node.milliseconds in 100..2000) { "Swipe must be 0.1–2 s" }
                        expanded += multiplier; waitTotal += node.milliseconds.toLong() * multiplier
                    }
                    is FlowNode.Detect -> { template(node.templateId); expanded += multiplier }
                    is FlowNode.If -> {
                        if (node.predicate is FlowPredicate.Template) template(node.predicate.templateId)
                        val (children, wait) = walk(node.children, depth + 1, multiplier)
                        expanded += multiplier + children; waitTotal += wait
                    }
                    is FlowNode.Repeat -> {
                        require(node.times in 1..FlowLimits.MAX_REPEAT) { "Repeat must be 1–5" }
                        val (children, wait) = walk(node.children, depth + 1, multiplier * node.times)
                        expanded += children; waitTotal += wait
                    }
                }
                require(expanded <= FlowLimits.MAX_EXECUTED) { "Expanded workflow too large" }
                require(waitTotal <= FlowLimits.MAX_WAIT_TOTAL_MS) { "Wait budget exceeds 60 s" }
            }
            return expanded to waitTotal
        }
        walk(profile.nodes, 0, 1)
        FlowValidation(true)
    } catch (e: IllegalArgumentException) {
        FlowValidation(false, e.message)
    }
    fun compile(profile: FlowProfile): List<FlowInstruction> {
        val validation = validate(profile)
        require(validation.valid) { validation.message.orEmpty() }
        val result = mutableListOf<FlowInstruction>()
        fun expand(nodes: List<FlowNode>) {
            for (node in nodes) when (node) {
                is FlowNode.Repeat -> repeat(node.times) { expand(node.children) }
                is FlowNode.If -> {
                    val index = result.size
                    result += FlowInstruction.Check(node.predicate, -1)
                    expand(node.children)
                    result[index] = FlowInstruction.Check(node.predicate, result.size)
                }
                else -> result += FlowInstruction.Do(node)
            }
        }
        expand(profile.nodes)
        return result.toList()
    }
}
sealed interface FlowInstruction {
    data class Do(val node: FlowNode) : FlowInstruction
    data class Check(val predicate: FlowPredicate, val ifFalse: Int) : FlowInstruction
}
enum class FlowStatus { RUNNING, FINISHED, STOPPED, UNKNOWN, FAILED }
data class GestureTrace(val x: Int, val y: Int, val endX: Int, val endY: Int, val swipe: Boolean)
data class FlowCursor(
    val pc: Int = 0,
    val farm: FarmState = FarmState(),
    val status: FlowStatus = FlowStatus.RUNNING,
    val lastMessage: String = "",
    val executed: Int = 0,
    val waitMs: Int = 0,
    val gesture: GestureTrace? = null
)
class FlowMachine(private val profile: FlowProfile) {
    private val code = FlowCompiler.compile(profile)
    val instructionCount: Int get() = code.size
    fun initial(farm: FarmState = FarmState(), gesture: GestureTrace? = null) =
        FlowCursor(farm = farm, gesture = gesture, status = if (code.isEmpty()) FlowStatus.FINISHED else FlowStatus.RUNNING)
    fun stop(cursor: FlowCursor): FlowCursor = if (cursor.status == FlowStatus.RUNNING)
        cursor.copy(status = FlowStatus.STOPPED, waitMs = 0, lastMessage = "STOPPED") else cursor
    fun step(cursor: FlowCursor, detect: (String) -> Boolean? = { null }): FlowCursor {
        if (cursor.status != FlowStatus.RUNNING) return cursor
        if (cursor.pc !in code.indices) return cursor.copy(status = FlowStatus.FINISHED, waitMs = 0)
        fun finish(next: Int, message: String, farm: FarmState = cursor.farm, wait: Int = 0,
                   gesture: GestureTrace? = cursor.gesture) = cursor.copy(
            pc = next, farm = farm, lastMessage = message, waitMs = wait, gesture = gesture,
            executed = cursor.executed + 1, status = if (next >= code.size) FlowStatus.FINISHED else FlowStatus.RUNNING
        )
        fun unknown(reason: String) = cursor.copy(status = FlowStatus.UNKNOWN, lastMessage = reason, waitMs = 0)
        fun template(id: String): Boolean? = try { detect(id) } catch (_: Exception) { null }
        fun fact(f: FarmFact) = when (f) {
            FarmFact.STORAGE_FREE -> cursor.farm.free > 0
            FarmFact.CROP_READY -> cursor.farm.plots.contains(Plot.READY)
            FarmFact.FEED_AVAILABLE -> cursor.farm.feed > 0
            FarmFact.EGG_READY -> cursor.farm.henEggReady
            FarmFact.HEN_HUNGRY -> !cursor.farm.henFed && !cursor.farm.henEggReady
        }
        return when (val instruction = code[cursor.pc]) {
            is FlowInstruction.Check -> {
                val predicate = instruction.predicate
                val accepted = when (predicate) {
                    is FlowPredicate.Farm -> fact(predicate.fact) == predicate.expected
                    is FlowPredicate.Template -> template(predicate.templateId)?.let { it == predicate.expected }
                } ?: return unknown("TEMPLATE_UNKNOWN")
                finish(if (accepted) cursor.pc + 1 else instruction.ifFalse,
                    if (accepted) "CONDITION_TRUE" else "CONDITION_FALSE")
            }
            is FlowInstruction.Do -> when (val node = instruction.node) {
                is FlowNode.Action -> {
                    val result = FarmEngine.act(cursor.farm,node.action)
                    if (!result.success) cursor.copy(status = FlowStatus.FAILED, lastMessage = result.message.name, waitMs = 0)
                    else finish(cursor.pc+1,result.message.name,farm=result.state)
                }
                is FlowNode.Wait -> finish(cursor.pc+1,"WAIT",wait=node.milliseconds)
                is FlowNode.Tap -> finish(cursor.pc+1,"SANDBOX_TAP",gesture=GestureTrace(node.x,node.y,node.x,node.y,false))
                is FlowNode.Swipe -> finish(cursor.pc+1,"SANDBOX_SWIPE",wait=node.milliseconds,
                    gesture=GestureTrace(node.x,node.y,node.endX,node.endY,true))
                is FlowNode.Detect -> {
                    val found = template(node.templateId) ?: return unknown("TEMPLATE_UNKNOWN")
                    finish(cursor.pc+1,if(found) "TEMPLATE_FOUND" else "TEMPLATE_NOT_FOUND")
                }
                is FlowNode.If, is FlowNode.Repeat -> error("Compiler emitted a group")
            }
        }
    }
    // Preview advances virtual waits instantly, never writes to the live sandbox.
    fun preview(start: FlowCursor, detect: (String) -> Boolean? = { null }, cancelled: () -> Boolean = { false }): FlowCursor {
        var cursor = start
        repeat(FlowLimits.MAX_EXECUTED) {
            if (cancelled()) return stop(cursor)
            if (cursor.status != FlowStatus.RUNNING) return cursor
            cursor = step(cursor, detect)
        }
        return cursor
    }
}
