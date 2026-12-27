package com.wutflow.app

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

object FlowJson {
    const val VERSION = 1
    fun encode(profile: FlowProfile): String {
        require(FlowCompiler.validate(profile).valid)
        val result = JSONObject()
            .put("version", VERSION).put("id", profile.id).put("name", profile.name)
            .put("mode", profile.mode.name).put("nodes", JSONArray(profile.nodes.map(::nodeToJson)))
            .toString(2)
        require(result.toByteArray(Charsets.UTF_8).size <= FlowLimits.MAX_PROFILE_BYTES)
        return result
    }
    fun decode(source: String): FlowProfile? {
        if (source.toByteArray(Charsets.UTF_8).size > FlowLimits.MAX_PROFILE_BYTES || !safeStructure(source)) return null
        return try {
            val tokener = JSONTokener(source)
            val root = tokener.nextValue() as? JSONObject ?: return null
            require(tokener.nextClean() == '\u0000')
            root.exact("version", "id", "name", "mode", "nodes")
            require(root.integer("version") == VERSION)
            val profile = FlowProfile(root.string("id"), root.string("name"),
                FlowMode.valueOf(root.string("mode")), parseNodes(root.getJSONArray("nodes"),0))
            profile.takeIf { FlowCompiler.validate(it).valid }
        } catch (_: Exception) { null }
    }
    // Gate hostile nesting before JSONTokener recursively constructs arrays.
    // Ignore brackets inside strings and disallow non-JSON delimiters/comments.
    private fun safeStructure(source: String): Boolean {
        val nesting = ArrayDeque<Char>()
        var quoted = false
        var escaped = false
        var previous = ' '
        for (c in source) {
            if (quoted) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> quoted = false
                    c.code < 32 -> return false
                }
                continue
            }
            when {
                c == '"' -> { quoted = true; previous = c }
                c == '{' || c == '[' -> {
                    nesting.addLast(c)
                    if (nesting.size > 18) return false
                    previous = c
                }
                c == '}' || c == ']' -> {
                    if (previous == ',') return false
                    val opening = nesting.removeLastOrNull() ?: return false
                    if ((c == '}' && opening != '{') || (c == ']' && opening != '[')) return false
                    previous = c
                }
                c in " \n\r\t" -> Unit
                c in ":,-+.0123456789eEtruefalsn" -> previous = c
                else -> return false
            }
        }
        return !quoted && !escaped && nesting.isEmpty()
    }
    private fun JSONObject.exact(vararg allowed: String) {
        require(keys().asSequence().toSet() == allowed.toSet())
    }
    private fun JSONObject.string(key: String): String = get(key) as? String ?: error("Expected string")
    private fun JSONObject.integer(key: String): Int {
        val n = get(key) as? Number ?: error("Expected integer")
        require(n.toDouble().isFinite() && n.toDouble() == n.toInt().toDouble())
        return n.toInt()
    }
    private fun JSONObject.bool(key: String): Boolean = get(key) as? Boolean ?: error("Expected boolean")
    private fun parseNodes(array: JSONArray, depth: Int): List<FlowNode> {
        require(depth <= FlowLimits.MAX_DEPTH && array.length() <= FlowLimits.MAX_NODES)
        return List(array.length()) { i ->
            val item = array.getJSONObject(i)
            when(item.string("type")) {
                "action" -> { item.exact("type","action"); FlowNode.Action(FarmAction.valueOf(item.string("action"))) }
                "wait" -> { item.exact("type","ms"); FlowNode.Wait(item.integer("ms")) }
                "tap" -> { item.exact("type","x","y"); FlowNode.Tap(item.integer("x"),item.integer("y")) }
                "swipe" -> { item.exact("type","x","y","endX","endY","ms"); FlowNode.Swipe(item.integer("x"),item.integer("y"),item.integer("endX"),item.integer("endY"),item.integer("ms")) }
                "detect" -> { item.exact("type","templateId"); FlowNode.Detect(item.string("templateId")) }
                "if" -> {
                    item.exact("type","predicate","children")
                    FlowNode.If(parsePredicate(item.getJSONObject("predicate")),parseNodes(item.getJSONArray("children"),depth+1))
                }
                "repeat" -> {
                    item.exact("type","times","children")
                    FlowNode.Repeat(item.integer("times"),parseNodes(item.getJSONArray("children"),depth+1))
                }
                else -> error("Unknown node")
            }
        }
    }
    private fun parsePredicate(item: JSONObject): FlowPredicate = when(item.string("type")) {
        "farm" -> { item.exact("type","fact","expected"); FlowPredicate.Farm(FarmFact.valueOf(item.string("fact")),item.bool("expected")) }
        "template" -> { item.exact("type","templateId","expected"); FlowPredicate.Template(item.string("templateId"),item.bool("expected")) }
        else -> error("Unknown predicate")
    }
    private fun nodeToJson(node: FlowNode): JSONObject = JSONObject().apply {
        when(node) {
            is FlowNode.Action -> put("type","action").put("action",node.action.name)
            is FlowNode.Wait -> put("type","wait").put("ms",node.milliseconds)
            is FlowNode.Tap -> put("type","tap").put("x",node.x).put("y",node.y)
            is FlowNode.Swipe -> put("type","swipe").put("x",node.x).put("y",node.y).put("endX",node.endX).put("endY",node.endY).put("ms",node.milliseconds)
            is FlowNode.Detect -> put("type","detect").put("templateId",node.templateId)
            is FlowNode.If -> put("type","if").put("predicate",predicateToJson(node.predicate))
                .put("children",JSONArray(node.children.map(::nodeToJson)))
            is FlowNode.Repeat -> put("type","repeat").put("times",node.times).put("children",JSONArray(node.children.map(::nodeToJson)))
        }
    }
    private fun predicateToJson(predicate: FlowPredicate) = JSONObject().apply {
        when (predicate) {
            is FlowPredicate.Farm -> put("type","farm").put("fact",predicate.fact.name).put("expected",predicate.expected)
            is FlowPredicate.Template -> put("type","template").put("templateId",predicate.templateId).put("expected",predicate.expected)
        }
    }
}
