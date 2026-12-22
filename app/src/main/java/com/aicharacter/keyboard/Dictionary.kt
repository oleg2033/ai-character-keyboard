package com.aicharacter.keyboard

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Частотный словарь + выученные слова + биграммы + недавние слова.
 * Всё хранится в SharedPreferences в виде JSON.
 */
class Dictionary(private val prefs: SharedPreferences) {

    private val learned = HashMap<String, Int>()
    private val bigrams = HashMap<String, HashMap<String, Int>>()
    private val recent = ArrayList<String>()

    init {
        load()
    }

    private fun load() {
        try {
            prefs.getString(KEY_DICT, null)?.let { raw ->
                val o = JSONObject(raw)
                for (k in o.keys()) learned[k] = o.optInt(k)
            }
        } catch (_: Exception) {
        }
        try {
            prefs.getString(KEY_BIGRAMS, null)?.let { raw ->
                val o = JSONObject(raw)
                for (prev in o.keys()) {
                    val inner = o.optJSONObject(prev) ?: continue
                    val m = HashMap<String, Int>()
                    for (next in inner.keys()) m[next] = inner.optInt(next)
                    bigrams[prev] = m
                }
            }
        } catch (_: Exception) {
        }
        try {
            prefs.getString(KEY_RECENT, null)?.let { raw ->
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val w = arr.optString(i)
                    if (w.isNotEmpty()) recent.add(w)
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun save() {
        try {
            val d = JSONObject()
            for ((k, v) in learned) d.put(k, v)
            val b = JSONObject()
            for ((prev, map) in bigrams) {
                val inner = JSONObject()
                for ((next, v) in map) inner.put(next, v)
                b.put(prev, inner)
            }
            prefs.edit()
                .putString(KEY_DICT, d.toString())
                .putString(KEY_BIGRAMS, b.toString())
                .putString(KEY_RECENT, JSONArray(recent).toString())
                .apply()
        } catch (_: Exception) {
        }
    }

    /** Запоминает слово и его частоту. */
    fun learn(raw: String) {
        val word = raw.trim().lowercase()
        if (word.length < 2 || word.length > 32) return
        if (!isWord(word)) return
        learned[word] = (learned[word] ?: 0) + 1
        recent.remove(word)
        recent.add(0, word)
        while (recent.size > MAX_RECENT) recent.removeAt(recent.size - 1)
        if (learned.size > MAX_LEARNED) pruneLearned()
        save()
    }

    /** Запоминает пару «предыдущее слово -> следующее слово». */
    fun learnBigram(prevRaw: String, nextRaw: String) {
        val prev = prevRaw.trim().lowercase()
        val next = nextRaw.trim().lowercase()
        if (prev.length < 1 || next.length < 2) return
        if (!isWord(prev) || !isWord(next)) return
        if (bigrams.size > MAX_BIGRAM_KEYS && !bigrams.containsKey(prev)) {
            bigrams.remove(bigrams.keys.first())
        }
        val map = bigrams.getOrPut(prev) { HashMap() }
        map[next] = (map[next] ?: 0) + 1
        if (map.size > MAX_BIGRAM_NEXT) {
            val weakest = map.entries.minByOrNull { it.value }?.key
            if (weakest != null) map.remove(weakest)
        }
        save()
    }

    private fun pruneLearned() {
        val keep = learned.entries.sortedByDescending { it.value }.take(MAX_LEARNED - 100)
        learned.clear()
        for ((k, v) in keep) learned[k] = v
    }

    /**
     * Подсказки над клавиатурой.
     * @param prefix недописанное слово (может быть пустым).
     * @param prevWord слово перед текущим (для биграмм).
     */
    fun suggest(prefix: String, prevWord: String?, limit: Int = 3): List<String> {
        if (prefix.isNotEmpty()) {
            val lower = prefix.lowercase()
            val prev = prevWord?.lowercase()
            val scores = HashMap<String, Double>()
            for ((w, base) in builtin) {
                if (!w.startsWith(lower)) continue
                if (w == lower) continue
                scores[w] = base + (learned[w]?.let { it * 12.0 } ?: 0.0)
            }
            for ((w, count) in learned) {
                if (!w.startsWith(lower) || w == lower) continue
                scores[w] = (scores[w] ?: 0.0) + count * 12.0 + 5.0
            }
            if (prev != null) {
                bigrams[prev]?.let { map ->
                    for ((w, count) in map) {
                        if (w != lower && w.startsWith(lower)) {
                            val bonus = count * 18.0
                            scores[w] = (scores[w] ?: 10.0) + bonus
                        }
                    }
                }
            }
            for ((idx, w) in recent.withIndex()) {
                if (idx >= MAX_RECENT) break
                if (w != lower && w.startsWith(lower)) {
                    scores[w] = (scores[w] ?: 8.0) + 8.0 - idx * 0.05
                }
            }
            return scores.entries
                .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key.length })
                .take(limit)
                .map { adaptCase(it.key, prefix) }
        }

        // Пустой префикс: следующее слово по биграмме или недавние слова.
        val result = ArrayList<String>()
        prevWord?.lowercase()?.let { prev ->
            bigrams[prev]?.entries
                ?.sortedByDescending { it.value }
                ?.take(limit)
                ?.forEach { result.add(it.key) }
        }
        if (result.size < limit) {
            for (w in recent) {
                if (result.size >= limit) break
                if (w !in result && w != prevWord?.lowercase()) result.add(w)
            }
        }
        return result
    }

    private fun adaptCase(word: String, prefix: String): String {
        if (prefix.isEmpty()) return word
        if (prefix.length >= 2 && prefix == prefix.uppercase()) return word.uppercase()
        return if (prefix[0].isUpperCase()) {
            word.replaceFirstChar { it.uppercaseChar() }
        } else word
    }

    // ---------- Закреплённые плашки ----------

    fun getPinned(): List<String> {
        val out = ArrayList<String>()
        try {
            prefs.getString(KEY_PINNED, null)?.let { raw ->
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i)
                    if (s.isNotEmpty()) out.add(s)
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    fun addPinned(text: String): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return false
        val list = getPinned().toMutableList()
        if (clean in list) return false
        list.add(0, clean)
        while (list.size > MAX_PINNED) list.removeAt(list.size - 1)
        savePinned(list)
        return true
    }

    fun updatePinned(oldText: String, newText: String): Boolean {
        val clean = newText.trim()
        if (clean.isEmpty()) return false
        val list = getPinned().toMutableList()
        val index = list.indexOf(oldText)
        if (index < 0) return false
        if (clean != oldText && list.contains(clean)) return false
        list[index] = clean
        savePinned(list)
        return true
    }

    fun removePinned(text: String) {
        val list = getPinned().toMutableList()
        list.remove(text)
        savePinned(list)
    }

    private fun savePinned(list: List<String>) {
        prefs.edit().putString(KEY_PINNED, JSONArray(list).toString()).apply()
    }

    // ---------- Язык ----------

    var language: String
        get() = prefs.getString(KEY_LANG, "ru") ?: "ru"
        set(value) = prefs.edit().putString(KEY_LANG, value).apply()

    companion object {
        private const val KEY_DICT = "dict_words"
        private const val KEY_BIGRAMS = "dict_bigrams"
        private const val KEY_RECENT = "dict_recent"
        private const val KEY_PINNED = "pinned_chips"
        private const val KEY_LANG = "language"

        private const val MAX_RECENT = 60
        private const val MAX_LEARNED = 600
        private const val MAX_BIGRAM_KEYS = 400
        private const val MAX_BIGRAM_NEXT = 8
        private const val MAX_PINNED = 30

        private val RU_WORDS = listOf(
            "и", "в", "не", "на", "я", "что", "он", "с", "а", "то", "как", "она", "это", "по", "но",
            "они", "к", "у", "ты", "из", "мы", "за", "вы", "так", "же", "от", "этот", "который",
            "мочь", "человек", "о", "один", "ещё", "бы", "все", "когда", "уже", "для", "вот", "кто",
            "да", "говорить", "знать", "стать", "есть", "хотеть", "идти", "до", "сам", "твой", "мой",
            "свой", "наш", "ваш", "его", "её", "их", "себя", "меня", "тебя", "нас", "вас", "них",
            "привет", "здравствуй", "пока", "прощай", "спасибо", "пожалуйста", "извини", "прости",
            "нет", "может", "конечно", "хорошо", "ладно", "правда", "почему", "зачем", "где", "куда",
            "откуда", "какой", "какая", "какое", "какие", "такой", "такая", "очень", "просто",
            "теперь", "потом", "сейчас", "здесь", "там", "туда", "сюда", "всегда", "никогда",
            "иногда", "снова", "опять", "вдруг", "даже", "тоже", "только", "вместе", "рядом",
            "дом", "мир", "жизнь", "время", "день", "ночь", "утро", "вечер", "рука", "руки",
            "глаза", "голова", "лицо", "сердце", "душа", "мысль", "слово", "слова", "голос",
            "взгляд", "дело", "место", "друг", "друзья", "люди", "женщина", "мужчина", "девушка",
            "парень", "ребёнок", "мать", "отец", "брат", "сестра", "любовь", "страх", "боль",
            "смех", "улыбка", "слёзы", "радость", "грусть", "злость", "надежда", "мечта", "свет",
            "тьма", "огонь", "вода", "ветер", "земля", "небо", "солнце", "луна", "звезда",
            "звёзды", "дождь", "снег", "холод", "тепло", "тишина", "звук", "шаг", "дверь", "окно",
            "стол", "стул", "книга", "письмо", "телефон", "машина", "улица", "город", "лес",
            "море", "гора", "дорога", "кровь", "смерть", "сила", "слабость", "ложь", "тайна",
            "сон", "явь", "страшно", "смешно", "грустно", "радостно", "спокойно", "тихо",
            "громко", "быстро", "медленно", "осторожно", "внимательно", "внимание",
            "посмотреть", "посмотрел", "посмотрела", "сказал", "сказала", "спросил", "спросила",
            "ответил", "ответила", "улыбнулся", "улыбнулась", "усмехнулся", "усмехнулась",
            "вздохнул", "вздохнула", "кивнул", "кивнула", "покачал", "покачала", "пожал",
            "пожала", "плечами", "прошептал", "прошептала", "произнёс", "произнесла",
            "засмеялся", "засмеялась", "нахмурился", "нахмурилась", "покраснел", "покраснела",
            "побледнел", "побледнела", "вздрогнул", "вздрогнула", "замер", "замерла",
            "прищурился", "прищурилась", "поднял", "подняла", "опустил", "опустила",
            "повернулся", "повернулась", "приблизился", "приблизилась", "отвернулся",
            "отвернулась", "удивился", "удивилась", "обрадовался", "обрадовалась",
            "рассмеялся", "рассмеялась", "хмыкнул", "хмыкнула", "фыркнул", "фыркнула",
            "протянул", "протянула", "добавил", "добавила", "пробормотал", "пробормотала",
            "выдохнул", "выдохнула", "вдохнул", "вдохнула", "взглянул", "взглянула"
        )

        private val EN_WORDS = listOf(
            "you", "the", "i", "to", "and", "a", "it", "of", "that", "in", "is", "me", "what",
            "this", "know", "for", "no", "have", "my", "not", "do", "be", "your", "we", "are",
            "with", "he", "she", "they", "on", "but", "at", "from", "so", "just", "like", "can",
            "all", "was", "one", "why", "how", "yes", "oh", "if", "there", "here", "who", "want",
            "now", "right", "well", "okay", "ok", "hello", "hi", "hey", "good", "bye", "please",
            "thanks", "thank", "sorry", "love", "look", "looks", "smile", "smiled", "smiles",
            "nod", "nodded", "nodding", "laugh", "laughed", "chuckle", "chuckled", "sigh",
            "sighed", "whisper", "whispered", "mutter", "muttered", "shrug", "shrugged",
            "quietly", "softly", "slowly", "quickly", "suddenly", "carefully", "maybe", "really",
            "never", "always", "again", "still", "already", "because", "before", "after",
            "think", "feel", "tell", "say", "said", "ask", "asked", "answer", "answered", "come",
            "came", "go", "went", "take", "took", "give", "gave", "make", "made", "see", "saw",
            "hear", "heard", "wait", "stop", "help", "stay", "leave", "hold", "turn", "turned",
            "looked", "watched", "blush", "blushed", "frown", "frowned", "glance", "glanced",
            "gently", "slightly", "little", "never", "world", "time", "night", "day", "hand",
            "hands", "eyes", "head", "face", "heart", "voice", "friend", "people", "girl",
            "boy", "man", "woman", "okay", "sure", "fine", "great"
        )

        private val builtin: Map<String, Double> = buildMap {
            val n = RU_WORDS.size
            RU_WORDS.forEachIndexed { i, w -> put(w, 60.0 + 40.0 * (n - i) / n) }
            val m = EN_WORDS.size
            EN_WORDS.forEachIndexed { i, w ->
                val score = 60.0 + 40.0 * (m - i) / m
                if (score > (get(w) ?: 0.0)) put(w, score)
            }
        }

        private fun isWord(s: String): Boolean =
            s.all { Character.isLetter(it) || it == '\'' || it == '-' }
    }
}
