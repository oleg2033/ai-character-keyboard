package com.aicharacter.keyboard

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class KeyboardService : InputMethodService() {

    private lateinit var dict: Dictionary

    private var keyboardContainer: LinearLayout? = null
    private var quickRow: LinearLayout? = null
    private var pinnedRow: LinearLayout? = null
    private var actionRow: LinearLayout? = null
    private var suggestRow: LinearLayout? = null
    private var suggestScroll: HorizontalScrollView? = null

    private val letterKeys = ArrayList<LetterKey>()
    private var shiftKey: FrameLayout? = null
    private var shiftLabel: TextView? = null
    private var shiftState = SHIFT_NONE

    private var lang: String = "ru"
    private var vibrator: Vibrator? = null

    private var keyHeightDp = 46
    private var fontScale = 1f
    private var pendingUndo: PendingUndo? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { onClipboardChanged() }

    private data class LetterKey(
        val view: View,
        val label: TextView,
        val lower: String,
        val alt: String?
    )

    private data class Ctx(
        val before: String,
        val word: String,
        val prev1: String?,
        val prev2: String?
    )

    private data class PendingUndo(val original: String, val fixed: String)

    private val quickInserts = listOf(
        "*", "(", ")", "((OOC: ))", "• • •", "«спустя некоторое время»", "—"
    )

    /** Шаблоны действий для ролевых сцен: вставка в один тап. */
    private val actionTemplates = listOf(
        "*улыбнулся*", "*вздохнул*", "*покраснел*", "*кивнул*", "*засмеялся*",
        "*нахмурился*", "*усмехнулся*", "*пожал плечами*", "*обнял*", "*отвернулся*"
    )

    /** Верхний ряд: цифры 1–0, по долгому нажатию — символы. */
    private val digitRow = listOf(
        "1" to "!", "2" to "@", "3" to "#", "4" to "$", "5" to "%",
        "6" to "^", "7" to "&", "8" to "*", "9" to "(", "0" to ")"
    )

    private val ruRows = listOf(
        listOf(
            "й" to "%", "ц" to "\\", "у" to "|", "к" to "=", "е" to "[", "н" to "]",
            "г" to "{", "ш" to "}", "щ" to "€", "з" to "/", "х" to ":", "ъ" to "?"
        ),
        listOf(
            "ф" to "@", "ы" to "#", "в" to "₽", "а" to "-", "п" to "&", "р" to "~",
            "о" to "+", "л" to "!", "д" to "?", "ж" to "*", "э" to ";"
        ),
        listOf(
            "я" to "!", "ч" to "\"", "с" to ":", "м" to ";", "и" to ",", "т" to ".",
            "ь" to "/", "б" to "(", "ю" to ")"
        )
    )

    private val enRows = listOf(
        listOf(
            "q" to "@", "w" to "#", "e" to "$", "r" to "%", "t" to "&", "y" to "*",
            "u" to "(", "i" to ")", "o" to "-", "p" to "+"
        ),
        listOf(
            "a" to "~", "s" to "!", "d" to "?", "f" to "/", "g" to ":", "h" to ";",
            "j" to "\"", "k" to "'", "l" to "\\"
        ),
        listOf(
            "z" to "[", "x" to "]", "c" to "{", "v" to "}", "b" to "<", "n" to ">",
            "m" to "|"
        )
    )

    override fun onCreate() {
        super.onCreate()
        dict = Dictionary(getSharedPreferences(PREFS_NAME, MODE_PRIVATE), applicationContext)
        lang = dict.language
        loadSizingPrefs()
        vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        try {
            (getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                ?.addPrimaryClipChangedListener(clipListener)
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        try {
            (getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                ?.removePrimaryClipChangedListener(clipListener)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    private fun loadSizingPrefs() {
        keyHeightDp = dict.keyHeightDp
        fontScale = dict.fontPercent / 100f
    }

    override fun onCreateInputView(): View {
        val root = LayoutInflater.from(this).inflate(R.layout.input_view, null)
        keyboardContainer = root.findViewById(R.id.keyboardContainer)
        quickRow = root.findViewById(R.id.quickRow)
        pinnedRow = root.findViewById(R.id.pinnedRow)
        actionRow = root.findViewById(R.id.actionRow)
        suggestRow = root.findViewById(R.id.suggestRow)
        suggestScroll = root.findViewById(R.id.suggestScroll)

        // Строка подсказок всегда видима.
        suggestScroll?.visibility = View.VISIBLE
        buildActionRow()
        buildQuickRow()
        syncClipboard()
        buildKeyboard()
        updateSuggestions()
        return root
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        pendingUndo = null
        loadSizingPrefs()
        shiftState = SHIFT_NONE
        buildKeyboard()
        buildQuickRow()
        syncClipboard()
        updateSuggestions()
    }

    override fun onStartInput(info: EditorInfo?, restarting: Boolean) {
        super.onStartInput(info, restarting)
        pendingUndo = null
        shiftState = SHIFT_NONE
        updateShiftLabels()
        updateSuggestions()
    }

    /** Курсор сдвинулся или текст изменился — обновляем подсказки. */
    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        updateSuggestions()
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /** Короткий виброотклик. Амплитуда 0–255. */
    private fun vibrate(durationMs: Long, amplitude: Int) {
        val v = vibrator ?: return
        try {
            if (!v.hasVibrator()) return
            @Suppress("DEPRECATION")
            v.vibrate(VibrationEffect.createOneShot(durationMs, amplitude.coerceIn(1, 255)))
        } catch (_: Exception) {
        }
    }

    // ---------- Клавиатура ----------

    private fun newRow(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        clipChildren = false
        clipToPadding = false
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun buildKeyboard() {
        val container = keyboardContainer ?: return
        container.removeAllViews()
        container.clipChildren = false
        container.clipToPadding = false
        letterKeys.clear()
        shiftKey = null
        shiftLabel = null

        val rows = if (lang == "ru") ruRows else enRows

        // Ряд 1: цифры 1–0 + Backspace.
        val digits = newRow()
        for ((main, alt) in digitRow) {
            digits.addView(makeKey(
                main = main, alt = alt, weight = 1f,
                bgRes = R.drawable.bg_key, mainSizeSp = 20f, bold = false,
                onClick = { onDigit(main) },
                onLongClick = { onAlt(alt) }
            ))
        }
        digits.addView(makeKey(
            main = "⌫", alt = null, weight = 1f,
            bgRes = R.drawable.bg_key_special, mainSizeSp = 20f, bold = true,
            onClick = { onBackspace() },
            onLongClick = { onBackspaceLong() }
        ))
        container.addView(digits)

        // Ряд 2: QWERTY / ЙЦУКЕН, первая буквенная строка.
        val row1 = newRow()
        for ((main, alt) in rows[0]) {
            val key = makeLetterKey(main, alt)
            letterKeys.add(key)
            row1.addView(key.view)
        }
        container.addView(row1)

        // Ряд 3: переключатель языка (слева, фиолетовый) + вторая строка букв + Enter.
        val row2 = newRow()
        row2.addView(makeKey(
            main = if (lang == "ru") "РУ" else "EN", alt = null, weight = 1f,
            bgRes = R.drawable.bg_key_accent, mainSizeSp = 15f, bold = true,
            textColor = 0xFFFFFFFF.toInt(),
            onClick = { onSwitchLanguage() }
        ))
        for ((main, alt) in rows[1]) {
            val key = makeLetterKey(main, alt)
            letterKeys.add(key)
            row2.addView(key.view)
        }
        row2.addView(makeKey(
            main = "⏎", alt = null, weight = 1f,
            bgRes = R.drawable.bg_key_special, mainSizeSp = 20f, bold = true,
            textColor = 0xFFFFFFFF.toInt(),
            onClick = { onEnter() },
            onLongClick = { onEnterLong() }
        ))
        container.addView(row2)

        // Ряд 4: Shift/Caps + третья строка букв + запятая и точка.
        val row3 = newRow()
        val shiftView = makeKey(
            main = "⇧", alt = null, weight = 1f,
            bgRes = R.drawable.bg_key_special, mainSizeSp = 21f, bold = true,
            onClick = { onShift() }
        )
        shiftKey = shiftView
        shiftLabel = shiftView.getChildAt(0) as TextView
        row3.addView(shiftView)
        for ((main, alt) in rows[2]) {
            val key = makeLetterKey(main, alt)
            letterKeys.add(key)
            row3.addView(key.view)
        }
        row3.addView(makeKey(
            main = ",", alt = "?", weight = 1f,
            bgRes = R.drawable.bg_key_special, mainSizeSp = 20f, bold = true,
            onClick = { onPunctuation(",") },
            onLongClick = { onAlt("?") }
        ))
        row3.addView(makeKey(
            main = ".", alt = "!", weight = 1f,
            bgRes = R.drawable.bg_key_special, mainSizeSp = 20f, bold = true,
            onClick = { onPunctuation(".") },
            onLongClick = { onAlt("!") }
        ))
        container.addView(row3)

        // Ряд 5: курсор влево, высокий пробел, курсор вправо.
        val row4 = newRow().apply { gravity = Gravity.CENTER_VERTICAL }
        row4.addView(makeKey(
            main = "◀", alt = null, weight = 1f,
            bgRes = R.drawable.bg_key_special, mainSizeSp = 18f, bold = true,
            heightDp = keyHeightDp,
            onClick = { onCursorMove(-1) }
        ))
        row4.addView(makeKey(
            main = if (lang == "ru") "Пробел" else "Space", alt = null, weight = 3f,
            bgRes = R.drawable.bg_key, mainSizeSp = 15f, bold = true,
            heightDp = keyHeightDp + 18,
            onClick = { onSpace() }
        ))
        row4.addView(makeKey(
            main = "▶", alt = null, weight = 1f,
            bgRes = R.drawable.bg_key_special, mainSizeSp = 18f, bold = true,
            heightDp = keyHeightDp,
            onClick = { onCursorMove(1) }
        ))
        container.addView(row4)

        updateShiftLabels()
    }

    private fun makeLetterKey(lower: String, alt: String?): LetterKey {
        val keyView = makeKey(
            main = lower, alt = alt, weight = 1f,
            bgRes = R.drawable.bg_key, mainSizeSp = 22f, bold = false,
            onClick = { onLetter(lower) },
            onLongClick = { onAlt(alt) }
        )
        val label = keyView.getChildAt(0) as TextView
        return LetterKey(keyView, label, lower, alt)
    }

    /**
     * Клавиша с основным символом по центру (белый) и
     * дополнительным символом второго слоя в правом верхнем углу (тонкий шрифт).
     */
    private fun makeKey(
        main: String,
        alt: String?,
        weight: Float,
        bgRes: Int,
        mainSizeSp: Float,
        bold: Boolean,
        textColor: Int = 0xFFFFFFFF.toInt(),
        heightDp: Int = keyHeightDp,
        onClick: () -> Unit,
        onLongClick: (() -> Unit)? = null
    ): FrameLayout {
        val key = FrameLayout(this).apply {
            setBackgroundResource(bgRes)
            isClickable = true
            isFocusable = true
            setPadding(0, 0, 0, 0)
        }

        val label = TextView(this).apply {
            text = main
            textSize = mainSizeSp * fontScale
            setTextColor(textColor)
            gravity = Gravity.CENTER
            includeFontPadding = false
            isSingleLine = true
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.create("sans-serif", Typeface.NORMAL)
        }
        key.addView(label, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
            Gravity.CENTER
        ))

        if (!alt.isNullOrEmpty()) {
            val altView = TextView(this).apply {
                text = alt
                textSize = 11f * fontScale
                setTextColor(getColor(R.color.text_alt))
                includeFontPadding = false
                isSingleLine = true
                typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            }
            val lp = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            )
            lp.setMargins(0, dp(5), dp(6), 0)
            key.addView(altView, lp)
        }

        key.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            vibrate(14L, VIBRATE_KEY)
            onClick()
        }
        if (onLongClick != null) {
            key.setOnLongClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                vibrate(28L, VIBRATE_LONG)
                onLongClick()
                true
            }
        }

        // Увеличение клавиши при касании до 120%.
        key.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().scaleX(1.2f).scaleY(1.2f).setDuration(55).start()
                    v.translationZ = dp(8).toFloat()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(80).start()
                    v.translationZ = 0f
                }
            }
            false
        }

        val lp = LinearLayout.LayoutParams(0, dp(heightDp), weight)
        lp.setMargins(dp(3), dp(6), dp(3), 0)
        key.layoutParams = lp
        return key
    }

    /** Стрелки курсора: сдвигают курсор на один символ влево или вправо. */
    private fun onCursorMove(direction: Int) {
        pendingUndo = null
        val ic = currentInputConnection ?: return
        val code = if (direction < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        updateSuggestions()
    }

    private fun updateShiftLabels() {
        val upper = shiftState != SHIFT_NONE
        for (key in letterKeys) {
            key.label.text = if (upper) key.lower.uppercase() else key.lower
        }
        shiftLabel?.text = if (shiftState == SHIFT_CAPS) "⇪" else "⇧"
        shiftKey?.setBackgroundResource(
            if (shiftState == SHIFT_NONE) R.drawable.bg_key_special else R.drawable.bg_key_accent
        )
    }

    // ---------- Контекст и ввод ----------

    private fun trailingWord(text: String): String {
        var end = text.length
        while (end > 0 && !isWordChar(text[end - 1])) end--
        var start = end
        while (start > 0 && isWordChar(text[start - 1])) start--
        return text.substring(start, end)
    }

    private fun isWordChar(c: Char): Boolean = Character.isLetter(c) || c == '\'' || c == '-'

    private fun readCtx(ic: InputConnection): Ctx {
        val before = ic.getTextBeforeCursor(128, 0)?.toString() ?: ""
        val word = trailingWord(before)
        val rest = before.dropLast(word.length)
        val prev1 = trailingWord(rest).takeIf { it.isNotEmpty() }
        val prev2 = if (prev1 != null) {
            trailingWord(rest.dropLast(prev1.length)).takeIf { it.isNotEmpty() }
        } else null
        return Ctx(before, word, prev1, prev2)
    }

    private fun learnWord(ic: InputConnection, word: String, prev1: String?, prev2: String?) {
        if (word.length < 2 || !word.all { isWordChar(it) }) return
        dict.learn(word)
        if (!prev1.isNullOrEmpty() && prev1.length >= 2) dict.learnBigram(prev1, word)
        if (!prev1.isNullOrEmpty() && !prev2.isNullOrEmpty() && prev2.length >= 2) {
            dict.learnTrigram(prev2, prev1, word)
        }
    }

    private fun learnFromCursor() {
        val ic = currentInputConnection ?: return
        val ctx = readCtx(ic)
        if (ctx.word.length >= 2) learnWord(ic, ctx.word, ctx.prev1, ctx.prev2)
    }

    private fun afterCommit() {
        if (shiftState == SHIFT_SHIFT) {
            shiftState = SHIFT_NONE
            updateShiftLabels()
        }
        updateSuggestions()
    }

    private fun onLetter(ch: String) {
        val ic = currentInputConnection ?: return
        pendingUndo = null
        val text = if (shiftState != SHIFT_NONE) ch.uppercase() else ch
        ic.commitText(text, 1)
        afterCommit()
    }

    private fun onDigit(digit: String) {
        val ic = currentInputConnection ?: return
        pendingUndo = null
        learnFromCursor()
        ic.commitText(digit, 1)
        afterCommit()
    }

    /** Второй слой: долгое нажатие вставляет альтернативный символ клавиши. */
    private fun onAlt(symbol: String?) {
        if (symbol.isNullOrEmpty()) return
        val ic = currentInputConnection ?: return
        pendingUndo = null
        learnFromCursor()
        ic.commitText(symbol, 1)
        afterCommit()
    }

    private fun onShift() {
        shiftState = when (shiftState) {
            SHIFT_NONE -> SHIFT_SHIFT
            SHIFT_SHIFT -> SHIFT_CAPS
            else -> SHIFT_NONE
        }
        updateShiftLabels()
    }

    /**
     * Автокоррекция последнего слова перед пробелом или знаком препинания.
     * Возвращает слово, которое реально осталось в тексте.
     */
    private fun autocorrectLastWord(ic: InputConnection, separator: String): Boolean {
        pendingUndo = null
        val ctx = readCtx(ic)
        val word = ctx.word
        if (word.length >= 3 && dict.autocorrect) {
            val fixed = dict.correct(word, lang)
            if (fixed != null && fixed != word) {
                ic.deleteSurroundingText(word.length, 0)
                ic.commitText(fixed, 1)
                learnWord(ic, fixed, ctx.prev1, ctx.prev2)
                pendingUndo = PendingUndo(word, fixed)
                Toast.makeText(
                    applicationContext,
                    "Исправлено: $word → $fixed",
                    Toast.LENGTH_SHORT
                ).show()
                return true
            }
        }
        if (word.length >= 2) learnWord(ic, word, ctx.prev1, ctx.prev2)
        return false
    }

    /** Отмена автокоррекции: возвращает исходное слово вместо исправленного. */
    private fun undoCorrection() {
        val undo = pendingUndo ?: return
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(128, 0)?.toString() ?: ""
        var sepStart = before.length
        while (sepStart > 0 && !isWordChar(before[sepStart - 1])) sepStart--
        val sep = before.substring(sepStart)
        val lastWord = trailingWord(before.substring(0, sepStart))
        if (sep.length <= 3 && lastWord.equals(undo.fixed, ignoreCase = true)) {
            ic.deleteSurroundingText(lastWord.length + sep.length, 0)
            ic.commitText(undo.original + sep, 1)
        }
        pendingUndo = null
        updateSuggestions()
    }

    private fun onSpace() {
        val ic = currentInputConnection ?: return
        autocorrectLastWord(ic, " ")
        ic.commitText(" ", 1)
        afterCommit()
    }

    private fun onPunctuation(symbol: String) {
        val ic = currentInputConnection ?: return
        autocorrectLastWord(ic, symbol)
        ic.commitText(symbol, 1)
        afterCommit()
    }

    /** Enter отправляет сообщение (действие редактора или клавиша Enter). */
    private fun onEnter() {
        val ic = currentInputConnection ?: return
        autocorrectLastWord(ic, "\n")
        sendMessage(ic)
        afterCommit()
    }

    private fun sendMessage(ic: InputConnection) {
        val action = currentInputEditorInfo?.imeOptions?.and(EditorInfo.IME_MASK_ACTION)
            ?: EditorInfo.IME_ACTION_NONE
        if (action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic.performEditorAction(action)
        } else {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
    }

    /** Долгое нажатие на Enter — перевод строки. */
    private fun onEnterLong() {
        val ic = currentInputConnection ?: return
        autocorrectLastWord(ic, "\n")
        ic.commitText("\n", 1)
        afterCommit()
    }

    @Suppress("DEPRECATION")
    private fun onBackspace() {
        val ic = currentInputConnection ?: return
        pendingUndo = null
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
        } else {
            val before = ic.getTextBeforeCursor(1, 0)
            if (before.isNullOrEmpty()) {
                ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
                ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
            } else {
                ic.deleteSurroundingText(1, 0)
            }
        }
        shiftState = SHIFT_NONE
        updateShiftLabels()
        updateSuggestions()
    }

    /** Долгое нажатие на Backspace — удалить предыдущее слово. */
    private fun onBackspaceLong() {
        pendingUndo = null
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(64, 0)?.toString() ?: return
        var end = before.length
        while (end > 0 && before[end - 1].isWhitespace()) end--
        var start = end
        while (start > 0 && !before[start - 1].isWhitespace()) start--
        val count = before.length - start
        if (count > 0) ic.deleteSurroundingText(count, 0)
        updateSuggestions()
    }

    private fun onSwitchLanguage() {
        pendingUndo = null
        learnFromCursor()
        lang = if (lang == "ru") "en" else "ru"
        dict.language = lang
        shiftState = SHIFT_NONE
        buildKeyboard()
        updateSuggestions()
    }

    /** Вставляет текст в текущее поле через InputConnection.commitText(). */
    private fun insertText(text: String) {
        val ic = currentInputConnection ?: return
        pendingUndo = null
        learnFromCursor()
        ic.commitText(text, 1)
        shiftState = SHIFT_NONE
        updateShiftLabels()
        updateSuggestions()
    }

    // ---------- Подсказки ----------

    private fun updateSuggestions() {
        val row = suggestRow ?: return
        val scroll = suggestScroll ?: return
        val ic = currentInputConnection
        val ctx = if (ic != null) readCtx(ic) else Ctx("", "", null, null)
        val suggestions = dict.suggest(ctx.word, ctx.prev1, ctx.prev2, lang, 5)

        row.removeAllViews()
        scroll.visibility = View.VISIBLE

        // Плашка отмены автокоррекции: возвращает исходное написание.
        val undo = pendingUndo
        if (undo != null) {
            val tv = TextView(this).apply {
                text = "↩ ${undo.original}"
                textSize = 18f * fontScale
                setTextColor(getColor(R.color.accent))
                setBackgroundResource(R.drawable.bg_chip_accent)
                setPadding(dp(12), dp(7), dp(12), dp(7))
                isSingleLine = true
                includeFontPadding = false
                setOnClickListener {
                    vibrate(14L, VIBRATE_KEY)
                    undoCorrection()
                }
            }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            lp.setMargins(0, 0, dp(4), 0)
            tv.layoutParams = lp
            row.addView(tv)
        }

        for (s in suggestions) {
            val tv = TextView(this).apply {
                text = s
                textSize = 18f * fontScale
                setTextColor(getColor(R.color.text))
                setBackgroundResource(R.drawable.bg_chip_transparent)
                setPadding(dp(12), dp(7), dp(12), dp(7))
                isSingleLine = true
                includeFontPadding = false
                setOnClickListener {
                    vibrate(14L, VIBRATE_KEY)
                    onSuggestionTap(s)
                }
            }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            tv.layoutParams = lp
            row.addView(tv)
        }
        if (suggestions.isEmpty() && undo == null) {
            // Строка всегда имеет высоту, даже если подсказок нет.
            val placeholder = TextView(this).apply {
                text = " "
                textSize = 18f * fontScale
                setPadding(dp(12), dp(7), dp(12), dp(7))
            }
            row.addView(placeholder)
        }
    }

    private fun onSuggestionTap(word: String) {
        val ic = currentInputConnection ?: return
        pendingUndo = null
        val ctx = readCtx(ic)
        if (ctx.word.isNotEmpty()) {
            ic.deleteSurroundingText(ctx.word.length, 0)
        }
        ic.commitText("$word ", 1)
        dict.learn(word)
        if (!ctx.prev1.isNullOrEmpty() && ctx.prev1.length >= 2) dict.learnBigram(ctx.prev1, word)
        if (!ctx.prev1.isNullOrEmpty() && !ctx.prev2.isNullOrEmpty() && ctx.prev2.length >= 2) {
            dict.learnTrigram(ctx.prev2, ctx.prev1, word)
        }
        shiftState = SHIFT_NONE
        updateShiftLabels()
        updateSuggestions()
    }

    // ---------- Быстрые вставки и буфер обмена ----------

    private data class ClipInfo(val text: String?, val isImage: Boolean)

    /** Читает буфер обмена: текст только из текстовых элементов, картинки отдельно. */
    private fun readClip(): ClipInfo? {
        return try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
            if (!cm.hasPrimaryClip()) return null
            val clip = cm.primaryClip ?: return null
            if (clip.itemCount == 0) return null
            val item = clip.getItemAt(0) ?: return null
            // Текст берём только у текстовых элементов, не через coerceToText для картинок.
            if (item.text != null || item.htmlText != null) {
                val raw = item.text?.toString() ?: item.coerceToText(this)?.toString()
                if (!raw.isNullOrBlank()) return ClipInfo(raw, false)
            }
            val isImage = item.uri != null ||
                item.intent?.type?.startsWith("image/") == true ||
                clip.description?.hasMimeType("image/*") == true
            if (isImage) return ClipInfo(null, true)
            null
        } catch (_: Exception) {
            null
        }
    }

    /** Делает безопасное превью: печатные символы, без переносов строк, до 24 символов. */
    private fun previewText(text: String): String? {
        val sb = StringBuilder()
        for (c in text) {
            when {
                c == '\n' || c == '\r' || c == '\t' -> sb.append(' ')
                Character.isISOControl(c) -> {}
                !Character.isDefined(c) || c == '\uFFFD' -> {}
                else -> sb.append(c)
            }
        }
        val clean = sb.toString().replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty()) return null
        return if (clean.length > 24) clean.take(24) + "…" else clean
    }

    /** Перезапускает плашки при копировании: история и превью обновляются на лету. */
    private fun onClipboardChanged() {
        mainHandler.post {
            syncClipboard()
        }
    }

    private fun syncClipboard() {
        val info = readClip()
        if (info?.text != null) dict.addClipHistory(info.text)
        buildPinnedRow()
    }

    /** Плашка буфера обмена: последний текст или «📋 Вставить» без превью для картинок. */
    private fun clipboardChip(): TextView {
        val info = readClip()
        val history = dict.getClipHistory()
        val preview = when {
            info?.text != null -> previewText(info.text)
            info?.isImage == true -> null
            else -> history.firstOrNull()?.let { previewText(it) }
        }
        val label = if (preview != null) "📋 $preview" else "📋 Вставить"
        val chip = makeChip(label, isAddButton = true) {
            val cur = readClip()
            when {
                cur?.text != null -> insertText(cur.text)
                dict.getClipHistory().isNotEmpty() -> showClipHistoryDialog()
                cur?.isImage == true -> Toast.makeText(
                    applicationContext,
                    "В буфере обмена картинка — как текст её вставить нельзя",
                    Toast.LENGTH_SHORT
                ).show()
                else -> Toast.makeText(applicationContext, "Буфер обмена пуст", Toast.LENGTH_SHORT).show()
            }
        }
        chip.setOnLongClickListener {
            val cur = readClip()
            if (cur?.text != null) dict.addClipHistory(cur.text)
            showClipHistoryDialog()
            true
        }
        return chip
    }

    private fun showClipHistoryDialog() {
        val history = dict.getClipHistory()
        if (history.isEmpty()) {
            val cur = readClip()
            val msg = if (cur?.isImage == true) "В буфере обмена картинка — как текст её вставить нельзя"
            else "Буфер обмена пуст"
            Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
            return
        }
        val labels = history.map { t -> previewText(t)?.let { "📋 $it" } ?: "📋 Вставить" }.toTypedArray()
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Буфер обмена (последние ${history.size})")
            .setItems(labels) { _, which -> insertText(history[which]) }
            .setNegativeButton("Закрыть", null)
            .create()
        dialog.disableAutoKeyboardShow()
        dialog.show()
    }

    private fun buildQuickRow() {
        val row = quickRow ?: return
        row.removeAllViews()

        for (text in quickInserts) {
            row.addView(makeChip(text, isAddButton = false) { insertText(text) })
        }
    }

    private fun buildActionRow() {
        val row = actionRow ?: return
        row.removeAllViews()
        for (text in actionTemplates) {
            row.addView(makeChip(text, isAddButton = false) { insertText("$text ") })
        }
    }

    // ---------- Закреплённые плашки и имена ----------

    private fun buildPinnedRow() {
        val row = pinnedRow ?: return
        row.removeAllViews()
        row.addView(clipboardChip())
        // Плашки имён персонажей из настроек.
        for (name in dict.getNames()) {
            row.addView(makeChip(name, isAddButton = false) { insertText("$name ") })
        }
        for (text in dict.getPinned()) {
            val chip = makeChip(text, isAddButton = false) { insertText(text) }
            chip.setOnLongClickListener {
                showEditPinnedDialog(text)
                true
            }
            row.addView(chip)
        }
        row.addView(makeChip("+ добавить", isAddButton = true) { showAddPinnedDialog() })
    }

    private fun makeChip(label: String, isAddButton: Boolean, onClick: () -> Unit): TextView {
        val tv = TextView(this).apply {
            text = label
            textSize = 15f * fontScale
            setTextColor(if (isAddButton) getColor(R.color.accent) else getColor(R.color.text))
            setBackgroundResource(if (isAddButton) R.drawable.bg_chip_accent else R.drawable.bg_chip)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            isSingleLine = true
            setOnClickListener {
                vibrate(14L, VIBRATE_KEY)
                onClick()
            }
        }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.setMargins(dp(3), 0, dp(3), 0)
        tv.layoutParams = lp
        return tv
    }

    @SuppressLint("SetTextI18n")
    private fun showAddPinnedDialog() {
        val input = makeDialogInput("Фраза или символ", "")

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Закрепить плашку")
            .setView(wrapDialogView(input))
            .setPositiveButton("Закрепить", null)
            .setNegativeButton("Отмена", null)
            .create()

        dialog.disableAutoKeyboardShow()
        dialog.setOnShowListener {
            input.requestFocus()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val text = input.text.toString().trim()
                if (text.isEmpty()) {
                    input.error = "Введите текст"
                } else {
                    dict.addPinned(text)
                    buildPinnedRow()
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    /** Редактирование закреплённой плашки: изменить текст или убрать. */
    private fun showEditPinnedDialog(oldText: String) {
        val input = makeDialogInput("Фраза или символ", oldText)

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Изменить плашку")
            .setView(wrapDialogView(input))
            .setPositiveButton("Сохранить", null)
            .setNeutralButton("Убрать", null)
            .setNegativeButton("Отмена", null)
            .create()

        dialog.disableAutoKeyboardShow()
        dialog.setOnShowListener {
            input.requestFocus()
            input.setSelection(input.text.length)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val text = input.text.toString().trim()
                if (text.isEmpty()) {
                    input.error = "Введите текст"
                } else {
                    dict.updatePinned(oldText, text)
                    buildPinnedRow()
                    dialog.dismiss()
                }
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                dict.removePinned(oldText)
                buildPinnedRow()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun makeDialogInput(hintText: String, initial: String): EditText =
        EditText(this).apply {
            hint = hintText
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
            setTextColor(getColor(R.color.text))
            setHintTextColor(getColor(R.color.text_dim))
            setText(initial)
        }

    private fun wrapDialogView(view: View): View =
        FrameLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(
                view,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

    /**
     * Диалог из IME должен быть отдельным окном ввода, иначе Android его заблокирует.
     */
    private fun AlertDialog.disableAutoKeyboardShow() {
        window?.setType(WindowManager.LayoutParams.TYPE_INPUT_METHOD_DIALOG)
        window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    }

    companion object {
        private const val PREFS_NAME = "keyboard_prefs"
        private const val SHIFT_NONE = 0
        private const val SHIFT_SHIFT = 1
        private const val SHIFT_CAPS = 2
        private const val VIBRATE_KEY = 60
        private const val VIBRATE_LONG = 140
    }
}
