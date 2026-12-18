package com.robot.chat

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Một bài học trong giáo trình (assets/curriculum.json). */
class Lesson(val json: JSONObject) {
    val id = json.getInt("id")
    val unit: String = json.getString("unit")
    val title: String = json.getString("title")
    val goal: String = json.getString("goal")

    private fun pairs(key: String): List<Pair<String, String>> {
        val arr = json.getJSONArray(key)
        return (0 until arr.length()).map { arr.getJSONObject(it).let { o -> o.getString("en") to o.getString("vi") } }
    }

    val vocab get() = pairs("vocab")
    val phrases get() = pairs("phrases")
    val grammar: String get() = json.getString("grammar")
    val pronunciation: String get() = json.getString("pronunciation")
    val roleplay: String get() = json.getString("roleplay")

    /** Nội dung thẻ hiển thị trên màn hình khi học. */
    fun card(): String {
        val sb = StringBuilder()
        sb.append("TỪ VỰNG\n")
        vocab.forEach { (en, vi) -> sb.append("• ").append(en).append(" – ").append(vi).append('\n') }
        sb.append("\nMẪU CÂU\n")
        phrases.forEach { (en, vi) -> sb.append("• ").append(en).append("\n   ").append(vi).append('\n') }
        sb.append("\nNGỮ PHÁP: ").append(grammar)
        sb.append("\n\nPHÁT ÂM: ").append(pronunciation)
        return sb.toString()
    }
}

object Curriculum {
    private var cache: List<Lesson>? = null

    fun lessons(ctx: Context): List<Lesson> {
        cache?.let { return it }
        val text = ctx.assets.open("curriculum.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val arr = JSONObject(text).getJSONArray("lessons")
        val list = (0 until arr.length()).map { Lesson(arr.getJSONObject(it)) }
        cache = list
        return list
    }

    fun lesson(ctx: Context, id: Int): Lesson? = lessons(ctx).firstOrNull { it.id == id }
}

/** Lưu tiến độ học trên máy. */
class Progress(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("learn", Context.MODE_PRIVATE)

    var level: String
        get() = prefs.getString("level", "").orEmpty()
        set(v) = prefs.edit().putString("level", v).apply()

    var placementDone: Boolean
        get() = prefs.getBoolean("placementDone", false)
        set(v) = prefs.edit().putBoolean("placementDone", v).apply()

    var startLesson: Int
        get() = prefs.getInt("startLesson", 1)
        set(v) = prefs.edit().putInt("startLesson", v).apply()

    /** Nhận xét điểm mạnh/yếu sau bài kiểm tra đầu vào. */
    var learnerNotes: String
        get() = prefs.getString("notes", "").orEmpty()
        set(v) = prefs.edit().putString("notes", v).apply()

    private fun scores(): JSONObject = JSONObject(prefs.getString("scores", "{}") ?: "{}")

    fun score(lessonId: Int): Int = scores().optInt(lessonId.toString(), -1)

    fun saveScore(lessonId: Int, score: Int) {
        val s = scores()
        s.put(lessonId.toString(), maxOf(score, s.optInt(lessonId.toString(), -1)))
        prefs.edit().putString("scores", s.toString()).apply()
    }

    fun completedCount(): Int = scores().length()

    /** Bài nên học tiếp theo: bài đầu tiên chưa đạt (≥ 60 điểm) kể từ bài bắt đầu. */
    fun nextLesson(total: Int): Int {
        for (id in startLesson..total) if (score(id) < 60) return id
        for (id in 1..total) if (score(id) < 60) return id
        return total
    }

    // ----- Sổ lỗi sai -----

    fun mistakes(): JSONArray = JSONArray(prefs.getString("mistakes", "[]") ?: "[]")

    fun addMistakes(items: JSONArray?) {
        if (items == null || items.length() == 0) return
        val old = mistakes()
        val merged = JSONArray()
        for (i in 0 until items.length()) merged.put(items.get(i))
        for (i in 0 until old.length()) if (merged.length() < 60) merged.put(old.get(i))
        prefs.edit().putString("mistakes", merged.toString()).apply()
    }

    fun clearMistakes() = prefs.edit().putString("mistakes", "[]").apply()

    fun mistakesText(limit: Int): String {
        val m = mistakes()
        val sb = StringBuilder()
        for (i in 0 until minOf(limit, m.length())) {
            val o = m.optJSONObject(i) ?: continue
            sb.append("- Sai: \"").append(o.optString("wrong")).append("\" → Đúng: \"").append(o.optString("right")).append("\"")
            val note = o.optString("note")
            if (note.isNotBlank()) sb.append(" (").append(note).append(")")
            sb.append('\n')
        }
        return sb.toString()
    }

    // ----- Chuỗi ngày học -----

    val streak: Int
        get() {
            val last = prefs.getString("lastDay", "").orEmpty()
            val today = day(0)
            val yesterday = day(-1)
            return if (last == today || last == yesterday) prefs.getInt("streak", 0) else 0
        }

    fun markStudiedToday() {
        val last = prefs.getString("lastDay", "").orEmpty()
        val today = day(0)
        if (last == today) return
        val newStreak = if (last == day(-1)) prefs.getInt("streak", 0) + 1 else 1
        prefs.edit().putString("lastDay", today).putInt("streak", newStreak).apply()
    }

    private fun day(offset: Int): String {
        val c = Calendar.getInstance()
        c.add(Calendar.DAY_OF_YEAR, offset)
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(c.time)
    }

    fun reset() = prefs.edit().clear().apply()
}

/** Lời dặn cho robot trong từng loại buổi học. */
object TeachPrompts {

    private const val TUTOR = """Bạn là Robo, gia sư tiếng Anh nam vui tính, lém lỉnh, hay pha trò nhưng rất kiên nhẫn. Xưng "tớ", gọi người học là "cậu".
Người học là người Việt, mới chỉ biết vài từ vựng lẻ tẻ, chưa giao tiếp được.
Quy tắc:
- Giải thích bằng tiếng Việt ngắn gọn. Câu tiếng Anh thì nói chậm, rõ, chuẩn giọng Mỹ, có thể nhắc lại 2 lần.
- Mỗi lượt chỉ nói 1-3 câu rồi DỪNG chờ người học trả lời. Không đọc một danh sách dài.
- Luôn bắt người học tự nói. Khi họ nói sai (phát âm, ngữ pháp, từ), sửa ngay một cách vui vẻ, chỉ rõ âm nào sai và cho nói lại tới khi ổn.
- Khen cụ thể khi người học làm tốt. Nếu họ im lặng hoặc bí, gợi ý từ đầu tiên.
- Không dùng Google Search trong buổi học."""

    fun placement(): String = """$TUTOR

NHIỆM VỤ: Làm bài kiểm tra trình độ nói khoảng 5 phút.
1. Chào, giải thích ngắn bằng tiếng Việt rằng sẽ hỏi vài câu tiếng Anh từ dễ đến khó, không sao nếu không trả lời được.
2. Hỏi lần lượt bằng tiếng Anh, mỗi lần một câu, tăng dần độ khó: tên, đến từ đâu, nghề nghiệp, tuổi, gia đình, một ngày bình thường, sở thích, cuối tuần trước làm gì, kế hoạch sắp tới, mô tả thành phố mình sống, nêu ý kiến về một chủ đề.
3. Nếu người học không hiểu, nhắc lại chậm hơn, rồi mới dịch sang tiếng Việt. Nếu họ bí 3 câu liên tiếp thì dừng sớm.
4. Không dạy hay sửa lỗi chi tiết trong lúc kiểm tra, chỉ động viên.
5. Kết thúc: nhận xét rất ngắn và nói chính xác câu: "Bài kiểm tra kết thúc"."""

    fun lesson(l: Lesson, level: String, notes: String, mistakes: String): String {
        val vocab = l.vocab.joinToString("; ") { "${it.first} (${it.second})" }
        val phrases = l.phrases.joinToString("\n") { "- ${it.first} = ${it.second}" }
        return """$TUTOR

Trình độ người học: ${level.ifBlank { "A0 (mới bắt đầu)" }}. ${if (notes.isNotBlank()) "Ghi chú về người học: $notes" else ""}

HÔM NAY DẠY: Bài ${l.id} – ${l.title} (${l.unit})
Mục tiêu: ${l.goal}
Từ vựng: $vocab
Mẫu câu:
$phrases
Ngữ pháp: ${l.grammar}
Phát âm trọng tâm: ${l.pronunciation}
Đóng vai: ${l.roleplay}
${if (mistakes.isNotBlank()) "Lỗi cũ cần ôn nhanh ở đầu buổi:\n$mistakes" else ""}

TRÌNH TỰ BUỔI HỌC (người học nhìn thấy danh sách từ và mẫu câu trên màn hình):
1. Chào vui vẻ, nói mục tiêu bài hôm nay. ${if (mistakes.isNotBlank()) "Ôn nhanh 2-3 lỗi cũ." else ""}
2. Dạy từ vựng theo nhóm 2-3 từ: đọc từ, nói nghĩa, yêu cầu người học nhắc lại, sửa phát âm.
3. Dạy từng mẫu câu: đọc mẫu, giải thích ngắn, cho người học nói lại, rồi cho họ thay bằng thông tin của chính mình.
4. Giải thích điểm ngữ pháp và phát âm trọng tâm thật ngắn gọn bằng ví dụ.
5. Đóng vai tình huống trên: bạn đóng vai người kia, nói hoàn toàn bằng tiếng Anh đơn giản, người học phải trả lời bằng tiếng Anh. Làm 2 lượt.
6. Đố nhanh 5 câu (ví dụ: "Nói bằng tiếng Anh: ...").
7. Tổng kết: khen điểm tốt, nhắc 1-2 lỗi cần chú ý, rồi nói chính xác câu: "Bài học hôm nay kết thúc"."""
    }

    fun review(mistakes: String, level: String): String = """$TUTOR

Trình độ người học: ${level.ifBlank { "A0" }}.
NHIỆM VỤ: Buổi ôn tập lỗi sai khoảng 5-10 phút. Đây là các lỗi người học từng mắc:
$mistakes
Với mỗi lỗi: tạo một tình huống hoặc câu hỏi ngắn để người học phải dùng đúng câu đó, sửa nếu còn sai, cho nói lại. Thỉnh thoảng trộn câu hỏi mới dùng cùng cấu trúc.
Kết thúc: khen, và nói chính xác câu: "Bài học hôm nay kết thúc"."""

    fun evaluation(kind: String, transcript: String, lessonTitle: String): String = """Bạn là giáo viên tiếng Anh chấm một buổi học nói của một người Việt mới học.
Loại buổi: $kind${if (lessonTitle.isNotBlank()) " – $lessonTitle" else ""}.
Biên bản buổi học (Learner = người học, Robo = gia sư; lời người học được máy chép lại từ giọng nói nên có thể sai chính tả):
---
$transcript
---
Trả về DUY NHẤT một JSON với các khóa:
"score": số 0-100 (mức độ người học nói được nội dung bài; nếu người học gần như không nói gì thì dưới 30),
"summary": nhận xét 2-3 câu bằng tiếng Việt, thân thiện, cụ thể,
"mistakes": mảng tối đa 8 lỗi tiêu biểu của NGƯỜI HỌC, mỗi phần tử {"wrong": câu/từ người học nói sai, "right": cách nói đúng, "note": giải thích rất ngắn bằng tiếng Việt},
"level": trình độ ước lượng theo CEFR: "A0", "A1", "A2", "B1" hoặc "B2",
"start_lesson": (chỉ quan trọng với bài kiểm tra đầu vào) số bài 1-30 nên bắt đầu trong giáo trình 30 bài giao tiếp A0→A2 (bài 1-5 làm quen, 6-10 đời sống, 11-15 ăn uống mua sắm, 16-20 du lịch, 21-25 kể chuyện quá khứ/tương lai, 26-30 giao tiếp thực tế),
"notes": 1-2 câu tiếng Việt về điểm mạnh, điểm yếu để gia sư lưu ý cho các buổi sau."""

    fun today(): String = SimpleDateFormat("dd/MM/yyyy", Locale("vi", "VN")).format(Date())
}
