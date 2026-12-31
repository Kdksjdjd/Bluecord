@file:Suppress("DEPRECATION")
package mods.preference

import android.content.Context
import android.preference.Preference
import android.text.InputType
import android.util.AttributeSet
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import mods.dialog.Dialogs
import mods.net.AccountApi
import mods.utils.StoreUtils
import org.json.JSONArray
import org.json.JSONObject

/** Posts a 24 hour poll in the currently selected channel */
class CreatePoll(context: Context?, attrs: AttributeSet?) : Preference(context, attrs) {

    init {
        onPreferenceClickListener = OnPreferenceClickListener {
            val channelId = StoreUtils.getCurrentChannelId()
            if (channelId == null || channelId <= 0) {
                showError("Open a channel first.")
            } else {
                // Look the channel up so the user can see where the poll will go
                AccountApi.request("GET", "/channels/$channelId", null, { channel ->
                    showForm(channelId, describe(channel))
                }, ::showError)
            }
            true
        }
    }

    private fun describe(channel: JSONObject): String {
        if (!channel.isNull("name") && channel.optString("name").isNotEmpty()) {
            return "#" + channel.optString("name")
        }
        val recipients = channel.optJSONArray("recipients") ?: return "this channel"
        return (0 until recipients.length())
            .joinToString(", ") { "@" + recipients.getJSONObject(it).optString("username") }
    }

    private fun showForm(channelId: Long, target: String) {
        val layout = LinearLayout(context)
        layout.orientation = LinearLayout.VERTICAL

        val question = field("Question")
        val answers = field("Answers, one per line (2 to 10)")
        answers.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        answers.minLines = 3
        val multiple = CheckBox(context)
        multiple.text = "Allow multiple answers"

        layout.addView(question)
        layout.addView(answers)
        layout.addView(multiple)

        val root = ScrollView(context)
        root.addView(layout)

        Dialogs.newBuilder(context)
            .setTitle("Poll in $target")
            .setView(root)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Post") { _, _ ->
                val title = question.text.toString().trim()
                val options = answers.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }
                when {
                    title.isEmpty() || title.length > 300 -> showError("The question must have 1 to 300 characters.")
                    options.size !in 2..10 -> showError("Write 2 to 10 answers.")
                    options.any { it.length > 55 } -> showError("Each answer can have up to 55 characters.")
                    else -> post(channelId, title, options, multiple.isChecked)
                }
            }
            .showSafely()
    }

    private fun field(hint: String): EditText {
        val input = EditText(context)
        input.hint = hint
        return input
    }

    private fun post(channelId: Long, question: String, answers: List<String>, multiple: Boolean) {
        val list = JSONArray()
        answers.forEach { list.put(JSONObject().put("poll_media", JSONObject().put("text", it))) }
        val poll = JSONObject()
            .put("question", JSONObject().put("text", question))
            .put("answers", list)
            .put("duration", 24)
            .put("allow_multiselect", multiple)

        AccountApi.request("POST", "/channels/$channelId/messages", JSONObject().put("poll", poll), {
            Dialogs.basicAlert(context, "Success", "Poll posted.")
        }, ::showError)
    }

    private fun showError(message: String) {
        Dialogs.basicAlert(context, "Error", message)
    }
}
