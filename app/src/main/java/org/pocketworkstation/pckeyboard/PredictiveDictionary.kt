package org.pocketworkstation.pckeyboard

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.ln

/**
 * Частотный словарь на бинарном файле в assets (слова + частоты, отсортированы по слову),
 * отдельные пользовательские слова (выученные + имена персонажей), биграммы, триграммы,
 * недавние слова, история буфера обмена, закреплённые плашки и настройки.
 */
class PredictiveDictionary(
    private val prefs: SharedPreferences,
    private val context: Context
) {

    private val learned = HashMap<String, Int>()
    private val bigrams = HashMap<String, HashMap<String, Int>>()
    private val trigrams = HashMap<String, HashMap<String, Int>>()
    private val recent = ArrayList<String>()

    private val suggestCache = object : LinkedHashMap<String, List<String>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>?): Boolean =
            size > 64
    }

    private val prefixCache = object : LinkedHashMap<String, List<Pair<String, Int>>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Pair<String, Int>>>?): Boolean =
            size > 64
    }

    /** Встроенный словарь одного языка: слова отсортированы, поиск по префиксу — бинарный. */
    private class BuiltinLang(val words: Array<String>, val freqs: IntArray) {
        val top: List<Pair<String, Int>> by lazy {
            val pq = PriorityQueue<Pair<String, Int>>(201, compareBy { it.second })
            for (i in words.indices) {
                val f = freqs[i]
                if (pq.size < 200) {
                    pq.add(words[i] to f)
                } else if (f > (pq.peek()?.second ?: 0)) {
                    pq.poll()
                    pq.add(words[i] to f)
                }
            }
            pq.toList().sortedByDescending { it.second }
        }

        fun lowerBound(prefix: String): Int {
            var lo = 0
            var hi = words.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (words[mid] < prefix) lo = mid + 1 else hi = mid
            }
            return lo
        }

        fun contains(w: String): Boolean {
            var lo = 0
            var hi = words.size - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val c = words[mid].compareTo(w)
                if (c == 0) return true
                if (c < 0) lo = mid + 1 else hi = mid - 1
            }
            return false
        }
    }

    private val ruBuiltin: BuiltinLang by lazy { loadBuiltin("ru") }
    private val enBuiltin: BuiltinLang by lazy { loadBuiltin("en") }

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == KEY_NAMES) {
            suggestCache.clear()
            prefixCache.clear()
        }
    }

    init {
        load()
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
    }

    private fun loadBuiltin(lang: String): BuiltinLang {
        try {
            val bytes = context.assets.open("dict_$lang.bin").use { it.readBytes() }
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            buf.position(4)
            val count = buf.int
            val words = Array(count) { "" }
            val freqs = IntArray(count)
            for (i in 0 until count) {
                val len = buf.get().toInt() and 0xFF
                val wb = ByteArray(len)
                buf.get(wb)
                words[i] = String(wb, Charsets.UTF_8)
                freqs[i] = buf.int
            }
            return BuiltinLang(words, freqs)
        } catch (_: Exception) {
            return BuiltinLang(emptyArray(), IntArray(0))
        }
    }

    private fun builtinFor(lang: String): BuiltinLang =
        if (lang == "ru") ruBuiltin else enBuiltin

    private fun freqScore(freq: Int): Double =
        100.0 + 900.0 * (ln(1.0 + freq.coerceAtLeast(0)) / LN_MAX)

    /** Топ слов с данным префиксом по частоте. Диапазонный поиск + кэш. */
    fun prefixTop(lang: String, prefix: String, limit: Int): List<Pair<String, Int>> {
        val p = prefix.lowercase()
        val key = "$lang|$p|$limit"
        prefixCache[key]?.let { return it }
        val b = builtinFor(lang)
        if (p.isEmpty()) {
            val res = b.top.take(limit)
            prefixCache[key] = res
            return res
        }
        val lo = b.lowerBound(p)
        if (lo >= b.words.size || !b.words[lo].startsWith(p)) {
            val empty = emptyList<Pair<String, Int>>()
            prefixCache[key] = empty
            return empty
        }
        val all = ArrayList<Pair<String, Int>>(1024)
        var i = lo
        while (i < b.words.size && b.words[i].startsWith(p)) {
            all.add(b.words[i] to b.freqs[i])
            i++
        }
        all.sortByDescending { it.second }
        val res = all.take(limit)
        prefixCache[key] = res
        return res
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
            prefs.getString(KEY_TRIGRAMS, null)?.let { raw ->
                val o = JSONObject(raw)
                for (key in o.keys()) {
                    val inner = o.optJSONObject(key) ?: continue
                    val m = HashMap<String, Int>()
                    for (next in inner.keys()) m[next] = inner.optInt(next)
                    trigrams[key] = m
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
            val t = JSONObject()
            for ((key, map) in trigrams) {
                val inner = JSONObject()
                for ((next, v) in map) inner.put(next, v)
                t.put(key, inner)
            }
            prefs.edit()
                .putString(KEY_DICT, d.toString())
                .putString(KEY_BIGRAMS, b.toString())
                .putString(KEY_TRIGRAMS, t.toString())
                .putString(KEY_RECENT, JSONArray(recent).toString())
                .apply()
        } catch (_: Exception) {
        }
        suggestCache.clear()
    }

    /** Запоминает пользовательское слово и его частоту. */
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

    /** Запоминает тройку «два предыдущих слова -> следующее слово». */
    fun learnTrigram(prev2Raw: String, prev1Raw: String, nextRaw: String) {
        val prev2 = prev2Raw.trim().lowercase()
        val prev1 = prev1Raw.trim().lowercase()
        val next = nextRaw.trim().lowercase()
        if (prev2.length < 1 || prev1.length < 1 || next.length < 2) return
        if (!isWord(prev2) || !isWord(prev1) || !isWord(next)) return
        val key = trigramKey(prev2, prev1)
        if (trigrams.size > MAX_TRIGRAM_KEYS && !trigrams.containsKey(key)) {
            trigrams.remove(trigrams.keys.first())
        }
        val map = trigrams.getOrPut(key) { HashMap() }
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
     * Подсказки над клавиатурой. До [limit] слов.
     * Приоритет: пользовательские имена и выученные слова -> контекст (биграммы/триграммы)
     * -> встроенный частотный словарь (только диапазон по префиксу).
     */
    @JvmOverloads
    fun suggest(
        prefix: String,
        prev1: String?,
        prev2: String?,
        lang: String,
        limit: Int = 5,
        fallbackToFrequent: Boolean = true
    ): List<String> {
        val lower = prefix.lowercase()
        val p1 = prev1?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val p2 = prev2?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val cacheKey = "s|$lang|$lower|${p1 ?: ""}|${p2 ?: ""}|$limit|$fallbackToFrequent"
        suggestCache[cacheKey]?.let { return it }

        val scores = LinkedHashMap<String, Double>()

        fun add(raw: String, score: Double) {
            val w = raw.trim().lowercase()
            if (w.length < 2) return
            if (!matchesLang(w, lang)) return
            if (lower.isNotEmpty() && !w.startsWith(lower)) return
            if (lower.isNotEmpty() && w == lower) return
            val old = scores[w]
            if (old == null || score > old) scores[w] = score
        }

        // Пользовательские имена персонажей — самый высокий приоритет.
        for (name in getNames()) add(name, 10000.0)
        // Выученные пользователем слова — отдельное хранилище, приоритет выше встроенных.
        for ((w, count) in learned) add(w, 5000.0 + count * 100.0)
        // Недавние слова.
        for ((idx, w) in recent.withIndex()) {
            if (idx >= MAX_RECENT) break
            add(w, 3000.0 - idx * 10.0)
        }

        if (lower.isNotEmpty()) {
            if (p1 != null && p2 != null) {
                val key = trigramKey(p2, p1)
                trigrams[key]?.forEach { (w, count) -> add(w, 4200.0 + count * 150.0) }
                priorTrigrams[key]?.forEachIndexed { idx, w -> add(w, 3800.0 - idx * 5.0) }
            }
            if (p1 != null) {
                bigrams[p1]?.forEach { (w, count) -> add(w, 3200.0 + count * 120.0) }
                priorBigrams[p1]?.forEachIndexed { idx, w -> add(w, 2800.0 - idx * 5.0) }
            }
            // Встроенный словарь: быстрый диапазонный поиск по префиксу, топ по частоте.
            for ((w, f) in prefixTop(lang, lower, 15)) add(w, freqScore(f))
        } else {
            if (p1 != null && p2 != null) {
                val key = trigramKey(p2, p1)
                trigrams[key]?.forEach { (w, count) -> add(w, 4200.0 + count * 150.0) }
                priorTrigrams[key]?.forEachIndexed { idx, w -> add(w, 3800.0 - idx * 5.0) }
            }
            if (p1 != null) {
                bigrams[p1]?.forEach { (w, count) -> add(w, 3200.0 + count * 120.0) }
                priorBigrams[p1]?.forEachIndexed { idx, w -> add(w, 2800.0 - idx * 5.0) }
            }
            // Частые слова языка.
            for ((w, f) in builtinFor(lang).top.take(40)) add(w, freqScore(f))
        }

        val sorted = scores.entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { adaptCase(it.key, prefix) }

        val result = sorted.ifEmpty { if (fallbackToFrequent) frequentWords(lang, limit) else emptyList() }
        suggestCache[cacheKey] = result
        return result
    }

    /** Частые слова языка (для пустой строки подсказок). */
    @JvmOverloads
    fun frequentWords(lang: String, limit: Int = 5): List<String> {
        val out = ArrayList<String>()
        fun put(w: String) {
            if (out.size >= limit) return
            if (!matchesLang(w.lowercase(), lang)) return
            if (w !in out) out.add(w)
        }
        for (name in getNames()) put(name.trim())
        for (w in learned.entries.sortedByDescending { it.value }) put(w.key)
        for (w in recent) put(w)
        for ((w, _) in builtinFor(lang).top) put(w)
        return out
    }

    /**
     * Автокоррекция слова (Damerau-Levenshtein).
     * Возвращает исправленное слово или null, если исправлять не нужно.
     * Не исправляет: слова с заглавной буквы, выученные слова, имена, слова короче 3 букв,
     * слова с цифрами и символами.
     */
    fun correct(word: String, lang: String): String? {
        if (word.length < 3 || word.length > 32) return null
        if (word[0].isUpperCase()) return null
        if (!word.all { Character.isLetter(it) }) return null
        val lower = word.lowercase()
        if (!matchesLang(lower, lang)) return null
        val b = builtinFor(lang)
        if (b.contains(lower)) return null
        if (learned.containsKey(lower)) return null
        if (getNames().any { it.trim().lowercase() == lower }) return null

        val maxDist = if (lower.length <= 5) 1 else 2
        var best: String? = null
        var bestDist = maxDist + 1
        var bestScore = -1.0

        fun consider(cand: String, base: Double) {
            if (!matchesLang(cand, lang)) return
            if (cand == lower) return
            if (abs(cand.length - lower.length) > maxDist) return
            val d = damerau(lower, cand)
            if (d > maxDist) return
            val score = base + (learned[cand] ?: 0) * 15.0
            if (d < bestDist || (d == bestDist && score > bestScore)) {
                best = cand
                bestDist = d
                bestScore = score
            }
        }

        // Кандидаты из встроенного словаря: диапазон по первой букве и близкой длине.
        val first = lower.substring(0, 1)
        var i = b.lowerBound(first)
        while (i < b.words.size && b.words[i].startsWith(first)) {
            val cand = b.words[i]
            if (abs(cand.length - lower.length) <= maxDist) consider(cand, freqScore(b.freqs[i]))
            i++
        }
        for ((cand, count) in learned) consider(cand, 5000.0 + count * 100.0)
        return best
    }

    private fun damerau(a: String, b: String): Int {
        val n = a.length
        val m = b.length
        if (n == 0) return m
        if (m == 0) return n
        var prev2 = IntArray(m + 1) { it }
        var prev1 = IntArray(m + 1)
        var cur = IntArray(m + 1)
        for (i in 1..n) {
            prev1[0] = i
            for (j in 1..m) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var v = minOf(
                    prev1[j] + 1,
                    cur[j - 1] + 1,
                    prev1[j - 1] + cost
                )
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    v = minOf(v, prev2[j - 2] + cost)
                }
                cur[j] = v
            }
            val tmp = prev2
            prev2 = prev1
            prev1 = cur
            cur = tmp
        }
        return prev1[m]
    }

    private fun adaptCase(word: String, prefix: String): String {
        if (prefix.isEmpty()) return word
        if (prefix.length >= 2 && prefix == prefix.uppercase()) return word.uppercase()
        return if (prefix[0].isUpperCase()) {
            word.replaceFirstChar { it.uppercaseChar() }
        } else word
    }

    /** Загружает оба встроенных словаря заранее, чтобы не тормозить при первом вводе. */
    fun prewarm() {
        try {
            ruBuiltin
            enBuiltin
        } catch (_: Exception) {
        }
    }

    /** Проверка, есть ли слово во встроенном словаре, выученных словах или именах. */
    @JvmOverloads
    fun isValidWord(raw: String, lang: String = "ru"): Boolean {
        val lower = raw.trim().lowercase()
        if (lower.isEmpty()) return false
        if (raw.all { !Character.isLetter(it) }) return false
        val l = if (lang == "ru") "ru" else "en"
        if (matchesLang(lower, l) && builtinFor(l).contains(lower)) return true
        if (matchesLang(lower, if (l == "ru") "en" else "ru") &&
            builtinFor(if (l == "ru") "en" else "ru").contains(lower)) return true
        if (learned.containsKey(lower)) return true
        if (getNames().any { it.trim().lowercase() == lower }) return true
        if (recent.any { it.lowercase() == lower }) return true
        return false
    }

    private fun matchesLang(word: String, lang: String): Boolean {
        if (word.isEmpty()) return false
        return if (lang == "ru") {
            val c = word[0].lowercaseChar()
            c in 'а'..'я' || c == 'ё'
        } else {
            val c = word[0].lowercaseChar()
            c in 'a'..'z'
        }
    }

    private fun trigramKey(prev2: String, prev1: String): String = "$prev2 $prev1"

    fun close() {
        prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
    }

    // ---------- Пользовательские имена персонажей ----------

    fun getNames(): List<String> {
        val raw = prefs.getString(KEY_NAMES, DEFAULT_NAMES) ?: DEFAULT_NAMES
        return raw.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }.take(8)
    }

    fun setNames(raw: String) {
        prefs.edit().putString(KEY_NAMES, raw).apply()
        suggestCache.clear()
        prefixCache.clear()
    }

    // ---------- История буфера обмена (последние 5 текстов) ----------

    fun getClipHistory(): List<String> {
        val out = ArrayList<String>()
        try {
            prefs.getString(KEY_CLIP_HISTORY, null)?.let { raw ->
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

    fun addClipHistory(raw: String) {
        val text = raw.trim()
        if (text.isEmpty()) return
        val trimmed = if (text.length > 5000) text.substring(0, 5000) else text
        val list = getClipHistory().toMutableList()
        if (list.firstOrNull() == trimmed) return
        list.remove(trimmed)
        list.add(0, trimmed)
        while (list.size > MAX_CLIP_HISTORY) list.removeAt(list.size - 1)
        prefs.edit().putString(KEY_CLIP_HISTORY, JSONArray(list).toString()).apply()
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

    // ---------- Настройки ----------

    var language: String
        get() = prefs.getString(KEY_LANG, "ru") ?: "ru"
        set(value) = prefs.edit().putString(KEY_LANG, value).apply()

    var autocorrect: Boolean
        get() = prefs.getBoolean(KEY_AUTOCORRECT, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTOCORRECT, value).apply()

    var keyHeightDp: Int
        get() = prefs.getInt(KEY_KEY_HEIGHT, 46).coerceIn(34, 72)
        set(value) = prefs.edit().putInt(KEY_KEY_HEIGHT, value.coerceIn(34, 72)).apply()

    var fontPercent: Int
        get() = prefs.getInt(KEY_FONT_PERCENT, 100).coerceIn(75, 150)
        set(value) = prefs.edit().putInt(KEY_FONT_PERCENT, value.coerceIn(75, 150)).apply()

    companion object {
        private const val KEY_DICT = "dict_words"
        private const val KEY_BIGRAMS = "dict_bigrams"
        private const val KEY_TRIGRAMS = "dict_trigrams"
        private const val KEY_RECENT = "dict_recent"
        private const val KEY_PINNED = "pinned_chips"
        private const val KEY_LANG = "language"
        private const val KEY_AUTOCORRECT = "autocorrect"
        private const val KEY_NAMES = "character_names"
        private const val KEY_CLIP_HISTORY = "clip_history"
        private const val KEY_KEY_HEIGHT = "key_height_dp"
        private const val KEY_FONT_PERCENT = "font_percent"

        const val DEFAULT_NAMES = "Санька, Олег, Димка, Сёма"

        private const val MAX_RECENT = 60
        private const val MAX_LEARNED = 600
        private const val MAX_BIGRAM_KEYS = 400
        private const val MAX_TRIGRAM_KEYS = 400
        private const val MAX_BIGRAM_NEXT = 8
        private const val MAX_PINNED = 30
        private const val MAX_CLIP_HISTORY = 5
        private val LN_MAX = ln(1.0 + 60_000_000.0)

        /** Частые пары слов для ролевых чатов: «предыдущее -> следующие». */
        private val ROLEPLAY_BIGRAMS = listOf(
            // Приветствия и вежливость.
            "привет как", "привет рад", "привет доброе", "здравствуй рад", "доброе утро",
            "добрый вечер", "доброй ночи", "спокойной ночи", "до встречи", "до завтра",
            "как дела", "как ты", "как жизнь", "как настроение", "как прошёл", "как прошла",
            "что делаешь", "что делал", "что делала", "что нового", "что случилось", "что произошло",
            "что такое", "что это", "что ты", "что же", "что за", "что дальше",
            "спасибо большое", "спасибо тебе", "спасибо за", "пожалуйста не", "извини меня",
            "прости меня", "прости пожалуйста", "прошу прощения", "не за что", "всё хорошо",
            "ничего страшного", "не переживай", "не волнуйся", "не бойся", "не грусти",
            // Местоимения и связки.
            "я не", "я тебя", "я тебе", "я тебя люблю", "я не знаю", "я не хочу", "я не могу",
            "я не понимаю", "я не уверен", "я не уверена", "я думаю", "я хочу", "я буду",
            "я приду", "я здесь", "я рядом", "я вернусь", "я готов", "я готова", "я рад",
            "я рада", "я скучаю", "я боюсь", "я устал", "я устала", "я обещаю", "я помню",
            "я забыл", "я забыла", "я знаю", "я вижу", "я слышу", "я чувствую", "я заметил",
            "я заметила", "я подумал", "я подумала", "я улыбнулся", "я улыбнулась", "я вздохнул",
            "я вздохнула", "я кивнул", "я кивнула", "я покачал", "я покачала", "я прищурился",
            "я прищурилась", "я нахмурился", "я нахмурилась", "я покраснел", "я покраснела",
            "я отвернулся", "я отвернулась", "я приблизился", "я приблизилась", "я протянул",
            "я протянула", "я прошептал", "я прошептала", "я улыбаюсь", "я смотрю", "я слушаю",
            "ты не", "ты меня", "ты мой", "ты моя", "ты что", "ты как", "ты где", "ты кто",
            "ты хочешь", "ты знаешь", "ты помнишь", "ты думаешь", "ты видишь", "ты слышишь",
            "ты уверен", "ты уверена", "ты готов", "ты готова", "ты в порядке", "ты в порядке?",
            "ты со мной", "ты рядом", "ты здесь", "ты забыл", "ты забыла", "ты пришёл", "ты пришла",
            "ты улыбнулся", "ты улыбнулась", "ты смеёшься", "ты плачешь", "ты злишься",
            "ты боишься", "ты хочешь есть", "ты хочешь спать", "ты меня любишь", "ты мне веришь",
            "ты мне нужен", "ты мне нужна", "мне не", "мне очень", "мне жаль", "мне страшно",
            "мне грустно", "мне холодно", "мне тепло", "мне хорошо", "мне плохо", "мне всё равно",
            "мне нужна", "мне нужен", "мне нравится", "мне кажется", "меня не", "меня это",
            "тебе не", "тебе нужно", "тебе помочь", "тебе идёт", "тебя не", "тебя там",
            "его не", "его глаза", "его рука", "его голос", "её не", "её глаза", "её рука",
            "её голос", "её улыбка", "мы не", "мы будем", "мы должны", "мы можем", "мы пойдём",
            "мы вместе", "нам нужно", "нам надо", "вы не", "они не", "они уже",
            // Действия и сцены.
            "что ты делаешь", "что происходит", "что случилось вопрос", "как ты себя",
            "как себя чувствуешь", "как это", "как жаль", "как интересно", "как странно",
            "как красиво", "как мило", "как ты думаешь", "как тебя зовут", "как его зовут",
            "как её зовут", "как давно", "как быстро", "как тихо", "как громко",
            "почему ты", "почему не", "почему это", "зачем ты", "где ты", "где это", "куда ты",
            "когда ты", "когда мы", "кто это", "кто ты", "кто там", "что там", "что здесь",
            "что теперь", "что дальше", "что делать", "что ответить", "что сказать",
            "не знаю", "не могу", "не хочу", "не буду", "не надо", "не стоит", "не нужно",
            "не понимаю", "не помню", "не заметил", "не заметила", "не слышал", "не слышала",
            "не видел", "не видела", "не виделись", "не ожидал", "не ожидала", "не успел", "не успела",
            "не бойся я", "не волнуйся я", "не переживай всё", "не уходи", "не бросай",
            "всё будет", "всё хорошо", "всё нормально", "всё равно", "всё понятно", "всё ясно",
            "всё готово", "всё кончено", "всё прошло", "всё в порядке", "всё изменилось",
            "да конечно", "да я", "да ты", "да это", "да всё", "нет я", "нет ты", "нет это",
            "нет не", "нет спасибо", "ну что", "ну ты", "ну да", "ну не", "ну ладно",
            "можно я", "можно мне", "можно тебя", "можно спросить", "давай я", "давай ты",
            "давай попробуем", "давай пойдём", "давай сходим", "давай останемся", "давай поговорим",
            "хочу тебя", "хочу спать", "хочу есть", "хочу знать", "хочу сказать", "хочу спросить",
            "хочу увидеть", "хочешь ты", "хочешь кофе", "хочешь чай", "хочешь пойти", "хочешь остаться",
            "может быть", "может ты", "может я", "может он", "может она", "может это",
            "будет хорошо", "будет весело", "будет трудно", "будет лучше", "будет интересно",
            "уже поздно", "уже время", "уже ушёл", "уже ушла", "уже пришёл", "уже пришла",
            "ещё раз", "ещё немного", "ещё чуть-чуть", "ещё не", "ещё рано", "ещё успеем",
            "очень мило", "очень красиво", "очень приятно", "очень страшно", "очень смешно",
            "очень хорошо", "очень плохо", "очень вкусно", "очень сильно", "очень нужно",
            "так мило", "так хорошо", "так тепло", "так холодно", "так страшно", "так смешно",
            "так нежно", "так близко", "так далеко", "так долго", "так быстро", "так тихо",
            "просто хотел", "просто хотела", "просто проверяю", "просто спросил", "просто спросила",
            "просто скажи", "просто посмотри", "просто устал", "просто устала", "просто не",
            "ты в порядке", "ты в порядке?", "в порядке", "порядке всё",
            // Ролевые действия (звёздочки и описания).
            "спустя некоторое", "некоторое время", "тем временем", "в это", "в это время",
            "вдруг он", "вдруг она", "вдруг ты", "вдруг я", "вдруг что-то", "вдруг послышался",
            "тихо сказал", "тихо сказала", "тихо спросил", "тихо спросила", "тихо прошептал",
            "тихо прошептала", "тихо вздохнул", "тихо вздохнула", "тихо засмеялся", "тихо засмеялась",
            "мягко улыбнулся", "мягко улыбнулась", "слегка улыбнулся", "слегка улыбнулась",
            "слегка кивнул", "слегка кивнула", "слегка наклонил", "слегка наклонила",
            "горячо прошептал", "горячо прошептала", "внимательно посмотрел", "внимательно посмотрела",
            "внимательно слушал", "внимательно слушала", "прищурил глаза", "прищурила глаза",
            "поднял бровь", "подняла бровь", "покачал головой", "покачала головой",
            "пожал плечами", "пожала плечами", "скрестил руки", "скрестила руки",
            "отвёл взгляд", "отвела взгляд", "закусил губу", "закусила губу",
            "покраснел до", "покраснела до", "до кончиков", "кончиков ушей", "кончиков пальцев",
            "сердце забилось", "сердце ёкнуло", "сердце сжалось", "голос дрогнул",
            "в глазах", "в глазах блеснули", "в глазах читалось", "на лице", "на лице появилась",
            "на лице промелькнула", "на губах", "на губах появилась", "по спине", "по спине пробежал",
            "по коже", "по коже пробежали", "мурашки по", "мурашки по коже",
            // Романтика и забота.
            "люблю тебя", "люблю тебя очень", "очень люблю", "я люблю", "тебя люблю",
            "ты мне", "ты мне нравишься", "мне нравится", "нравится когда", "нравится как",
            "скучаю по", "скучаю по тебе", "скучал по", "скучала по", "я скучал", "я скучала",
            "обнять тебя", "хочу обнять", "иди сюда", "подойди ко", "подойди ко мне",
            "возьми меня", "возьми за", "возьми за руку", "за руку", "рукe", "держать за",
            "не отпускай", "я рядом", "я с тобой", "с тобой", "будь со", "будь со мной",
            "останься со", "останься со мной", "побудь со", "побудь со мной", "побудь рядом",
            "ты моя", "ты мой", "моя любимая", "мой любимый", "моё солнце", "моя радость",
            "моя жизнь", "моя душа", "моё сердце", "всё для", "всё для тебя", "ради тебя",
            "береги себя", "заботься о", "заботься о себе", "будь осторожен", "будь осторожна",
            "будь внимателен", "будь внимательна", "будь рядом", "хорошего дня", "хорошего вечера",
            "хороших снов", "сладких снов", "приятного аппетита", "приятного вечера",
            "как ты спал", "как ты спала", "как спалось", "как прошёл день", "как прошла ночь",
            "как твоё", "как твоё настроение", "как твои", "как твои дела", "что ты ел",
            "что ты ела", "ты покушал", "ты поела", "ты голоден", "ты голодна", "ты устал",
            "ты устала", "отдохни немного", "иди поспи", "ложись спать", "пора спать",
            // Эмоции и реакции.
            "я так", "я так рад", "я так рада", "я так скучал", "я так скучала", "я так волновался",
            "я так волновалась", "я так испугался", "я так испугалась", "я так устал", "я так устала",
            "ты такой", "ты такая", "ты такой милый", "ты такая милая", "ты такой красивый",
            "ты такая красивая", "ты такой хороший", "ты такая хорошая", "ты такой смешной",
            "ты такой странный", "это так", "это так мило", "это так странно", "это так неожиданно",
            "это правда", "это неправда", "это ложь", "это секрет", "это важно", "это сложно",
            "это просто", "это здорово", "это ужасно", "это страшно", "это смешно", "это приятно",
            "мне так", "мне так жаль", "мне так страшно", "мне так стыдно", "мне так приятно",
            "мне так хорошо", "мне так плохо", "мне так грустно", "мне так одиноко",
            "ничего не", "ничего не понимаю", "ничего не помню", "ничего не вижу", "ничего не слышу",
            "ничего не чувствую", "ничего не хочу", "ничего не надо", "ничего не выйдет",
            "не волнуйся", "не переживай", "не плачь", "не грусти", "не злись", "не сердись",
            "не вини", "не вини себя", "не кори", "не бойся", "не бойся меня", "не бойся я",
            "прости я", "прости я не", "извини я", "извини я не", "извини что", "прости что",
            "прости за", "извини за", "я виноват", "я виновата", "моя вина", "я исправлю",
            "я всё исправлю", "так больше", "так больше не", "больше не буду", "я не хотел",
            "я не хотела", "я не специально", "случайно вышло",
            // Диалоговые связки.
            "подожди я", "подожди секунду", "подожди минутку", "минутку я", "секунду я",
            "знаешь что", "знаешь я", "понимаешь я", "понимаешь это", "видишь ли",
            "дело в", "дело в том", "в том", "в том что", "в том дело",
            "я имею", "я имею в", "в виду", "я имею в виду", "имеешь в виду", "имел в виду",
            "как сказать", "как бы", "как будто", "как будто он", "как будто она",
            "если ты", "если хочешь", "если хочешь остаться", "если не", "если не против",
            "если не хочешь", "если можно", "если честно", "честно говоря", "скажу честно",
            "по правде", "по правде говоря", "на самом", "на самом деле", "в самом деле",
            "в любом случае", "в любом", "в конце", "в конце концов", "в начале", "в итоге",
            "потому что", "потому что я", "потому что ты", "потому что это", "так что",
            "но я", "но ты", "но это", "но мы", "но она", "но он", "а я", "а ты", "а это",
            "а что", "а где", "а когда", "а почему", "и я", "и ты", "и это", "и мы", "и всё",
            "что ж", "что же", "что ли", "что ли ты", "вроде бы", "похоже на", "похоже это",
            "кажется я", "кажется это", "кажется ты", "наверное я", "наверное это", "наверное ты",
            "конечно я", "конечно ты", "конечно это", "разумеется я", "само собой",
            // Ночь, сон, дом.
            "иду спать", "пора идти", "мне пора", "уже поздно", "уже ночь", "до утра",
            "до завтра", "доброй ночи", "спокойной ночи", "сладких снов", "приятных снов",
            "утро доброе", "доброе утро", "с добрым", "с добрым утром", "как спалось",
            "выспался ли", "выспалась ли", "видел сон", "видела сон", "приснился сон",
            "мне приснился", "мне приснилась", "хороший сон", "плохой сон", "кошмар приснился",
            "не хочу", "не хочу спать", "не хочу уходить", "не хочу прощаться", "не хочу отпускать",
            "останься ещё", "побудь ещё", "ещё немного", "ещё пять", "ещё пять минут",
            "я провожу", "провожу тебя", "проводить тебя", "до дома", "до двери", "до машины",
            "заходи ко", "заходи ко мне", "приходи ко", "приходи ко мне", "приходи завтра",
            "приходи вечером", "увидимся завтра", "увидимся вечером", "увидимся позже",
            "созвонимся завтра", "напиши мне", "напиши когда", "позвони мне", "позвони когда",
            "сообщение напишу", "я напишу", "я напишу тебе", "я позвоню", "я позвоню тебе",
            // Английские ролевые пары.
            "i am", "i am not", "i am sorry", "i am here", "i am fine", "i am tired", "i am scared",
            "i am happy", "i am glad", "i don't", "i don't know", "i don't want", "i don't understand",
            "i can't", "i can't believe", "i can", "i can help", "i will", "i will be", "i will come",
            "i want", "i want to", "i want you", "i need", "i need you", "i need to", "i love",
            "i love you", "i miss", "i miss you", "i think", "i think so", "i feel", "i feel like",
            "i know", "i know you", "i see", "i see you", "i promise", "i remember", "i forgot",
            "i have", "i have to", "i was", "i was scared", "i was worried", "i'm sorry", "i'm fine",
            "i'm here", "i'm scared", "i'm tired", "i'm happy", "i'm glad", "i'm coming", "i'm okay",
            "you are", "you are so", "you are beautiful", "you are cute", "you are right",
            "you don't", "you don't know", "you don't have", "you can", "you can't", "you will",
            "you want", "you want to", "you need", "you need to", "you look", "you look beautiful",
            "you look tired", "you know", "you know what", "you said", "you told", "you promised",
            "are you", "are you okay", "are you sure", "are you scared", "are you ready",
            "are you coming", "are you awake", "are you hungry", "are you tired", "do you",
            "do you know", "do you want", "do you need", "do you remember", "do you love",
            "do you think", "did you", "did you sleep", "did you eat", "did you hear",
            "can i", "can i help", "can i ask", "can i stay", "can you", "can you help",
            "will you", "will you stay", "will you come", "what are", "what are you", "what are you doing",
            "what happened", "what is", "what is it", "what is wrong", "what do", "what do you",
            "what do you want", "what do you mean", "what was", "what was that", "where are",
            "where are you", "where is", "where were", "who is", "who are", "how are",
            "how are you", "how do", "how do you", "how do you feel", "how was", "how was your",
            "how is", "how is it", "why are", "why are you", "why did", "why did you", "why not",
            "wait for", "wait for me", "wait a", "wait a minute", "wait a second", "hold on",
            "come here", "come with", "come with me", "come back", "come closer", "get closer",
            "let me", "let me help", "let me see", "let me go", "let me stay", "let's go",
            "let's stay", "let's talk", "don't go", "don't leave", "don't worry", "don't cry",
            "don't be", "don't be afraid", "don't be scared", "it's okay", "it's fine", "it's not",
            "it's not your", "it's not your fault", "it's late", "it's cold", "it's dark", "it's over",
            "that's right", "that's sweet", "that's strange", "that's funny", "that's good",
            "thank you", "thank you for", "sorry for", "sorry i", "sorry i'm", "of course",
            "no problem", "no way", "no idea", "good night", "good morning", "good evening",
            "good to", "good to see", "nice to", "nice to meet", "see you", "see you soon",
            "see you tomorrow", "take care", "be careful", "be safe", "come on", "calm down",
            "you're right", "you're welcome", "you're so", "you're beautiful", "you're cute",
            "i love you too", "i miss you too", "me too", "so do i", "neither do i", "i guess",
            "i guess so", "i suppose", "i hope", "i hope so", "i wish", "i wish i", "i'm sorry",
            "please don't", "please stay", "please come", "please tell", "please wait",
            "softly whispered", "quietly said", "gently smiled", "slightly smiled", "blushed deeply",
            "heart skipped", "took a", "took a breath", "deep breath", "held my", "held my hand",
            "reached out", "pulled me", "pulled away", "leaned closer", "leaned in", "looked away",
            "looked at", "looked at me", "looked up", "looked down", "smiled softly", "smiled warmly",
            "eyes widened", "eyes narrowed", "voice trembled", "voice cracked", "let out",
            "let out a", "let out a sigh", "let out a breath", "after a", "after a moment",
            "after a while", "for a", "for a moment", "for a while", "in a", "in a low",
            "in a low voice", "at that", "at that moment", "*smiles* *", "*nods* *", "*sighs* *"
        )

        /** Частые тройки слов для ролевых чатов (контекст пары слов). */
        private val ROLEPLAY_TRIGRAMS = listOf(
            "как ты себя", "как у тебя", "как твои дела", "я не знаю", "я не хочу", "я не могу",
            "я не понимаю", "я тебя люблю", "я скучаю по", "что ты делаешь", "что ты будешь",
            "что ты хочешь", "что ты думаешь", "что ты сказал", "что ты видел", "что с тобой",
            "что случилось с", "ты в порядке", "ты в порядке?", "не бойся я", "не волнуйся всё",
            "не переживай я", "я рядом с", "я здесь я", "я хочу тебя", "я хочу сказать",
            "я хочу спросить", "я должен тебе", "я должен сказать", "я рад тебя", "я рада тебя",
            "рад тебя видеть", "рада тебя видеть", "что происходит тут", "что тут происходит",
            "доброе утро как", "доброй ночи сладких", "спокойной ночи сладких", "сладких снов тебе",
            "до встречи завтра", "до завтра я", "увидимся завтра вечером", "как прошёл твой",
            "как прошёл день", "как прошла ночь", "спустя некоторое время", "в это время",
            "тем временем в", "вдруг он услышал", "вдруг она услышала", "вдруг ты услышал",
            "тихо сказал он", "тихо сказала она", "мягко улыбнулся и", "мягко улыбнулась и",
            "слегка улыбнулся и", "слегка улыбнулась и", "покачал головой и", "покачала головой и",
            "пожал плечами и", "пожала плечами и", "поднял бровь и", "подняла бровь и",
            "сердце забилось быстрее", "сердце ёкнуло от", "голос дрогнул от",
            "я не хотел тебя", "я не хотела тебя", "я не хотел тебя обидеть", "я не хотела тебя обидеть",
            "я не знал что", "я не знала что", "я не знаю что", "я не знаю как", "я не знаю почему",
            "не знаю что", "не знаю как", "не знаю почему", "я всё исправлю я", "прости я не",
            "прости меня я", "извини меня я", "спасибо тебе за", "спасибо тебе большое",
            "пожалуйста не уходи", "пожалуйста останься со", "пожалуйста не бросай",
            "ты мне очень", "ты мне нравишься", "ты мне нужен", "ты мне нужна", "мне очень жаль",
            "мне очень страшно", "мне так жаль", "мне так страшно", "мне всё равно",
            "я так рад что", "я так рада что", "я так скучал по", "я так скучала по",
            "что ты хочешь делать", "что ты хочешь сказать", "что ты хочешь есть",
            "где ты был", "где ты была", "где ты сейчас", "куда ты идёшь", "куда ты собрался",
            "куда ты собралась", "почему ты не", "почему ты так", "почему ты плачешь",
            "почему ты злишься", "зачем ты это", "когда ты придёшь", "когда ты вернёшься",
            "кто это был", "кто это была", "что это было", "что это значит", "что теперь делать",
            "что нам делать", "что мне делать", "что мне сказать", "что я могу", "что я должен",
            "i don't want to", "i don't know what", "i don't know how", "i don't want you",
            "i want to say", "i want to ask", "i want to see", "i want to be", "i love you so",
            "i miss you so", "are you okay", "are you sure", "are you ready", "are you scared",
            "what are you doing", "what do you mean", "what do you want", "what happened to",
            "how are you feeling", "how do you feel", "see you tomorrow", "take care of",
            "take care of yourself", "please don't go", "please stay with", "don't be afraid",
            "it's okay i", "it's not your fault", "i'm sorry i", "i'm here for"
        )


        private val priorBigrams: Map<String, List<String>> = buildMap {
            for (pair in ROLEPLAY_BIGRAMS) {
                val parts = pair.split(" ")
                if (parts.size < 2) continue
                val prev = parts[0]
                val next = parts[1]
                if (next == "?" || next == "*") continue
                if (!isWord(prev) || !isWord(next)) continue
                if (prev.length < 1 || next.length < 2) continue
                val list = getOrPut(prev) { ArrayList() }.toMutableList()
                if (next !in list) list.add(next)
                put(prev, list)
            }
        }

        private val priorTrigrams: Map<String, List<String>> = buildMap {
            for (triple in ROLEPLAY_TRIGRAMS) {
                val parts = triple.split(" ")
                if (parts.size < 3) continue
                if (!isWord(parts[0]) || !isWord(parts[1]) || !isWord(parts[2])) continue
                val key = "${parts[0]} ${parts[1]}"
                val next = parts[2]
                if (next.length < 2) continue
                val list = getOrPut(key) { ArrayList() }.toMutableList()
                if (next !in list) list.add(next)
                put(key, list)
            }
        }

        private fun isWord(s: String): Boolean =
            s.all { Character.isLetter(it) || it == '\'' || it == '-' }
    }
}
