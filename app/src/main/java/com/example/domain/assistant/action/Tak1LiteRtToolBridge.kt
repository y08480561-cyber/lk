package com.example.domain.assistant.action

import com.example.domain.assistant.ToolExecutionResult
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.ToolProvider
import com.google.ai.edge.litertlm.tool
import org.json.JSONObject

/**
 * Result produced when a Gemma 4 native ToolCall is validated and executed through
 * [AssistantCapabilityRegistry] -> [Tak1ActionEngine] -> Room/Repository.
 */
data class LiteRtToolInvocationResult(
    val toolName: String,
    val mappedActionName: String,
    val executionResult: ToolExecutionResult
) {
    fun toModelResponsePayload(): Map<String, Any> {
        val res = executionResult
        val map = linkedMapOf<String, Any>(
            "tool" to toolName,
            "action" to mappedActionName,
            "executed" to res.executed,
            "summary" to res.summaryText
        )
        res.createdEntityId?.let { map["entityId"] = it }
        res.actionModule?.let { map["module"] = it }
        res.pendingConfirmationType?.let {
            map["requiresUserConfirmation"] = true
            map["pendingConfirmationType"] = it
        }
        return map
    }
}

/**
 * Callback interface injected per-turn into [LocalLLMEngine] so Gemma 4 native tool calls
 * execute asynchronously through [Tak1ActionEngine] with full validation, confirmation gates,
 * and Room verification, never directly touching SQL or arbitrary execution.
 */
fun interface LiteRtToolExecutor {
    suspend fun executeToolCall(toolName: String, arguments: Map<String, Any?>): LiteRtToolInvocationResult
}

/**
 * Compact, token-budgeted OpenAPI tool declarations for Gemma 4 E2B-it (`LiteRT-LM`)
 * mapped strictly onto [AssistantCapabilityRegistry] capabilities and executed via [Tak1ActionEngine].
 */
object Tak1LiteRtToolBridge {

    private val registeredToolSpecs: List<Pair<String, String>> = listOf(
        "create_goal" to """
            {
              "name": "create_goal",
              "description": "Create and save a personal or financial goal in the database when the user explicitly asks to set or save a goal.",
              "parameters": {
                "type": "object",
                "properties": {
                  "title": {"type": "string", "description": "Short goal title in user language"},
                  "targetAmount": {"type": "number", "description": "Optional numeric target amount"},
                  "amountUnit": {"type": "string", "description": "Optional unit e.g. تومان or دقیقه"},
                  "daysFromNow": {"type": "integer", "description": "Optional deadline in days from today"}
                },
                "required": ["title"]
              }
            }
        """.trimIndent(),
        "update_goal_progress" to """
            {
              "name": "update_goal_progress",
              "description": "Update progress or add saved amount to an existing goal.",
              "parameters": {
                "type": "object",
                "properties": {
                  "title": {"type": "string", "description": "Goal title to match"},
                  "addAmount": {"type": "number", "description": "Amount to add to current progress"},
                  "progress": {"type": "integer", "description": "New completion percentage 0..100"}
                }
              }
            }
        """.trimIndent(),
        "create_task" to """
            {
              "name": "create_task",
              "description": "Create and schedule a task/activity on the user's calendar.",
              "parameters": {
                "type": "object",
                "properties": {
                  "title": {"type": "string", "description": "Task title"},
                  "daysFromNow": {"type": "integer", "description": "0=today, 1=tomorrow"},
                  "time": {"type": "string", "description": "Optional HH:mm 24h time"}
                },
                "required": ["title"]
              }
            }
        """.trimIndent(),
        "create_reminder" to """
            {
              "name": "create_reminder",
              "description": "Schedule a local alarm reminder with explicit hour and minute.",
              "parameters": {
                "type": "object",
                "properties": {
                  "title": {"type": "string", "description": "Reminder title"},
                  "hour": {"type": "integer", "description": "Hour 0..23"},
                  "minute": {"type": "integer", "description": "Minute 0..59"},
                  "days_offset": {"type": "integer", "description": "0=today, 1=tomorrow"}
                },
                "required": ["title", "hour"]
              }
            }
        """.trimIndent(),
        "create_note" to """
            {
              "name": "create_note",
              "description": "Save a personal note in the local Room notes database.",
              "parameters": {
                "type": "object",
                "properties": {
                  "title": {"type": "string", "description": "Short note title"},
                  "content": {"type": "string", "description": "Full note content"}
                },
                "required": ["content"]
              }
            }
        """.trimIndent(),
        "get_planner_overview" to """
            {
              "name": "get_planner_overview",
              "description": "Read verified user data from the database (goals, tasks, habits, routines, reminders, notes, or stats).",
              "parameters": {
                "type": "object",
                "properties": {
                  "scope": {
                    "type": "string",
                    "description": "One of: LIST_GOALS, LIST_TASKS, LIST_HABITS, LIST_ROUTINES, LIST_REMINDERS, LIST_NOTES, GET_DASHBOARD_STATS, QUERY_UNFINISHED, DAILY_PLAN"
                  }
                },
                "required": ["scope"]
              }
            }
        """.trimIndent(),
        "execute_planner_action" to """
            {
              "name": "execute_planner_action",
              "description": "Execute any registered Hamrah TAK1 capability (complete_task, check_habit, complete_routine_step, split_goal, delete_task, delete_goal, reschedule_plan, morning_review, evening_review, weekly_review, search_notes, search_memory).",
              "parameters": {
                "type": "object",
                "properties": {
                  "action": {"type": "string", "description": "Registered uppercase action name"},
                  "title": {"type": "string", "description": "Target item title or query"},
                  "extraJson": {"type": "string", "description": "Optional JSON object of extra parameters"}
                },
                "required": ["action"]
              }
            }
        """.trimIndent()
    )

    fun buildLiteRtToolProviders(): List<ToolProvider> {
        return registeredToolSpecs.map { (_, schemaJson) ->
            tool(object : OpenApiTool {
                override fun getToolDescriptionJsonString(): String = schemaJson
                override fun execute(paramsJsonString: String): String {
                    // automaticToolCalling is disabled; tool calls are intercepted safely in Kotlin.
                    return """{"deferredToSafeKotlinBridge":true}"""
                }
            })
        }
    }

    fun resolveActionAndParams(
        toolName: String,
        rawArgs: Map<String, Any?>
    ): Pair<String, JSONObject>? {
        val cleanName = toolName.trim().lowercase()
        val json = JSONObject()
        rawArgs.forEach { (k, v) ->
            if (v != null) {
                json.put(k, v)
            }
        }

        val mappedAction = when (cleanName) {
            "create_goal" -> "CREATE_GOAL"
            "update_goal_progress" -> "UPDATE_GOAL_PROGRESS"
            "create_task" -> "CREATE_TASK"
            "create_reminder" -> "CREATE_REMINDER"
            "create_note" -> "CREATE_NOTE"
            "get_planner_overview" -> {
                val scope = json.optString("scope", "GET_DASHBOARD_STATS").trim().uppercase()
                if (AssistantCapabilityRegistry.isSupported(scope)) scope else "GET_DASHBOARD_STATS"
            }
            "execute_planner_action" -> {
                val requested = json.optString("action", "").trim()
                if (requested.isBlank()) return null
                json.optString("extraJson", "").trim().takeIf { it.startsWith("{") }?.let { extraStr ->
                    runCatching { JSONObject(extraStr) }.getOrNull()?.let { extraObj ->
                        val keys = extraObj.keys()
                        while (keys.hasNext()) {
                            val key = keys.next()
                            if (!json.has(key)) json.put(key, extraObj.opt(key))
                        }
                    }
                }
                requested.uppercase()
            }
            else -> {
                val direct = toolName.trim().uppercase()
                if (AssistantCapabilityRegistry.isSupported(direct)) direct else return null
            }
        }

        val normalized = AssistantCapabilityRegistry.normalizeAlias(mappedAction)
        return normalized to json
    }
}
