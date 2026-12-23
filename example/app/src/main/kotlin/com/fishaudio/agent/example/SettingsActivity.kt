package com.fishaudio.agent.example

import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.Log
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import com.fishaudio.agent.FishAgentSdk

/**
 * Every option of a call, to try each by hand. A change is stored as it is
 * made and read when the next call starts. The options themselves are listed
 * in [Settings].
 */
class SettingsActivity : ComponentActivity() {
    private lateinit var settings: StoredSettings

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = StoredSettings(this)
        setContentView(buildLayout())
        Log.i("FishExample", "settings shown")
    }

    private fun buildLayout(): View {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                TextView(this@SettingsActivity).apply {
                    text = "Settings"
                    textSize = 22f
                },
            )
            addView(note(about()))
            for ((title, appliesTo, entries) in Settings.sections) {
                addView(
                    TextView(this@SettingsActivity).apply {
                        text = title
                        textSize = 18f
                        setTypeface(typeface, Typeface.BOLD)
                        setPadding(0, dp(24), 0, 0)
                    },
                )
                addView(note(appliesTo))
                for (entry in entries) {
                    when (entry) {
                        is TextSetting -> addText(entry)
                        is ChoiceSetting -> addChoice(entry)
                        is ToggleSetting -> addToggle(entry)
                    }
                }
            }
            addView(
                Button(this@SettingsActivity).apply {
                    text = "Back to the defaults"
                    isAllCaps = false
                    setOnClickListener {
                        settings.reset()
                        recreate()
                    }
                },
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(24) },
            )
        }
        return ScrollView(this).apply {
            keepClearOfSystemBars(dp(16))
            addView(content, MATCH_PARENT, WRAP_CONTENT)
        }
    }

    /** Which SDK and which build this is, for whoever reports what they saw. */
    private fun about(): String = buildString {
        append("Fish Agent SDK ${FishAgentSdk.VERSION}, ${BuildConfig.BUILD_TYPE} build")
        if (BuildConfig.BUILD_LABEL.isNotEmpty()) append(", ${BuildConfig.BUILD_LABEL}")
        append(".")
        if (Settings.hasTestCredentials) append(" This APK carries a test key and agent. Keep it to people who may use them.")
    }

    private fun LinearLayout.addText(setting: TextSetting) {
        addView(label(setting.label))
        addView(
            EditText(context).apply {
                setText(settings[setting])
                hint = setting.hint.ifEmpty { setting.default }
                inputType = when {
                    setting.secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    setting.lines > 1 -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                }
                if (setting.lines > 1) minLines = setting.lines
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
                    override fun afterTextChanged(text: Editable?) {
                        settings[setting] = text?.toString().orEmpty()
                    }
                })
            },
        )
        setting.help?.let { addView(note(it)) }
    }

    private fun LinearLayout.addChoice(setting: ChoiceSetting) {
        addView(label(setting.label))
        val ids = setting.choices.map { View.generateViewId() }
        val chosen = settings[setting]
        addView(
            RadioGroup(context).apply {
                // Side by side while the names are short enough for a narrow phone.
                orientation = if (setting.choices.sumOf { it.second.length } <= 24) RadioGroup.HORIZONTAL else RadioGroup.VERTICAL
                setting.choices.forEachIndexed { index, (value, name) ->
                    addView(
                        RadioButton(context).apply {
                            id = ids[index]
                            text = name
                            isChecked = value == chosen
                        },
                    )
                }
                setOnCheckedChangeListener { _, id ->
                    setting.choices.getOrNull(ids.indexOf(id))?.let { (value, _) -> settings[setting] = value }
                }
            },
        )
        setting.help?.let { addView(note(it)) }
    }

    private fun LinearLayout.addToggle(setting: ToggleSetting) {
        addView(
            CheckBox(context).apply {
                text = setting.label
                isChecked = settings[setting]
                setOnCheckedChangeListener { _, checked -> settings[setting] = checked }
            },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) },
        )
        setting.help?.let { addView(note(it)) }
    }

    private fun label(text: String) = TextView(this).apply {
        this.text = text
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(12), 0, 0)
    }

    private fun note(text: String) = TextView(this).apply {
        this.text = text
        textSize = 12f
        setTextColor(0xFF5F6368.toInt())
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
