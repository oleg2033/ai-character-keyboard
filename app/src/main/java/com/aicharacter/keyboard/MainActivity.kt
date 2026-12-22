package com.aicharacter.keyboard

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(28))
        }

        content.addView(TextView(this).apply {
            text = "AI Character Keyboard"
            textSize = 26f
            setTextColor(getColor(R.color.text))
            setTypeface(Typeface.DEFAULT_BOLD)
        })

        content.addView(TextView(this).apply {
            text = "Тёмная клавиатура для ролевых чатов: русский и английский, быстрые вставки, закреплённые плашки, подсказки слов и автокоррекция."
            textSize = 15f
            setTextColor(getColor(R.color.text_dim))
            setPadding(0, dp(8), 0, dp(20))
        })

        content.addView(stepText("1. Нажмите «Включить клавиатуру» и включите AI Character Keyboard в списке.", dp(6)))
        content.addView(stepText("2. Нажмите «Выбрать клавиатуру» и выберите AI Character Keyboard.", dp(6)))
        content.addView(stepText("3. Системная клавиатура не меняется: её можно вернуть в любой момент там же.", dp(6)))

        content.addView(Button(this).apply {
            text = "Включить клавиатуру"
            isAllCaps = false
            textSize = 16f
            setTextColor(0xFFFFFFFF.toInt())
            setBackgroundResource(R.drawable.bg_key_accent)
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)).apply {
            topMargin = dp(16)
        })

        content.addView(Button(this).apply {
            text = "Выбрать клавиатуру"
            isAllCaps = false
            textSize = 16f
            setTextColor(getColor(R.color.text))
            setBackgroundResource(R.drawable.bg_key)
            setOnClickListener {
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showInputMethodPicker()
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)).apply {
            topMargin = dp(10)
        })

        val prefs = getSharedPreferences("keyboard_prefs", MODE_PRIVATE)
        content.addView(TextView(this).apply {
            text = "Автокоррекция"
            textSize = 16f
            setTextColor(getColor(R.color.text))
            setPadding(0, dp(18), 0, 0)
        })
        content.addView(TextView(this).apply {
            text = "Исправляет опечатки при вводе пробела или знака препинания. Имена с заглавной буквы и выученные слова не меняются."
            textSize = 13f
            setTextColor(getColor(R.color.text_dim))
            setPadding(0, dp(2), 0, dp(6))
        })
        content.addView(Switch(this).apply {
            text = "Автокоррекция включена"
            textSize = 16f
            setTextColor(getColor(R.color.text))
            isChecked = prefs.getBoolean("autocorrect", true)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("autocorrect", checked).apply()
            }
        })

        // Имена персонажей для быстрых плашек и подсказок.
        content.addView(TextView(this).apply {
            text = "Имена персонажей"
            textSize = 16f
            setTextColor(getColor(R.color.text))
            setPadding(0, dp(18), 0, 0)
        })
        content.addView(TextView(this).apply {
            text = "Через запятую. Имена показываются плашками на клавиатуре и подсказываются первыми. Их не меняет автокоррекция."
            textSize = 13f
            setTextColor(getColor(R.color.text_dim))
            setPadding(0, dp(2), 0, dp(6))
        })
        val namesInput = EditText(this).apply {
            hint = "Санька, Олег, Димка, Сёма"
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
            textSize = 16f
            setTextColor(getColor(R.color.text))
            setHintTextColor(getColor(R.color.text_dim))
            setText(prefs.getString("character_names", Dictionary.DEFAULT_NAMES) ?: Dictionary.DEFAULT_NAMES)
        }
        content.addView(namesInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
        content.addView(Button(this).apply {
            text = "Сохранить имена"
            isAllCaps = false
            textSize = 15f
            setTextColor(getColor(R.color.text))
            setBackgroundResource(R.drawable.bg_key)
            setOnClickListener {
                prefs.edit().putString("character_names", namesInput.text.toString()).apply()
                Toast.makeText(this@MainActivity, "Имена сохранены", Toast.LENGTH_SHORT).show()
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply {
            topMargin = dp(8)
        })

        // Размер клавиш и шрифта.
        content.addView(TextView(this).apply {
            text = "Размер клавиатуры"
            textSize = 16f
            setTextColor(getColor(R.color.text))
            setPadding(0, dp(18), 0, 0)
        })
        content.addView(TextView(this).apply {
            text = "Изменения применяются при следующем открытии клавиатуры."
            textSize = 13f
            setTextColor(getColor(R.color.text_dim))
            setPadding(0, dp(2), 0, dp(6))
        })

        val defaultHeight = 46
        val minHeight = 34
        val maxHeight = 72
        val heightLabel = TextView(this).apply {
            textSize = 15f
            setTextColor(getColor(R.color.text))
        }
        val savedHeight = prefs.getInt("key_height_dp", defaultHeight).coerceIn(minHeight, maxHeight)
        heightLabel.text = "Высота клавиш: $savedHeight dp"
        content.addView(heightLabel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        val heightSeek = SeekBar(this).apply {
            max = maxHeight - minHeight
            progress = savedHeight - minHeight
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val value = minHeight + progress
                    heightLabel.text = "Высота клавиш: $value dp"
                    prefs.edit().putInt("key_height_dp", value).apply()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        content.addView(heightSeek, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val minFont = 75
        val maxFont = 150
        val fontLabel = TextView(this).apply {
            textSize = 15f
            setTextColor(getColor(R.color.text))
        }
        val savedFont = prefs.getInt("font_percent", 100).coerceIn(minFont, maxFont)
        fontLabel.text = "Размер шрифта: $savedFont%"
        content.addView(fontLabel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        val fontSeek = SeekBar(this).apply {
            max = maxFont - minFont
            progress = savedFont - minFont
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val value = ((minFont + progress) / 5) * 5
                    fontLabel.text = "Размер шрифта: $value%"
                    prefs.edit().putInt("font_percent", value).apply()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        content.addView(fontSeek, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val scroll = ScrollView(this).apply {
            setBackgroundColor(getColor(R.color.bg))
            addView(content)
        }
        setContentView(scroll)
    }

    private fun stepText(text: String, verticalPaddingPx: Int): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 15f
            setTextColor(getColor(R.color.text))
            gravity = Gravity.START
            setPadding(0, verticalPaddingPx, 0, verticalPaddingPx)
        }
}
