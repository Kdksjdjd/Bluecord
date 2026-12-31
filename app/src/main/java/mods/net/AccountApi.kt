package mods.net

import mods.DiscordTools
import mods.extensions.*
import mods.rn.ReactNativeSpoof
import mods.utils.StoreUtils
import org.json.JSONObject

/** Authenticated calls to Discord's API. Callbacks run on the main thread. */
object AccountApi {

    fun request(
        method: String,
        path: String,
        body: JSONObject?,
        onSuccess: (JSONObject) -> Unit,
        onError: (String) -> Unit
    ) {
        val request = RequestBuilder().apply {
            url("https://discord.com/api/v9$path")
            headers(ReactNativeSpoof.makeHeaderMap(StoreUtils.getAuthToken()))
            if (body != null) setHeader("Content-Type", "application/json")
            method(method, body?.toRequestBody())
        }.build()

        Net.client.newCall(request).enqueue({ (_, response) ->
            val text = response.string()
            val json = runCatching { JSONObject(text) }.getOrNull() ?: JSONObject()
            if (response.isSuccessful) {
                DiscordTools.HANDLER.post { onSuccess(json) }
            } else {
                val error = describe(response.code, json)
                DiscordTools.HANDLER.post { onError(error) }
            }
        }, { (_, e) ->
            DiscordTools.HANDLER.post { onError(e.message ?: "Network error") }
        })
    }

    private fun describe(code: Int, json: JSONObject): String {
        if (json.has("captcha_key")) {
            return "Discord asked for a captcha. Make this change in the official app or website."
        }
        if (code == 429) {
            return "Too many attempts. Try again in ${json.optDouble("retry_after", 60.0).toInt()} seconds."
        }
        // Field errors look like {"errors":{"field":{"_errors":[{"message":"..."}]}}}
        val detail = Regex("\"message\":\\s*\"([^\"]+)\"")
            .find(json.optJSONObject("errors")?.toString().orEmpty())
            ?.groupValues?.get(1)
        return detail ?: json.optString("message").ifEmpty { "HTTP error $code" }
    }
}
