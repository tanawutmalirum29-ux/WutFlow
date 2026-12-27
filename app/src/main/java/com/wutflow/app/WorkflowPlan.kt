package com.wutflow.app

data class WorkflowPlan(val actions: List<FarmAction> = emptyList()) {
    init { require(actions.size <= MAX_STEPS) }
    fun append(action: FarmAction): WorkflowPlan = if (actions.size < MAX_STEPS) copy(actions = actions + action) else this
    fun undo(): WorkflowPlan = copy(actions = actions.dropLast(1))
    fun execute(state: FarmState): WorkflowRun {
        var current = state
        var completed = 0
        for (action in actions) {
            val result = FarmEngine.act(current, action)
            if (!result.success) return WorkflowRun(current, completed, result.message)
            current = result.state
            completed++
        }
        return WorkflowRun(current, completed, null)
    }
    fun encode(): String = actions.joinToString(",") { it.name }
    companion object {
        const val MAX_STEPS = 12
        fun decode(text: String): WorkflowPlan? {
            if (text.isEmpty()) return WorkflowPlan()
            val fields = text.split(",")
            if (fields.size > MAX_STEPS) return null
            val actions = fields.map { field -> FarmAction.entries.firstOrNull { it.name == field } ?: return null }
            return WorkflowPlan(actions)
        }
    }
}
data class WorkflowRun(val state: FarmState, val completed: Int, val failure: FarmMessage?)
