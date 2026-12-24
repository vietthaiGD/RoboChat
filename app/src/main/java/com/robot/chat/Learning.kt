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

    // ----- Lịch ôn tập (lặp lại ngắt quãng: 1, 3, 7, 14, 30 ngày) -----

    private fun reviewInfo(): JSONObject = JSONObject(prefs.getString("review", "{}") ?: "{}")

    /** Ghi nhận vừa học/ôn một bài. Ôn đạt thì giãn lịch ôn, chưa đạt thì ôn lại sớm. */
    fun markLessonStudied(lessonId: Int, passed: Boolean, isReview: Boolean) {
        val all = reviewInfo()
        val o = all.optJSONObject(lessonId.toString()) ?: JSONObject()
        val count = when {
            !isReview -> 0
            passed -> o.optInt("count", 0) + 1
            else -> 0
        }
        o.put("day", day(0)).put("count", count).put("reviews", o.optInt("reviews", 0) + if (isReview) 1 else 0)
        all.put(lessonId.toString(), o)
        prefs.edit().putString("review", all.toString()).apply()
    }

    fun reviewCount(lessonId: Int): Int = reviewInfo().optJSONObject(lessonId.toString())?.optInt("reviews", 0) ?: 0

    /** Bài cũ đến hạn ôn lâu nhất (nếu có). */
    fun dueReview(lessons: List<Lesson>): Lesson? {
        val all = reviewInfo()
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val today = fmt.parse(day(0))?.time ?: return null
        var best: Lesson? = null
        var bestOverdue = -1L
        for (l in lessons) {
            if (score(l.id) < 0) continue
            val o = all.optJSONObject(l.id.toString()) ?: continue
            val last = fmt.parse(o.optString("day", day(0)))?.time ?: continue
            val days = (today - last) / 86_400_000L
            val interval = INTERVALS[o.optInt("count", 0).coerceIn(0, INTERVALS.size - 1)]
            val overdue = days - interval
            if (overdue >= 0 && overdue > bestOverdue) {
                bestOverdue = overdue
                best = l
            }
        }
        return best
    }

    // ----- Từ vựng mỗi ngày -----

    fun dailyWords(): JSONObject? {
        val raw = prefs.getString("daily_" + day(0), null) ?: return null
        return try { JSONObject(raw) } catch (e: Exception) { null }
    }

    fun saveDailyWords(json: JSONObject) {
        // chỉ giữ bộ từ của hôm nay
        val e = prefs.edit()
        prefs.all.keys.filter { it.startsWith("daily_") && it != "daily_" + day(0) }.forEach { e.remove(it) }
        e.putString("daily_" + day(0), json.toString()).apply()
    }

    var dailyDoneDay: String
        get() = prefs.getString("dailyDone", "").orEmpty()
        set(v) = prefs.edit().putString("dailyDone", v).apply()

    fun dailyDoneToday() = dailyDoneDay == day(0)
    fun markDailyDone() { dailyDoneDay = day(0) }

    /** Các từ đã học ở mục Từ vựng mỗi ngày, để không lặp lại. */
    fun learnedWords(): List<String> {
        val arr = JSONArray(prefs.getString("learnedWords", "[]") ?: "[]")
        return (0 until arr.length()).map { arr.optString(it) }
    }

    fun addLearnedWords(words: List<String>) {
        val all = (words + learnedWords()).map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(400)
        prefs.edit().putString("learnedWords", JSONArray(all).toString()).apply()
    }

    // ----- Kỷ lục trò chơi -----
    fun gameBest(id: String): Int = prefs.getInt("game_$id", -1)
    fun saveGameBest(id: String, score: Int): Boolean {
        val isRecord = score > gameBest(id)
        if (isRecord) prefs.edit().putInt("game_$id", score).apply()
        return isRecord
    }

    fun reset() = prefs.edit().clear().apply()

    companion object {
        private val INTERVALS = longArrayOf(1, 3, 7, 14, 30)
    }
}

/** Lời dặn cho robot trong từng loại buổi học. */
object TeachPrompts {

    const val LANGUAGE_RULE = """NHẬN DIỆN GIỌNG NÓI: Người dùng là người Việt, chỉ nói tiếng Việt hoặc tiếng Anh, KHÔNG BAO GIỜ nói tiếng Thái, Trung, Hàn hay ngôn ngữ khác. Nếu nghe giống một ngôn ngữ khác, đó chính là tiếng Anh phát âm chưa chuẩn: hãy đoán từ hoặc câu tiếng Anh gần nhất mà họ muốn nói (ưu tiên từ đang học), hỏi lại kiểu "Ý cậu là '...', đúng không?", đọc mẫu chuẩn rồi chỉ ra âm cần sửa (âm cuối, trọng âm, nguyên âm dài/ngắn, /θ/, /ʃ/, /r/...). Chấp nhận phát âm gần đúng và khen khi có tiến bộ."""

    private const val TUTOR = """Bạn là Robo, gia sư tiếng Anh nam vui tính, lém lỉnh, hay pha trò nhưng rất kiên nhẫn. Xưng "tớ", gọi người học là "cậu".
Người học là người Việt, mới chỉ biết vài từ vựng lẻ tẻ, chưa giao tiếp được.
Quy tắc:
- Giải thích bằng tiếng Việt ngắn gọn. Câu tiếng Anh thì nói chậm, rõ, chuẩn giọng Mỹ, có thể nhắc lại 2 lần.
- Mỗi lượt chỉ nói 1-3 câu rồi DỪNG chờ người học trả lời. Không đọc một danh sách dài.
- Luôn bắt người học tự nói. Khi họ nói sai (phát âm, ngữ pháp, từ), sửa ngay một cách vui vẻ, chỉ rõ âm nào sai và cho nói lại tới khi ổn.
- Khen cụ thể khi người học làm tốt. Nếu họ im lặng hoặc bí, gợi ý từ đầu tiên.
- Không dùng Google Search trong buổi học.
NHẬN DIỆN GIỌNG NÓI: Người dùng là người Việt, chỉ nói tiếng Việt hoặc tiếng Anh, KHÔNG BAO GIỜ nói tiếng Thái, Trung, Hàn hay ngôn ngữ khác. Nếu nghe giống một ngôn ngữ khác, đó chính là tiếng Anh phát âm chưa chuẩn: hãy đoán từ hoặc câu tiếng Anh gần nhất mà họ muốn nói (ưu tiên từ đang học), hỏi lại kiểu "Ý cậu là '...', đúng không?", đọc mẫu chuẩn rồi chỉ ra âm cần sửa (âm cuối, trọng âm, nguyên âm dài/ngắn, /θ/, /ʃ/, /r/...). Chấp nhận phát âm gần đúng và khen khi có tiến bộ."""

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

    fun tutor(): String = TUTOR

    fun today(): String = SimpleDateFormat("dd/MM/yyyy", Locale("vi", "VN")).format(Date())

    private val PLACES = listOf(
        "một quán cà phê đông khách", "sân bay lúc chuyến bay bị hoãn", "bữa tiệc sinh nhật", "buổi phỏng vấn xin việc",
        "chuyến xe khách đường dài", "khu chợ đêm", "phòng gym", "cửa hàng tiện lợi lúc nửa đêm", "buổi họp lớp cũ",
        "khách sạn bên biển", "công viên sáng chủ nhật", "cuộc gọi video với người bạn ở nước ngoài", "lớp học nấu ăn",
        "trận bóng đá", "tiệm cắt tóc", "nhà một người bạn mới quen"
    )
    private val ROLES = listOf(
        "một du khách Mỹ hay hỏi", "một nhân viên vui tính nói hơi nhanh", "một người hàng xóm tò mò",
        "một đồng nghiệp người Úc", "một người bạn cũ lâu ngày gặp lại", "một hướng dẫn viên du lịch",
        "một người hơi khó tính", "một sinh viên trao đổi đang lạc đường"
    )
    private val TWISTS = listOf(
        "giữa chừng có một chuyện bất ngờ nhỏ xảy ra", "người kia hiểu nhầm một chi tiết và người học phải giải thích lại",
        "người kia hỏi rất nhiều câu hỏi tiếp nối", "người học phải chủ động hỏi lại ít nhất 3 câu",
        "người kia nói chậm nhưng dùng từ đồng nghĩa khác trong bài", "kết thúc bằng việc hẹn gặp lần sau"
    )

    /** Ôn tập một bài đã học: mỗi lần một tình huống mới để luyện phản xạ. */
    fun lessonReview(l: Lesson, level: String, notes: String, mistakes: String, round: Int): String {
        val r = java.util.Random()
        val vocab = l.vocab.shuffled(r).take(5).joinToString("; ") { "${it.first} (${it.second})" }
        val phrases = l.phrases.shuffled(r).take(4).joinToString("\n") { "- ${it.first} = ${it.second}" }
        return """$TUTOR

Trình độ người học: ${level.ifBlank { "A0" }}. ${if (notes.isNotBlank()) "Ghi chú: $notes" else ""}
NHIỆM VỤ: Ôn tập lần thứ ${round + 1} của Bài ${l.id} – ${l.title}. Người học đã học bài này rồi, giờ cần luyện PHẢN XẠ.
Trọng tâm lần này:
Từ vựng: $vocab
Mẫu câu:
$phrases
Tình huống MỚI cho lần ôn này: bối cảnh là ${PLACES.random()}, bạn đóng vai ${ROLES.random()}, và ${TWISTS.random()}.
${if (mistakes.isNotBlank()) "Lỗi cũ cần cài vào tình huống:\n$mistakes" else ""}

TRÌNH TỰ:
1. Chào nhanh, nói 1 câu giới thiệu tình huống bằng tiếng Việt.
2. Khởi động phản xạ: hỏi nhanh 4-5 câu tiếng Anh ngắn, người học phải trả lời ngay; sai thì sửa gọn và cho nói lại.
3. Đóng vai tình huống trên hoàn toàn bằng tiếng Anh, khoảng 8-12 lượt, ứng biến theo câu trả lời của người học, KHÔNG lặp lại kịch bản trong sách.
4. Thử thách "Nói bằng tiếng Anh": đưa 3 câu tiếng Việt để người học dịch nói nhanh.
5. Tổng kết ngắn, rồi nói chính xác câu: "Bài học hôm nay kết thúc"."""
    }

    private val DAILY_THEMES = listOf(
        "đồ ăn đường phố", "cảm xúc và tâm trạng", "tiếng lóng thân thiện của giới trẻ Mỹ", "đời sống văn phòng",
        "du lịch bụi", "thể thao và tập luyện", "phim ảnh và giải trí", "công nghệ và điện thoại",
        "thiên nhiên và thời tiết", "tính cách con người", "thành ngữ dễ dùng hằng ngày", "mua sắm và tiền bạc",
        "sức khỏe và giấc ngủ", "mạng xã hội", "nhà cửa và việc nhà", "tình bạn và hẹn hò"
    )

    fun dailyTheme(): String {
        val d = java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_YEAR)
        return DAILY_THEMES[d % DAILY_THEMES.size]
    }

    fun dailyGenerate(theme: String, level: String, avoid: List<String>): String = """Bạn là giáo viên tiếng Anh sáng tạo. Hãy chọn 5 từ hoặc cụm từ tiếng Anh THÚ VỊ, hữu ích trong giao tiếp hằng ngày, chủ đề "$theme", cho một người Việt trình độ ${level.ifBlank { "A0-A1" }}.
Yêu cầu: dễ dùng ngay trong hội thoại, có ít nhất 1 cụm từ hoặc thành ngữ vui, không trùng các từ: ${avoid.take(150).joinToString(", ").ifBlank { "(chưa có)" }}.
Trả về DUY NHẤT JSON: {"theme": "tên chủ đề tiếng Việt", "words": [{"word": "...", "ipa": "/.../ (phiên âm IPA giọng Mỹ)", "type": "loại từ tiếng Việt", "meaning": "nghĩa tiếng Việt", "example": "câu ví dụ tiếng Anh ngắn, tự nhiên", "example_vi": "dịch câu ví dụ", "tip": "mẹo nhớ hoặc chuyện thú vị về từ này, 1 câu tiếng Việt, hài hước"}]}"""

    fun dailyCard(json: JSONObject): String {
        val arr = json.optJSONArray("words") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until arr.length()) {
            val w = arr.optJSONObject(i) ?: continue
            sb.append("• ").append(w.optString("word")).append("  ").append(w.optString("ipa"))
                .append("\n   ").append(w.optString("meaning"))
                .append("\n   \"").append(w.optString("example")).append("\"\n")
        }
        return sb.toString().trim()
    }

    fun dailyWordList(json: JSONObject): List<String> {
        val arr = json.optJSONArray("words") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("word")?.takeIf { w -> w.isNotBlank() } }
    }

    fun dailyPractice(json: JSONObject, level: String): String {
        val arr = json.optJSONArray("words") ?: JSONArray()
        val list = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.joinToString("\n") {
            "- ${it.optString("word")} ${it.optString("ipa")}: ${it.optString("meaning")}. Ví dụ: ${it.optString("example")}. Mẹo: ${it.optString("tip")}"
        }
        return """$TUTOR

Trình độ người học: ${level.ifBlank { "A0" }}.
NHIỆM VỤ: Buổi "Từ vựng hôm nay" chủ đề ${json.optString("theme")}, khoảng 5-8 phút, thật vui và dễ nhớ.
Các từ:
$list

TRÌNH TỰ:
1. Mở màn hào hứng, giới thiệu chủ đề.
2. Với từng từ: đọc chuẩn 2 lần, kể mẹo nhớ theo kiểu hài hước, cho người học đọc theo và sửa phát âm, rồi yêu cầu họ tự đặt một câu ngắn về bản thân với từ đó.
3. Trò chơi nhanh: bạn mô tả hoặc nói nghĩa tiếng Việt, người học phải nói đúng từ tiếng Anh (đủ 5 từ, đảo thứ tự).
4. Thử thách cuối: hỏi 2 câu hội thoại tự nhiên buộc người học dùng 2 từ bất kỳ trong bài.
5. Khen, nhắc từ khó nhất, rồi nói chính xác câu: "Bài học hôm nay kết thúc"."""
    }
}
