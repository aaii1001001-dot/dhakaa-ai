package com.astry.code.data

import org.json.JSONArray
import org.json.JSONObject

data class Chat(val id: Long, val title: String, val agentId: String, val updated: Long)

/** One message, stored in the same shape the chat-completions API uses. */
data class Msg(
    val id: Long = 0,
    val role: String,
    val content: String = "",
    val toolCalls: JSONArray? = null,
    val toolCallId: String? = null,
    val toolName: String? = null,
    val reasoning: String = "",
    val attachments: List<Attachment> = emptyList(),
    val error: String? = null,
)

/** [path] is set for images (a private JPEG copy); [text] is set for text files. */
data class Attachment(val name: String, val path: String? = null, val text: String? = null) {
    fun json(): JSONObject = JSONObject().put("name", name).put("path", path).put("text", text)

    companion object {
        fun parse(o: JSONObject) = Attachment(
            o.getString("name"),
            if (o.isNull("path")) null else o.getString("path"),
            if (o.isNull("text")) null else o.getString("text"),
        )
    }
}

data class Memory(val id: Long, val text: String)

data class Agent(
    val id: String,
    val name: String,
    val role: String,
    val prompt: String,
    val tools: Set<String>,
    val source: String,
    /** Private file path of a user-chosen picture; built-in art is looked up by [id]. */
    val avatar: String? = null,
    val custom: Boolean = false,
)
