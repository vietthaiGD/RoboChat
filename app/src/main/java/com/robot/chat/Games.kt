package com.robot.chat

import android.content.Context
import org.json.JSONObject

/** Một trò chơi (assets/games.json, dùng chung với bản web). */
class GameDef(o: JSONObject) {
    val id: String = o.getString("id")
    val kind: String = o.getString("kind")      // "voice" = chơi bằng giọng với Robo, "tap" = chạm trên màn hình
    val icon: String = o.getString("icon")
    val title: String = o.getString("title")
    val desc: String = o.getString("desc")
    val rules: String = o.optString("rules")
    val prompt: String = o.optString("prompt")
}

object Games {
    private var cache: Pair<String, List<GameDef>>? = null

    private fun load(ctx: Context): Pair<String, List<GameDef>> {
        cache?.let { return it }
        val text = ctx.assets.open("games.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val j = JSONObject(text)
        val arr = j.getJSONArray("games")
        val list = (0 until arr.length()).map { GameDef(arr.getJSONObject(it)) }
        return (j.getString("common") to list).also { cache = it }
    }

    fun all(ctx: Context): List<GameDef> = load(ctx).second
    fun def(ctx: Context, id: String): GameDef? = all(ctx).firstOrNull { it.id == id }

    /** Các bài dùng làm nguồn từ vựng: những bài đã học (ít nhất 5 bài đầu). */
    fun lessons(ctx: Context, p: Progress): List<Lesson> {
        val all = Curriculum.lessons(ctx)
        val studied = all.filter { p.score(it.id) >= 0 }.maxOfOrNull { it.id } ?: 0
        val upTo = maxOf(5, studied, if (p.placementDone) p.nextLesson(all.size) else 0)
        return all.filter { it.id <= upTo }
    }

    fun vocab(ctx: Context, p: Progress): List<Pair<String, String>> =
        lessons(ctx, p).flatMap { it.vocab }.distinctBy { it.first.lowercase() }

    fun phrases(ctx: Context, p: Progress): List<Pair<String, String>> =
        lessons(ctx, p).flatMap { it.phrases }.distinctBy { it.first.lowercase() }

    fun prompt(ctx: Context, g: GameDef, p: Progress): String {
        val v = vocab(ctx, p).shuffled().take(30).joinToString("; ") { "${it.first} (${it.second})" }
        val ph = phrases(ctx, p).shuffled().take(12).joinToString("; ") { "${it.first} = ${it.second}" }
        val common = load(ctx).first
            .replace("{LEVEL}", p.level.ifBlank { "A0-A1" })
            .replace("{VOCAB}", v)
            .replace("{PHRASES}", ph)
        return TeachPrompts.tutor() + "\n\n" + common + "\n\n" + g.prompt
    }
}
