package com.aicharacter.keyboard

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.graphics.Typeface
import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

class KeyboardService : InputMethodService() {

    private lateinit var dict: Dictionary

    private var keyboardContainer: LinearLayout? = null
    private var quickRow: LinearLayout? = null
    private var pinnedRow: LinearLayout? = null
    private var suggestRow: LinearLayout? = null
    private var suggestScroll: HorizontalScrollView? = null

    private val letterButtons = ArrayList<Button>()
    private var shiftButton: Button? = null
    private var shiftState = SHIFT_NONE

    private var lang: String = "ru"

    private val quickInserts = listOf(
        "*", "(", ")", "((OOC: ))", "• • •", "«спустя некоторое время»", "—"
    )

    private val ruRows = listOf(
        "й ц у к е н г ш щ з х ъ",
        "ф ы в а п р о л д ж э",
        "я ч с м и т ь б ю"
    )

    private val enRows = listOf(
        "q w e r t y u i o p",
        "a s d f g h j k l",
        "z x c v b n m"
    )

    override fun onCreate() {
        super.onCreate()
        dict = Dictionary(getSharedPreferences(PREFS_NAME, MODE_PRIVATE))
        lang = dict.language
    }

    override fun onCreateInputView(): View {
        val root = LayoutInflater.from(this).inflate(R.layout.input_view, null)
        keyboardContainer = root.findViewById(R.id.keyboardContainer)
        quickRow = root.findViewById(R.id.quickRow)
        pinnedRow = root.findViewById(R.id.pinnedRow)
        suggestRow = root.findViewById(R.id.suggestRow)
        suggestScroll = root.findViewById(R.id.suggestScroll)

        buildQuickRow()
        buildPinnedRow()
        buildKeyboard()
        updateSuggestions()
        return root
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        shiftState = SHIFT_NONE
        updateShiftLabels()
        updateSuggestions()
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    // ---------- Клавиатура ----------

    private fun buildKeyboard() {
        val container = keyboardContainer ?: return
        container.removeAllViews()
        letterButtons.clear()
        shiftButton = null

        val rows = if (lang == "ru") ruRows else enRows

        // Ряды с буквами
        for (rowStr in rows) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            for (ch in rowStr.split(" ")) {
                val b = makeKey(ch, 1f, R.drawable.bg_key, 20f)
                b.setOnClickListener { onLetter(ch) }
                letterButtons.add(b)
                row.addView(b)
            }
            container.addView(row)
        }

        // Третий ряд: Shift + буквы + Backspace
        val row3 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        shiftButton = makeKey("⇧", 1.5f, R.drawable.bg_key_special, 20f).also { b ->
            b.setOnClickListener { onShift() }
        }
        row3.addView(shiftButton)
        for (ch in rows[2].split(" ")) {
            val b = makeKey(ch, 1f, R.drawable.bg_key, 20f)
            b.setOnClickListener { onLetter(ch) }
            letterButtons.add(b)
            row3.addView(b)
        }
        row3.addView(makeKey("⌫", 1.5f, R.drawable.bg_key_special, 20f).also { b ->
            b.setOnClickListener { onBackspace() }
            b.setOnLongClickListener { onBackspaceLong(); true }
        })
        container.addView(row3)

        // Нижний ряд: язык, запятая, пробел, точка, ввод
        val row4 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        row4.addView(makeKey(if (lang == "ru") "РУ" else "EN", 1.5f, R.drawable.bg_key_accent, 16f).also { b ->
            b.setTextColor(0xFFFFFFFF.toInt())
            b.setOnClickListener { onSwitchLanguage() }
        })
        row4.addView(makeKey(",", 1f, R.drawable.bg_key_special, 22f).also { b ->
            b.setOnClickListener { onPunctuation(",") }
        })
        row4.addView(makeKey(if (lang == "ru") "Пробел" else "Space", 4.5f, R.drawable.bg_key, 15f).also { b ->
            b.setOnClickListener { onSpace() }
        })
        row4.addView(makeKey(".", 1f, R.drawable.bg_key_special, 22f).also { b ->
            b.setOnClickListener { onPunctuation(".") }
        })
        row4.addView(makeKey("⏎", 1.5f, R.drawable.bg_key_accent, 20f).also { b ->
            b.setTextColor(0xFFFFFFFF.toInt())
            b.setOnClickListener { onEnter() }
        })
        container.addView(row4)

        updateShiftLabels()
    }

    private fun makeKey(label: String, weight: Float, bgRes: Int, textSizeSp: Float): Button {
        val b = Button(this)
        b.text = label
        b.textSize = textSizeSp
        b.setTextColor(getColor(R.color.text))
        b.isAllCaps = false
        b.includeFontPadding = false
        b.gravity = Gravity.CENTER
        b.minWidth = 0
        b.minHeight = 0
        b.setPadding(0, 0, 0, 0)
        b.isSingleLine = true
        b.typeface = Typeface.DEFAULT
        b.setBackgroundResource(bgRes)
        val lp = LinearLayout.LayoutParams(0, dp(46), weight)
        lp.setMargins(dp(2), dp(3), dp(2), 0)
        b.layoutParams = lp
        return b
    }

    private fun updateShiftLabels() {
        val rows = if (lang == "ru") ruRows else enRows
        val chars = rows.flatMap { it.split(" ") }
        val upper = shiftState != SHIFT_NONE
        for (i in letterButtons.indices) {
            val ch = chars.getOrNull(i) ?: continue
            letterButtons[i].text = if (upper) ch.uppercase() else ch
        }
        shiftButton?.text = when (shiftState) {
            SHIFT_SHIFT -> "⇧"
            SHIFT_CAPS -> "⇪"
            else -> "⇧"
        }
        shiftButton?.alpha = if (shiftState == SHIFT_NONE) 1f else 0.75f
    }

    // ---------- Ввод ----------

    private fun onLetter(ch: String) {
        val ic = currentInputConnection ?: return
        val text = if (shiftState != SHIFT_NONE) ch.uppercase() else ch
        ic.commitText(text, 1)
        if (shiftState == SHIFT_SHIFT) {
            shiftState = SHIFT_NONE
            updateShiftLabels()
        }
        updateSuggestions()
    }

    private fun onShift() {
        shiftState = when (shiftState) {
            SHIFT_NONE -> SHIFT_SHIFT
            SHIFT_SHIFT -> SHIFT_CAPS
            else -> SHIFT_NONE
        }
        updateShiftLabels()
    }

    private fun onSpace() {
        val ic = currentInputConnection ?: return
        learnFromCursor()
        ic.commitText(" ", 1)
        if (shiftState == SHIFT_SHIFT) {
            shiftState = SHIFT_NONE
            updateShiftLabels()
        }
        updateSuggestions()
    }

    private fun onPunctuation(symbol: String) {
        val ic = currentInputConnection ?: return
        learnFromCursor()
        ic.commitText(symbol, 1)
        updateSuggestions()
    }

    private fun onEnter() {
        val ic = currentInputConnection ?: return
        learnFromCursor()
        val info = currentInputEditorInfo
        val action = info?.imeOptions?.and(EditorInfo.IME_MASK_ACTION) ?: EditorInfo.IME_ACTION_NONE
        if (action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic.performEditorAction(action)
        } else {
            ic.commitText("\n", 1)
        }
        updateSuggestions()
    }

    @Suppress("DEPRECATION")
    private fun onBackspace() {
        val ic = currentInputConnection ?: return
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
        val ic = currentInputConnection ?: return
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
        updateSuggestions()
    }

    private fun onSwitchLanguage() {
        // Запоминаем недописанное слово при переключении.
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
        learnFromCursor()
        ic.commitText(text, 1)
        updateSuggestions()
    }

    // ---------- Подсказки ----------

    private fun updateSuggestions() {
        val row = suggestRow ?: return
        val scroll = suggestScroll ?: return
        val ic = currentInputConnection
        val before = ic?.getTextBeforeCursor(64, 0)?.toString() ?: ""
        val prefix = trailingWord(before)
        val prev = previousWord(before, prefix)
        val suggestions = dict.suggest(prefix, prev, 3)

        row.removeAllViews()
        if (suggestions.isEmpty()) {
            scroll.visibility = View.GONE
            return
        }
        scroll.visibility = View.VISIBLE
        for (s in suggestions) {
            val tv = TextView(this).apply {
                text = s
                textSize = 16f
                setTextColor(getColor(R.color.accent))
                setBackgroundResource(R.drawable.bg_chip)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                isSingleLine = true
                setOnClickListener { onSuggestionTap(s) }
            }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            lp.setMargins(dp(3), 0, dp(3), 0)
            tv.layoutParams = lp
            row.addView(tv)
        }
    }

    private fun onSuggestionTap(word: String) {
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(64, 0)?.toString() ?: ""
        val prefix = trailingWord(before)
        val prev = previousWord(before, prefix)
        if (prefix.isNotEmpty()) {
            ic.deleteSurroundingText(prefix.length, 0)
        }
        ic.commitText("$word ", 1)
        dict.learn(word)
        if (!prev.isNullOrEmpty()) dict.learnBigram(prev, word)
        shiftState = SHIFT_NONE
        updateShiftLabels()
        updateSuggestions()
    }

    private fun learnFromCursor() {
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(64, 0)?.toString() ?: return
        val word = trailingWord(before)
        if (word.length >= 2) {
            val prev = previousWord(before, word)
            dict.learn(word)
            if (!prev.isNullOrEmpty()) dict.learnBigram(prev, word)
        }
    }

    private fun trailingWord(text: String): String {
        var end = text.length
        while (end > 0 && !isWordChar(text[end - 1])) end--
        var start = end
        while (start > 0 && isWordChar(text[start - 1])) start--
        return text.substring(start, end)
    }

    private fun previousWord(text: String, current: String): String? {
        var end = text.length - current.length
        while (end > 0 && !isWordChar(text[end - 1])) end--
        var start = end
        while (start > 0 && isWordChar(text[start - 1])) start--
        return if (start < end && end - start >= 2) text.substring(start, end) else null
    }

    private fun isWordChar(c: Char): Boolean = Character.isLetter(c) || c == '\''

    // ---------- Быстрые вставки ----------

    private fun buildQuickRow() {
        val row = quickRow ?: return
        row.removeAllViews()
        for (text in quickInserts) {
            row.addView(makeChip(text, isAddButton = false) { insertText(text) })
        }
    }

    // ---------- Закреплённые плашки ----------

    private fun buildPinnedRow() {
        val row = pinnedRow ?: return
        row.removeAllViews()
        for (text in dict.getPinned()) {
            val chip = makeChip(text, isAddButton = false) { insertText(text) }
            chip.setOnLongClickListener {
                showDeletePinnedDialog(text)
                true
            }
            row.addView(chip)
        }
        row.addView(makeChip("+ добавить", isAddButton = true) { showAddPinnedDialog() })
    }

    private fun makeChip(label: String, isAddButton: Boolean, onClick: () -> Unit): TextView {
        val tv = TextView(this).apply {
            text = label
            textSize = 15f
            setTextColor(if (isAddButton) getColor(R.color.accent) else getColor(R.color.text))
            setBackgroundResource(if (isAddButton) R.drawable.bg_chip_accent else R.drawable.bg_chip)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            isSingleLine = true
            setOnClickListener { onClick() }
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
        val input = EditText(this).apply {
            hint = "Фраза или символ"
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
            setTextColor(getColor(R.color.text))
            setHintTextColor(getColor(R.color.text_dim))
        }
        val wrapper = FrameLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(
                input,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Закрепить плашку")
            .setView(wrapper)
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

    private fun showDeletePinnedDialog(text: String) {
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Убрать плашку?")
            .setMessage(text)
            .setPositiveButton("Убрать") { _, _ ->
                dict.removePinned(text)
                buildPinnedRow()
            }
            .setNegativeButton("Отмена", null)
            .create()
        dialog.disableAutoKeyboardShow()
        dialog.show()
    }

    /**
     * Диалог из IME должен быть отдельным окном ввода, иначе Android его заблокирует.
     * Клавиатура при этом остаётся видимой и может печатать в поле диалога.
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
    }
}
