package com.astry.code.data

import org.json.JSONArray
import org.json.JSONObject

data class Chat(val id: Long, val title: String, val agentId: String, val updated: Long, val pinned: Boolean = false, val projectId: Long? = null)

/** A set of chats that share instructions. */
data class Project(val id: Long, val name: String, val instructions: String)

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

/**
 * [path] is set for images (a private JPEG copy); [text] is set for text files.
 * A video keeps stills taken evenly from it in [frames], its [path] is the first one, and [times] says when each is, in seconds.
 */
data class Attachment(val name: String, val path: String? = null, val text: String? = null, val frames: List<String> = emptyList(), val times: List<Int> = emptyList(), val seconds: Int = 0) {
    val files: List<String> get() = frames.ifEmpty { listOfNotNull(path) }

    fun json(): JSONObject = JSONObject().put("name", name).put("path", path).put("text", text).apply {
        if (frames.isNotEmpty()) put("frames", JSONArray(frames)).put("times", JSONArray(times)).put("seconds", seconds)
    }

    companion object {
        fun parse(o: JSONObject) = Attachment(
            o.getString("name"),
            if (o.isNull("path")) null else o.getString("path"),
            if (o.isNull("text")) null else o.getString("text"),
            o.optJSONArray("frames")?.let { l -> List(l.length()) { l.getString(it) } }.orEmpty(),
            o.optJSONArray("times")?.let { l -> List(l.length()) { l.getInt(it) } }.orEmpty(),
            o.optInt("seconds"),
        )
    }
}

/** Instructions the user installed. [files] are the texts that came with it, by path. */
data class Skill(val id: Long, val name: String, val description: String, val body: String, val files: Map<String, String> = emptyMap(), val on: Boolean = true)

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
