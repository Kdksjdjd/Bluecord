@file:Suppress("DEPRECATION")
package mods.preference

import android.content.Context
import android.preference.Preference
import android.util.AttributeSet
import mods.dialog.Dialogs
import mods.dialog.view.DialogViews
import mods.net.AccountApi
import mods.utils.StoreUtils
import org.json.JSONObject

/** Edits the display name or the pronouns, depending on the preference key */
class ProfileEditor(context: Context?, attrs: AttributeSet?) : Preference(context, attrs) {

    init {
        onPreferenceClickListener = OnPreferenceClickListener {
            if (key == "bc.pronouns") editPronouns() else editDisplayName()
            true
        }
    }

    private fun editDisplayName() {
        AccountApi.request("GET", "/users/@me", null, { me ->
            val current = if (me.isNull("global_name")) "" else me.optString("global_name")
            showEditor("Display Name", current, 32) { value ->
                // null resets the display name back to the username
                val body = JSONObject().put("global_name", value.ifEmpty { JSONObject.NULL })
                save("/users/@me", body, "Display name updated. Restart the app if the old name is still shown.")
            }
        }, ::showError)
    }

    private fun editPronouns() {
        val selfId = StoreUtils.getSelf().id
        AccountApi.request("GET", "/users/$selfId/profile", null, { profile ->
            val current = profile.optJSONObject("user_profile")?.optString("pronouns").orEmpty()
            showEditor("Pronouns", current, 40) { value ->
                save("/users/@me/profile", JSONObject().put("pronouns", value), "Pronouns updated.")
            }
        }, ::showError)
    }

    private fun showEditor(title: String, current: String, maxLength: Int, onSave: (String) -> Unit) {
        val input = DialogViews.singleLineEditText(context, "Leave empty to remove", current, maxLength)
        Dialogs.newBuilder(context)
            .setTitle(title)
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ -> onSave(input.text.toString().trim()) }
            .showSafely()
    }

    private fun save(path: String, body: JSONObject, success: String) {
        AccountApi.request("PATCH", path, body, {
            Dialogs.basicAlert(context, "Success", success)
        }, ::showError)
    }

    private fun showError(message: String) {
        Dialogs.basicAlert(context, "Error", message)
    }
}
