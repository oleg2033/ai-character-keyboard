package com.aicharacter.keyboard

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/**
 * Частотный словарь + выученные слова + биграммы + триграммы + недавние слова.
 * Всё хранится в SharedPreferences в виде JSON.
 */
class Dictionary(private val prefs: SharedPreferences) {

    private val learned = HashMap<String, Int>()
    private val bigrams = HashMap<String, HashMap<String, Int>>()
    private val trigrams = HashMap<String, HashMap<String, Int>>()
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
     * Подсказки над клавиатурой. Всегда возвращает до [limit] слов.
     * Учитывает встроенный словарь, выученные слова, недавние слова,
     * биграммы (одно предыдущее слово) и триграммы (пара предыдущих слов).
     *
     * @param prefix недописанное слово (может быть пустым).
     * @param prev1 слово перед текущим.
     * @param prev2 слово перед prev1.
     */
    fun suggest(
        prefix: String,
        prev1: String?,
        prev2: String?,
        lang: String,
        limit: Int = 5
    ): List<String> {
        val lower = prefix.lowercase()
        val p1 = prev1?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val p2 = prev2?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val scores = HashMap<String, Double>()

        fun add(w: String, score: Double) {
            if (w.length < 2 || w == lower) return
            if (!matchesLang(w, lang)) return
            if (lower.isNotEmpty() && !w.startsWith(lower)) return
            scores[w] = (scores[w] ?: 0.0) + score
        }

        if (lower.isNotEmpty()) {
            // Встроенный словарь.
            for ((w, base) in builtin) {
                if (w.startsWith(lower)) add(w, base)
            }
            // Выученные слова.
            for ((w, count) in learned) {
                if (w.startsWith(lower)) add(w, count * 14.0 + 20.0)
            }
            // Недавние слова.
            for ((idx, w) in recent.withIndex()) {
                if (idx >= MAX_RECENT) break
                add(w, 12.0 - idx * 0.1)
            }
            // Контекст: одно предыдущее слово.
            if (p1 != null) {
                bigrams[p1]?.forEach { (w, count) -> add(w, 24.0 + count * 22.0) }
                priorBigrams[p1]?.forEachIndexed { idx, w -> add(w, 20.0 - idx * 0.5) }
            }
            // Контекст: пара предыдущих слов (сильнее биграммы).
            if (p1 != null && p2 != null) {
                val key = trigramKey(p2, p1)
                trigrams[key]?.forEach { (w, count) -> add(w, 36.0 + count * 34.0) }
                priorTrigrams[key]?.forEachIndexed { idx, w -> add(w, 32.0 - idx * 0.5) }
            }
        } else {
            // Пустой префикс: предсказание следующего слова по контексту пары слов.
            if (p1 != null && p2 != null) {
                val key = trigramKey(p2, p1)
                trigrams[key]?.forEach { (w, count) -> add(w, 42.0 + count * 34.0) }
                priorTrigrams[key]?.forEachIndexed { idx, w -> add(w, 38.0 - idx * 0.8) }
            }
            if (p1 != null) {
                bigrams[p1]?.forEach { (w, count) -> add(w, 28.0 + count * 22.0) }
                priorBigrams[p1]?.forEachIndexed { idx, w -> add(w, 24.0 - idx * 0.8) }
            }
            // Недавние слова.
            for ((idx, w) in recent.withIndex()) {
                if (idx >= MAX_RECENT) break
                add(w, 14.0 - idx * 0.15)
            }
        }

        // Если подходящих слов нет или их мало — добиваем частыми словами языка.
        if (scores.size < limit) {
            for ((w, base) in builtin) {
                if (scores.size >= limit) break
                if (w == lower) continue
                if (!matchesLang(w, lang)) continue
                if (lower.isNotEmpty() && w.startsWith(lower) && !scores.containsKey(w)) {
                    // Уже проверено выше; сюда попадают только пустые совпадения.
                }
                if (lower.isEmpty() || scores.isEmpty()) {
                    add(w, base)
                }
            }
        }

        val sorted = scores.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, Double>> { it.value }
                    .thenBy { it.key.length }
            )
            .take(limit)
            .map { adaptCase(it.key, prefix) }

        if (sorted.isNotEmpty()) return sorted

        // Последний резерв: самые частые слова языка, чтобы строка не пустела.
        return frequentWords(lang, limit)
    }

    /** Частые слова языка (для пустой строки подсказок). */
    fun frequentWords(lang: String, limit: Int = 5): List<String> {
        val out = ArrayList<String>()
        for (w in learned.entries.sortedByDescending { it.value }) {
            if (out.size >= limit) break
            if (matchesLang(w.key, lang) && w.key !in out) out.add(w.key)
        }
        for (w in recent) {
            if (out.size >= limit) break
            if (matchesLang(w, lang) && w !in out) out.add(w)
        }
        for (w in builtin.keys) {
            if (out.size >= limit) break
            if (matchesLang(w, lang) && w !in out) out.add(w)
        }
        return out
    }

    /**
     * Автокоррекция слова (Damerau-Levenshtein).
     * Возвращает исправленное слово или null, если исправлять не нужно.
     * Не исправляет: слова с заглавной буквы, выученные слова, слова короче 3 букв,
     * слова с цифрами и символами.
     */
    fun correct(word: String, lang: String): String? {
        if (word.length < 3 || word.length > 32) return null
        if (word[0].isUpperCase()) return null
        if (!word.all { Character.isLetter(it) }) return null
        val lower = word.lowercase()
        if (!matchesLang(lower, lang)) return null
        // Слово уже известно (встроенное или выученное) — не трогаем.
        if (builtin.containsKey(lower)) return null
        if (learned.containsKey(lower)) return null

        val maxDist = if (lower.length <= 5) 1 else 2
        var best: String? = null
        var bestDist = maxDist + 1
        var bestScore = -1.0

        fun consider(cand: String, base: Double) {
            if (!matchesLang(cand, lang)) return
            if (abs(cand.length - lower.length) > maxDist) return
            if (cand == lower) return
            val d = damerau(lower, cand)
            if (d > maxDist) return
            val score = base + (learned[cand] ?: 0) * 15.0
            if (d < bestDist || (d == bestDist && score > bestScore)) {
                best = cand
                bestDist = d
                bestScore = score
            }
        }

        for ((cand, base) in builtin) consider(cand, base)
        for ((cand, count) in learned) consider(cand, 60.0 + count * 14.0)
        return best
    }

    private fun damerau(a: String, b: String): Int {
        val n = a.length
        val m = b.length
        if (n == 0) return m
        if (m == 0) return n
        val d = Array(n + 1) { IntArray(m + 1) }
        for (i in 0..n) d[i][0] = i
        for (j in 0..m) d[0][j] = j
        for (i in 1..n) {
            for (j in 1..m) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var v = minOf(
                    d[i - 1][j] + 1,      // удаление
                    d[i][j - 1] + 1,      // вставка
                    d[i - 1][j - 1] + cost // замена
                )
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    v = minOf(v, d[i - 2][j - 2] + cost) // перестановка
                }
                d[i][j] = v
            }
        }
        return d[n][m]
    }

    private fun adaptCase(word: String, prefix: String): String {
        if (prefix.isEmpty()) return word
        if (prefix.length >= 2 && prefix == prefix.uppercase()) return word.uppercase()
        return if (prefix[0].isUpperCase()) {
            word.replaceFirstChar { it.uppercaseChar() }
        } else word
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

    companion object {
        private const val KEY_DICT = "dict_words"
        private const val KEY_BIGRAMS = "dict_bigrams"
        private const val KEY_TRIGRAMS = "dict_trigrams"
        private const val KEY_RECENT = "dict_recent"
        private const val KEY_PINNED = "pinned_chips"
        private const val KEY_LANG = "language"
        private const val KEY_AUTOCORRECT = "autocorrect"

        private const val MAX_RECENT = 60
        private const val MAX_LEARNED = 600
        private const val MAX_BIGRAM_KEYS = 400
        private const val MAX_TRIGRAM_KEYS = 400
        private const val MAX_BIGRAM_NEXT = 8
        private const val MAX_PINNED = 30

        private val RU_WORDS = listOf(
            // Служебные слова и местоимения.
            "и", "в", "не", "на", "я", "что", "он", "с", "а", "то", "как", "она", "это", "по", "но",
            "они", "к", "у", "ты", "из", "мы", "за", "вы", "так", "же", "от", "этот", "который",
            "о", "один", "ещё", "бы", "все", "всё", "когда", "уже", "для", "вот", "кто", "да",
            "до", "сам", "свой", "наш", "ваш", "его", "её", "их", "себя", "меня", "тебя", "нас",
            "вас", "них", "мне", "тебе", "ему", "ей", "ими", "мной", "тобой", "кто-то", "что-то",
            "какой-то", "ничего", "никого", "нечего", "кто-нибудь", "что-нибудь", "где-то", "тут",
            "там", "здесь", "туда", "сюда", "откуда", "куда", "где", "почему", "зачем", "потому",
            "поэтому", "если", "чтобы", "или", "либо", "тоже", "также", "только", "лишь", "даже",
            "ведь", "вон", "вроде", "будто", "словно", "точно", "ровно", "почти", "около", "после",
            "перед", "между", "через", "сквозь", "вокруг", "возле", "рядом", "вместе", "без", "при",
            "про", "над", "под", "внутри", "снаружи", "среди", "вместо", "кроме", "ради", "благодаря",
            // Глаголы.
            "быть", "есть", "был", "была", "было", "были", "буду", "будешь", "будет", "будем",
            "будете", "будут", "мочь", "могу", "можешь", "может", "можем", "можете", "могут",
            "говорить", "говорю", "говоришь", "говорит", "говорим", "говорят", "сказать", "сказал",
            "сказала", "сказали", "скажу", "скажешь", "скажет", "знать", "знаю", "знаешь", "знает",
            "знаем", "знают", "стать", "стал", "стала", "стало", "стали", "хотеть", "хочу",
            "хочешь", "хочет", "хотим", "хотят", "идти", "иду", "идёшь", "идёт", "идём", "идут",
            "пойти", "пойду", "пойдёшь", "пойдёт", "пойдём", "прийти", "пришёл", "пришла", "пришли",
            "делать", "делаю", "делаешь", "делает", "делаем", "делают", "сделать", "сделал",
            "сделала", "сделали", "сделаю", "сделаешь", "думать", "думаю", "думаешь", "думает",
            "думают", "видеть", "вижу", "видишь", "видит", "видел", "видела", "видели", "смотреть",
            "смотрю", "смотришь", "смотрит", "смотрел", "смотрела", "посмотреть", "посмотрел",
            "посмотрела", "услышать", "слышать", "слышу", "слышишь", "слышит", "слышал", "слушать",
            "слушаю", "слушаешь", "слушает", "слушал", "чувствовать", "чувствую", "чувствуешь",
            "чувствует", "чувствовал", "любить", "люблю", "любишь", "любит", "любил", "любила",
            "нравиться", "нравится", "нравлюсь", "хотеться", "хочется", "дать", "дал", "дала",
            "дали", "дай", "дайте", "взять", "взял", "взяла", "взяли", "брать", "беру", "берёшь",
            "понимать", "понимаю", "понимаешь", "понимает", "понять", "понял", "поняла", "поняли",
            "помнить", "помню", "помнишь", "помнит", "помнил", "забыть", "забыл", "забыла",
            "забыли", "ждать", "жду", "ждёшь", "ждёт", "ждём", "ждут", "подождать", "подожди",
            "подождите", "жить", "живу", "живёшь", "живёт", "живём", "живут", "жил", "жила",
            "спать", "сплю", "спишь", "спит", "спал", "спала", "есть", "ем", "ешь", "ест", "едим",
            "едят", "пить", "пью", "пьёшь", "пьёт", "пил", "пила", "работать", "работаю",
            "работаешь", "работает", "работал", "играть", "играю", "играешь", "играет", "играл",
            "читать", "читаю", "читаешь", "читает", "читал", "писать", "пишу", "пишешь", "пишет",
            "писал", "писала", "письмо", "позвонить", "позвонил", "позвонила", "ответить",
            "ответил", "ответила", "спросить", "спросил", "спросила", "попросить", "попросил",
            "попросила", "помочь", "помогу", "поможешь", "поможет", "помог", "помогла", "просить",
            "прошу", "просишь", "просит", "извинить", "извини", "извините", "простить", "прости",
            "простите", "благодарить", "благодарю", "спасибо", "пожалуйста", "пожаловать",
            "добро", "рад", "рада", "рады", "радость", "любимый", "любимая", "родной", "родная",
            "улыбаться", "улыбаюсь", "улыбаешься", "улыбается", "улыбнулся", "улыбнулась",
            "смеяться", "смеюсь", "смеёшься", "смеётся", "засмеялся", "засмеялась", "рассмеялся",
            "рассмеялась", "плакать", "плачу", "плачешь", "плачет", "плакал", "плакала", "вздохнуть",
            "вздохнул", "вздохнула", "выдохнуть", "выдохнул", "выдохнула", "вдохнуть", "вдохнул",
            "кивнуть", "кивнул", "кивнула", "покачать", "покачал", "покачала", "пожать", "пожал",
            "пожала", "плечами", "усмехнуться", "усмехнулся", "усмехнулась", "хмыкнуть", "хмыкнул",
            "хмыкнула", "фыркнуть", "фыркнул", "фыркнула", "нахмуриться", "нахмурился", "нахмурилась",
            "покраснеть", "покраснел", "покраснела", "побледнеть", "побледнел", "побледнела",
            "вздрогнуть", "вздрогнул", "вздрогнула", "замереть", "замер", "замерла", "прищуриться",
            "прищурился", "прищурилась", "поднять", "поднял", "подняла", "опустить", "опустил",
            "опустила", "повернуться", "повернулся", "повернулась", "приблизиться", "приблизился",
            "приблизилась", "отвернуться", "отвернулся", "отвернулась", "удивиться", "удивился",
            "удивилась", "обрадоваться", "обрадовался", "обрадовалась", "протянуть", "протянул",
            "протянула", "добавить", "добавил", "добавила", "пробормотать", "пробормотал",
            "пробормотала", "прошептать", "прошептал", "прошептала", "произнести", "произнёс",
            "произнесла", "взглянуть", "взглянул", "взглянула", "заметить", "заметил", "заметила",
            "успеть", "успел", "успела", "успели", "устать", "устал", "устала", "устали", "бояться",
            "боюсь", "боишься", "боится", "боялся", "боялась", "волноваться", "волнуюсь",
            "волнуешься", "волнуется", "надеяться", "надеюсь", "надеешься", "надеется", "верить",
            "верю", "веришь", "верит", "доверять", "доверяю", "доверяешь", "доверяет", "помнить",
            "скучать", "скучаю", "скучаешь", "скучает", "скучал", "скучала", "обнять", "обнял",
            "обняла", "обнимаю", "обнимаешь", "целовать", "целую", "целуешь", "целовал", "держать",
            "держу", "держишь", "держит", "держал", "отпустить", "отпустил", "отпустила", "остаться",
            "остался", "осталась", "остались", "вернуться", "вернулся", "вернулась", "вернулись",
            "найти", "нашёл", "нашла", "нашли", "искать", "ищу", "ищешь", "ищет", "искал", "терять",
            "теряю", "теряешь", "потерять", "потерял", "потеряла", "закрыть", "закрыл", "закрыла",
            "открыть", "открыл", "открыла", "включить", "включил", "включила", "выключить", "выключил",
            // Прилагательные и наречия.
            "хороший", "хорошая", "хорошее", "хорошие", "хорошо", "плохой", "плохая", "плохо",
            "большой", "большая", "большое", "большие", "маленький", "маленькая", "маленькое",
            "новый", "новая", "новое", "новые", "старый", "старая", "старое", "старые", "молодой",
            "молодая", "красивый", "красивая", "красивое", "красивые", "милый", "милая", "милое",
            "добрый", "добрая", "доброе", "злой", "злая", "злое", "странный", "странная", "странно",
            "сильный", "сильная", "слабый", "слабая", "быстрый", "быстрая", "быстро", "медленный",
            "медленно", "тихий", "тихая", "тихо", "громкий", "громко", "спокойный", "спокойно",
            "страшный", "страшно", "смешной", "смешно", "грустный", "грустно", "весёлый", "весело",
            "радостный", "радостно", "счастливый", "счастлив", "счастлива", "удивлённый", "удивлён",
            "усталый", "устал", "голодный", "голоден", "холодный", "холодно", "тёплый", "тепло",
            "горячий", "горячо", "важный", "важно", "простой", "просто", "сложный", "сложно",
            "лёгкий", "легко", "трудный", "трудно", "другой", "другая", "другое", "другие", "такой",
            "такая", "такое", "такие", "какой", "какая", "какое", "какие", "самый", "самая", "самое",
            "очень", "слишком", "совсем", "вполне", "довольно", "немного", "чуть-чуть", "сильно",
            "слегка", "осторожно", "внимательно", "внимание", "медленно", "быстро", "снова", "опять",
            "вдруг", "сразу", "наконец", "наконец-то", "постоянно", "обычно", "редко", "часто",
            "всегда", "никогда", "иногда", "теперь", "сейчас", "потом", "сначала", "затем", "рано",
            "поздно", "утром", "днём", "вечером", "ночью", "вчера", "сегодня", "завтра", "давно",
            "недавно", "долго", "недолго", "близко", "далеко", "высоко", "низко", "вверх", "вниз",
            "вперёд", "назад", "налево", "направо", "прямо", "вместе", "отдельно", "одиноко",
            // Существительные: люди, чувства, быт, природа, ролевые сцены.
            "человек", "люди", "мужчина", "женщина", "девушка", "парень", "ребёнок", "дети", "мать",
            "отец", "мама", "папа", "брат", "сестра", "сын", "дочь", "друг", "друзья", "подруга",
            "знакомый", "знакомая", "незнакомец", "незнакомка", "гость", "гостья", "хозяин", "хозяйка",
            "сосед", "соседка", "коллега", "начальник", "доктор", "врач", "учитель", "ученик", "студент",
            "солдат", "капитан", "принц", "принцесса", "король", "королева", "рыцарь", "ведьма", "маг",
            "демон", "ангел", "вампир", "оборотень", "эльф", "вампирша", "охотник", "наёмник", "вор",
            "герой", "злодей", "спаситель", "слуга", "служанка", "господин", "госпожа", "леди", "сэр",
            "мистер", "мисс", "шеф", "босс", "напарник", "напарница", "командир", "лидер", "враг",
            "соперник", "соперница", "любимый", "любимая", "пара", "семья", "родители", "родные",
            "жизнь", "смерть", "судьба", "время", "минута", "секунда", "час", "день", "ночь", "утро",
            "вечер", "полдень", "полночь", "рассвет", "закат", "неделя", "месяц", "год", "век", "мгновение",
            "мир", "земля", "небо", "солнце", "луна", "звезда", "звёзды", "облако", "облака", "дождь",
            "снег", "гроза", "молния", "гром", "ветер", "буря", "туман", "иней", "лёд", "огонь", "пламя",
            "вода", "река", "озеро", "море", "океан", "волна", "берег", "пляж", "лес", "дерево", "деревья",
            "листья", "трава", "цветы", "цветок", "роза", "гора", "горы", "холм", "поле", "дорога", "путь",
            "тропинка", "улица", "площадь", "город", "деревня", "страна", "граница", "стена", "забор",
            "дом", "квартира", "комната", "спальня", "кухня", "гостиная", "ванная", "прихожая", "балкон",
            "подъезд", "лифт", "лестница", "крыша", "подвал", "чердак", "дверь", "окно", "стол", "стул",
            "кресло", "диван", "кровать", "шкаф", "полка", "зеркало", "ковёр", "лампа", "свет", "тьма",
            "тень", "тени", "сумка", "рюкзак", "чемодан", "ключ", "ключи", "телефон", "книга", "тетрадь",
            "лист", "бумага", "ручка", "карандаш", "письмо", "записка", "карта", "фото", "картина",
            "музыка", "песня", "мелодия", "голос", "звук", "шум", "тишина", "эхо", "смех", "улыбка",
            "слёзы", "боль", "страх", "тревога", "паника", "злость", "гнев", "ярость", "обида", "грусть",
            "печаль", "тоска", "скука", "надежда", "вера", "мечта", "любовь", "нежность", "забота", "ласка",
            "дружба", "верность", "предательство", "ложь", "правда", "тайна", "секрет", "выбор", "решение",
            "шанс", "удача", "провал", "ошибка", "вина", "стыд", "гордость", "слава", "честь", "сила",
            "слабость", "смелость", "храбрость", "терпение", "внимание", "память", "мысль", "мысли",
            "идея", "слово", "слова", "фраза", "разговор", "беседа", "спор", "ссора", "вопрос", "ответ",
            "история", "рассказ", "сказка", "сон", "кошмар", "явь", "реальность", "жизнь", "тело", "рука",
            "руки", "ладонь", "палец", "пальцы", "плечо", "плечи", "спина", "грудь", "шея", "голова",
            "волосы", "лицо", "глаза", "взгляд", "губы", "улыбка", "кожа", "сердце", "душа", "кровь",
            "слёзы", "голос", "дыхание", "шаг", "шаги", "вздох", "смех", "шёпот", "крик", "тишина",
            "работа", "дело", "задача", "цель", "план", "встреча", "свидание", "праздник", "вечеринка",
            "пикник", "прогулка", "поездка", "путешествие", "приключение", "опасность", "беда", "проблема",
            "помощь", "поддержка", "совет", "просьба", "приказ", "правило", "закон", "наказание", "награда",
            "подарок", "сюрприз", "цветы", "конфеты", "вино", "чай", "кофе", "еда", "ужин", "обед", "завтрак",
            "хлеб", "вода", "кровь", "деньги", "золото", "машина", "поезд", "самолёт", "корабль", "лодка",
            "конь", "лошадь", "собака", "кошка", "кот", "птица", "волк", "лиса", "медведь", "дракон",
            "монстр", "призрак", "чудовище", "существо", "тварь", "сумерки", "полночь", "рассвет"
        )

        private val EN_WORDS = listOf(
            "you", "the", "i", "to", "and", "a", "it", "of", "that", "in", "is", "me", "what", "this",
            "know", "for", "no", "have", "my", "not", "do", "be", "your", "we", "are", "with", "he",
            "she", "they", "on", "but", "at", "from", "so", "just", "like", "can", "all", "was", "one",
            "why", "how", "yes", "oh", "if", "there", "here", "who", "want", "now", "right", "well",
            "okay", "ok", "hello", "hi", "hey", "good", "bye", "please", "thanks", "thank", "sorry",
            "love", "look", "looks", "looked", "smile", "smiled", "smiles", "nod", "nodded", "nodding",
            "laugh", "laughed", "chuckle", "chuckled", "sigh", "sighed", "whisper", "whispered",
            "mutter", "muttered", "shrug", "shrugged", "quietly", "softly", "slowly", "quickly",
            "suddenly", "carefully", "maybe", "really", "never", "always", "again", "still", "already",
            "because", "before", "after", "think", "feel", "tell", "say", "said", "ask", "asked",
            "answer", "answered", "come", "came", "go", "went", "take", "took", "give", "gave", "make",
            "made", "see", "saw", "hear", "heard", "wait", "stop", "help", "stay", "leave", "hold",
            "turn", "turned", "watched", "blush", "blushed", "frown", "frowned", "glance", "glanced",
            "gently", "slightly", "little", "world", "time", "night", "day", "hand", "hands", "eyes",
            "head", "face", "heart", "voice", "friend", "people", "girl", "boy", "man", "woman", "sure",
            "fine", "great", "hate", "miss", "missed", "need", "needed", "wish", "hope", "hoped", "dream",
            "remember", "forget", "forgot", "understand", "understood", "believe", "trust", "care",
            "scared", "afraid", "worried", "nervous", "happy", "sad", "angry", "upset", "tired", "lonely",
            "beautiful", "pretty", "cute", "sweet", "kind", "gentle", "warm", "cold", "hot", "dark",
            "light", "bright", "quiet", "loud", "soft", "hard", "easy", "difficult", "safe", "dangerous",
            "close", "far", "near", "far", "away", "back", "inside", "outside", "home", "room", "house",
            "door", "window", "bed", "chair", "table", "floor", "wall", "sky", "sun", "moon", "stars",
            "rain", "snow", "wind", "fire", "water", "forest", "sea", "ocean", "river", "mountain", "road",
            "city", "town", "street", "morning", "evening", "afternoon", "midnight", "sunset", "sunrise",
            "today", "tomorrow", "yesterday", "soon", "later", "early", "late", "long", "short", "big",
            "small", "old", "young", "new", "happy", "smiling", "grin", "grinned", "stare", "stared",
            "glare", "glared", "sighs", "laughs", "smiles", "nods", "shakes", "shook", "breath", "breathe",
            "breathed", "shake", "shaking", "tremble", "trembled", "freeze", "froze", "frozen", "touch",
            "touched", "hug", "hugged", "kiss", "kissed", "pull", "pulled", "push", "pushed", "walk",
            "walked", "run", "ran", "sit", "sat", "stand", "stood", "sleep", "slept", "wake", "woke",
            "open", "opened", "close", "closed", "read", "wrote", "write", "sing", "sang", "dance",
            "danced", "work", "worked", "play", "played", "laughing", "crying", "cry", "cried", "tears",
            "blood", "pain", "fear", "anger", "joy", "hope", "dream", "wish", "secret", "truth", "lie",
            "promise", "trust", "faith", "loyal", "betray", "betrayed", "danger", "trouble", "problem",
            "help", "support", "advice", "please", "thank", "welcome", "goodbye", "goodnight", "morning",
            "darling", "sweetheart", "honey", "babe", "love", "beloved", "stranger", "guest", "owner",
            "master", "mistress", "prince", "princess", "king", "queen", "knight", "witch", "wizard",
            "mage", "demon", "angel", "vampire", "werewolf", "elf", "hunter", "thief", "hero", "villain",
            "soldier", "captain", "doctor", "teacher", "student", "mother", "father", "mom", "dad",
            "brother", "sister", "son", "daughter", "family", "parents", "partner", "friend", "buddy",
            "lover", "enemy", "rival", "servant", "lady", "lord", "sir", "madam", "mister", "miss",
            "boss", "chief", "strange", "weird", "funny", "crazy", "amazing", "wonderful", "perfect",
            "terrible", "awful", "stupid", "smart", "clever", "brave", "strong", "weak", "careful",
            "reckless", "honest", "silent", "calm", "peaceful", "storm", "thunder", "lightning", "shadow",
            "shadows", "darkness", "silence", "noise", "music", "song", "melody", "letter", "message",
            "phone", "book", "paper", "pen", "photo", "picture", "gift", "present", "surprise", "party",
            "wedding", "date", "meeting", "trip", "journey", "adventure", "story", "secret", "question",
            "answer", "reason", "chance", "luck", "mistake", "fault", "guilt", "shame", "pride", "glory",
            "honor", "courage", "patience", "memory", "thought", "mind", "soul", "body", "arm", "arms",
            "finger", "fingers", "shoulder", "back", "chest", "neck", "hair", "lips", "skin", "cheek",
            "cheeks", "forehead", "eyebrow", "eyebrows", "teeth", "tongue", "breath", "pulse", "scar",
            "wound", "bruise", "tear", "drop", "drops", "flame", "spark", "warmth", "coldness", "scent",
            "perfume", "smell", "taste", "sigh", "gasp", "gasped", "moan", "groan", "murmur", "murmured",
            "whispering", "shouting", "yell", "yelled", "scream", "screamed", "call", "called", "shout",
            "matter", "happen", "happened", "change", "changed", "start", "started", "finish", "finished",
            "begin", "began", "keep", "kept", "let", "put", "set", "move", "moved", "use", "used", "try",
            "tried", "find", "found", "lose", "lost", "win", "won", "lose", "fight", "fought", "save",
            "saved", "protect", "protected", "kill", "killed", "die", "died", "live", "lived", "life",
            "death", "fate", "destiny", "luck", "angel", "devil"
        )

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

        private val builtin: LinkedHashMap<String, Double> = LinkedHashMap<String, Double>().apply {
            val n = RU_WORDS.size
            RU_WORDS.forEachIndexed { i, w -> put(w, 60.0 + 40.0 * (n - i) / n) }
            val m = EN_WORDS.size
            EN_WORDS.forEachIndexed { i, w ->
                val score = 60.0 + 40.0 * (m - i) / m
                if (score > (get(w) ?: 0.0)) put(w, score)
            }
        }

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
