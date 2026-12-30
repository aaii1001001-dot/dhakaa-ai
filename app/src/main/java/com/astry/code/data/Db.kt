package com.astry.code.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

/** Local persistence. Every method touches disk: call from a background dispatcher. */
class Db(ctx: Context) : SQLiteOpenHelper(ctx, "astry.db", null, 2) {
    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE chats(id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, agent TEXT NOT NULL, updated INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE messages(id INTEGER PRIMARY KEY AUTOINCREMENT, chat INTEGER NOT NULL REFERENCES chats(id) ON DELETE CASCADE, role TEXT NOT NULL, content TEXT NOT NULL, extra TEXT NOT NULL)")
        db.execSQL("CREATE INDEX messages_chat ON messages(chat)")
        db.execSQL("CREATE TABLE memory(id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL)")
        db.execSQL("CREATE TABLE agents(id TEXT PRIMARY KEY, json TEXT NOT NULL)")
        onUpgrade(db, 1, 2)
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old < 2) db.execSQL("CREATE TABLE skills(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL UNIQUE COLLATE NOCASE, json TEXT NOT NULL)")
    }

    private fun <T> Cursor.all(f: (Cursor) -> T): List<T> = use { c -> buildList { while (c.moveToNext()) add(f(c)) } }

    fun chats(query: String = ""): List<Chat> {
        val q = "%" + query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        return readableDatabase.rawQuery(
            "SELECT id,title,agent,updated FROM chats WHERE title LIKE ?1 ESCAPE '\\' OR id IN " +
                "(SELECT chat FROM messages WHERE role IN('user','assistant') AND content LIKE ?1 ESCAPE '\\') ORDER BY updated DESC",
            arrayOf(q),
        ).all { Chat(it.getLong(0), it.getString(1), it.getString(2), it.getLong(3)) }
    }

    fun newChat(title: String, agent: String): Long = writableDatabase.insertOrThrow("chats", null, ContentValues().apply {
        put("title", title); put("agent", agent); put("updated", System.currentTimeMillis())
    })

    fun rename(id: Long, title: String) {
        writableDatabase.update("chats", ContentValues().apply { put("title", title) }, "id=?", arrayOf("$id"))
    }

    fun setChatAgent(id: Long, agent: String) {
        writableDatabase.update("chats", ContentValues().apply { put("agent", agent) }, "id=?", arrayOf("$id"))
    }

    fun deleteChat(id: Long) { writableDatabase.delete("chats", "id=?", arrayOf("$id")) }

    fun messages(chat: Long): List<Msg> =
        readableDatabase.rawQuery("SELECT id,role,content,extra FROM messages WHERE chat=? ORDER BY id", arrayOf("$chat")).all {
            val x = JSONObject(it.getString(3))
            Msg(
                id = it.getLong(0), role = it.getString(1), content = it.getString(2),
                toolCalls = x.optJSONArray("tool_calls"),
                toolCallId = x.str("tool_call_id"), toolName = x.str("tool_name"),
                reasoning = x.str("reasoning").orEmpty(), error = x.str("error"),
                attachments = x.optJSONArray("att").objects().map(Attachment::parse),
            )
        }

    fun add(chat: Long, m: Msg): Msg {
        val x = JSONObject().put("tool_calls", m.toolCalls).put("tool_call_id", m.toolCallId).put("tool_name", m.toolName)
            .put("error", m.error)
        if (m.reasoning.isNotEmpty()) x.put("reasoning", m.reasoning)
        if (m.attachments.isNotEmpty()) x.put("att", JSONArray(m.attachments.map { it.json() }))
        val id = writableDatabase.insertOrThrow("messages", null, ContentValues().apply {
            put("chat", chat); put("role", m.role); put("content", m.content); put("extra", x.toString())
        })
        writableDatabase.update("chats", ContentValues().apply { put("updated", System.currentTimeMillis()) }, "id=?", arrayOf("$chat"))
        return m.copy(id = id)
    }

    /** Removes [id] and everything after it, used by "retry". */
    fun deleteFrom(chat: Long, id: Long) { writableDatabase.delete("messages", "chat=? AND id>=?", arrayOf("$chat", "$id")) }

    fun memories(): List<Memory> = readableDatabase.rawQuery("SELECT id,text FROM memory ORDER BY id", null).all { Memory(it.getLong(0), it.getString(1)) }
    fun addMemory(t: String) { writableDatabase.insertOrThrow("memory", null, ContentValues().apply { put("text", t) }) }
    fun deleteMemory(id: Long) { writableDatabase.delete("memory", "id=?", arrayOf("$id")) }

    fun skills(): List<Skill> = readableDatabase.rawQuery("SELECT id,name,json FROM skills ORDER BY id", null).all {
        val o = JSONObject(it.getString(2)); val f = o.getJSONObject("files")
        Skill(it.getLong(0), it.getString(1), o.getString("description"), o.getString("body"), f.keys().asSequence().associateWith(f::getString), o.getBoolean("on"))
    }

    /** Id 0 adds it, taking the place of a skill with the same name. */
    fun saveSkill(s: Skill) {
        val o = JSONObject().put("description", s.description).put("body", s.body).put("files", JSONObject(s.files)).put("on", s.on)
        writableDatabase.insertWithOnConflict("skills", null, ContentValues().apply { if (s.id != 0L) put("id", s.id); put("name", s.name); put("json", o.toString()) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deleteSkill(id: Long) { writableDatabase.delete("skills", "id=?", arrayOf("$id")) }

    /** Rows are user-made agents and user edits of the built-in ones. */
    fun agents(): List<Agent> = readableDatabase.rawQuery("SELECT json FROM agents ORDER BY rowid", null).all {
        val o = JSONObject(it.getString(0))
        Agent(
            o.getString("id"), o.getString("name"), o.getString("role"), o.getString("prompt"),
            o.getJSONArray("tools").strings().toSet(), o.getString("source"), o.str("avatar"), o.getBoolean("custom"),
        )
    }

    fun saveAgent(a: Agent) {
        val o = JSONObject().put("id", a.id).put("name", a.name).put("role", a.role).put("prompt", a.prompt)
            .put("tools", JSONArray(a.tools)).put("source", a.source).put("avatar", a.avatar).put("custom", a.custom)
        writableDatabase.insertWithOnConflict("agents", null, ContentValues().apply { put("id", a.id); put("json", o.toString()) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deleteAgent(id: String) { writableDatabase.delete("agents", "id=?", arrayOf(id)) }
}

fun JSONObject.str(k: String): String? = if (isNull(k)) null else optString(k)
fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }
