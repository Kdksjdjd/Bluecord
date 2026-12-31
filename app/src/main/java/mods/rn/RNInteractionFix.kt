package mods.rn

import com.discord.api.commands.ApplicationCommand
import com.discord.api.commands.ApplicationCommandPermissionType
import com.discord.api.commands.GuildApplicationCommands
import com.discord.restapi.RequiredHeadersInterceptor
import com.discord.restapi.RestAPIParams
import com.discord.utilities.rest.RestAPI
import com.google.gson.Gson
import j0.n.c
import mods.extensions.OkHttpClientBuilder
import mods.extensions.RequestBuilder
import mods.extensions.addInterceptor
import mods.extensions.build
import mods.extensions.code
import mods.extensions.get
import mods.extensions.isSuccessful
import mods.extensions.json
import mods.extensions.newCall
import mods.extensions.post
import mods.extensions.setHeader
import mods.extensions.string
import mods.extensions.toRequestBody
import mods.extensions.url
import mods.DiscordTools
import mods.utils.LogUtils
import mods.utils.StoreUtils
import org.json.JSONArray
import org.json.JSONObject
import rx.Observable
import rx.subjects.BehaviorSubject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

object RNInteractionFix {

    private val TAG = RNInteractionFix::class.java.simpleName

    private val client = OkHttpClientBuilder().addInterceptor { chain ->
        RequiredHeadersInterceptor(RestAPI.AppHeadersProvider.INSTANCE).intercept(chain)
    }.build()

    // This will be replaced with Discords GSON when
    // RestAPIBuilder;->buildApi(Lf0/x;Ljava/lang/Class;Ljava/lang/String;ZZLjava/lang/String;)Ljava/lang/Object;
    // is called (which is always run before this class is used)
    @JvmField
    var GSON = Gson()

    private const val API = "https://discord.com/api/v9"
    private const val USER_INDEX = "$API/users/@me/application-command-index"

    private val guildCache = hashMapOf<Long, GuildSlashCache>()

    /** Untouched command JSON by command ID, echoed back when the command is executed */
    private val rawCommands = ConcurrentHashMap<String, String>()

    private data class GuildSlashCache(
        private val expiresAt: Long,
        val commands: AtomicReference<GuildApplicationCommands> = AtomicReference(null),
        val nonces: CopyOnWriteArrayList<String> = CopyOnWriteArrayList()
    ) {
        val isExpired: Boolean
            get() = System.currentTimeMillis() > expiresAt
    }

    private class CommandIndex {
        val applications = linkedMapOf<String, JSONObject>()
        val commands = linkedMapOf<String, JSONObject>()
    }

    /**
     * Called by StoreGatewayConnection;->requestApplicationCommands.
     * Answers through REST instead of waiting for the gateway to reply.
     */
    @JvmStatic
    fun onRequestCommands(observable: c, guildId: Long, nonce: String): Boolean {
        if (guildId <= 0) return false
        // Posted so the caller can register the nonce before a cached reply arrives
        DiscordTools.HANDLER.post { updateGuildSlashCommands(guildId, nonce, observable) }
        return true
    }

    @JvmStatic
    fun updateFromGatewaySocket(obj: Any, observable: c) {
        val commands = obj as? GuildApplicationCommands
        if (commands == null) {
            LogUtils.log(TAG, "wtf: " + obj.javaClass.name)
            return
        }

        LogUtils.log(TAG, "commands (socket): ${GSON.m(obj)}")

        val guildId = commands.guildId
        if (guildId > 0) {
            updateGuildSlashCommands(guildId, commands.nonce, observable)
        } else {
            observable.onNext(obj)
        }
    }

    private fun getString(url: String): String {
        val response = client.newCall(RequestBuilder().get(url).build()).execute()
        val body = response.string()
        if (!response.isSuccessful) {
            val message = runCatching { JSONObject(body).getString("message") }.getOrNull()
            throw IOException("HTTP ${response.code}: ${message ?: "unknown error"}")
        }
        return body
    }

    /** Merges a command index into [into]. Only slash commands (type 1) are kept. */
    private fun addIndex(url: String, into: CommandIndex) {
        val json = JSONObject(getString(url))

        val applications = json.optJSONArray("applications") ?: JSONArray()
        for (i in 0 until applications.length()) {
            val app = applications.getJSONObject(i)
            into.applications[app.getString("id")] = app
        }

        val commands = json.optJSONArray("application_commands") ?: JSONArray()
        for (i in 0 until commands.length()) {
            val command = commands.getJSONObject(i)
            if (command.optInt("type", 1) != 1) continue
            val id = command.getString("id")
            rawCommands[id] = command.toString()
            into.commands[id] = command
        }
    }

    /** User installed apps. A failure here must not hide the guild / DM commands */
    private fun addUserIndex(into: CommandIndex) {
        runCatching { addIndex(USER_INDEX, into) }
            .onFailure { LogUtils.log(TAG, "user command index: ${it.message}") }
    }

    // Transform it so the fields can be read in reflectively by Gson
    private fun toStoreApplications(index: CommandIndex): JSONArray {
        val ret = JSONArray()
        for ((id, app) in index.applications) {
            val bot = app.optJSONObject("bot") ?: JSONObject()
            val count = index.commands.values.count { it.optString("application_id") == id }
            app.put("publicFlags", bot.optInt("public_flags"))
            app.put("globalName", bot.optString("global_name"))
            app.put("accentColor", bot.optString("accent_color"))
            app.put("avatarDecorationData", bot.optJSONObject("avatar_decoration_data"))
            app.put("bannerColor", bot.optString("banner_color"))
            app.put("command_count", count)
            app.put("commandCount", count)
            ret.put(app)
        }
        return ret
    }

    private fun toStoreCommands(commands: Collection<JSONObject>): JSONArray {
        val ret = JSONArray()
        for (original in commands) {
            val command = JSONObject(original.toString())
            command.put("applicationId", command.optString("application_id"))
            command.put("defaultMemberPermissions", command.optString("default_member_permissions"))
            command.put("integrationTypes", command.optJSONArray("integration_types"))
            command.put("permissions", toPermissionList(command.optJSONObject("permissions")))
            ret.put(command)
        }
        return ret
    }

    /** The old models have no channel permissions, so only roles and users are kept */
    private fun toPermissionList(permissions: JSONObject?): JSONArray {
        val ret = JSONArray()
        if (permissions == null) return ret

        fun add(id: String, allowed: Boolean, type: ApplicationCommandPermissionType) {
            val longId = id.toLongOrNull() ?: return
            ret.put(JSONObject().apply {
                put("id", longId)
                put("permission", allowed)
                put("type", type.ordinal)
            })
        }

        permissions.optJSONObject("roles")?.let { roles ->
            for (key in roles.keys()) add(key, roles.optBoolean(key), ApplicationCommandPermissionType.ROLE)
        }
        val user = permissions.opt("user")
        if (user is Boolean) {
            add(StoreUtils.getSelf().id.toString(), user, ApplicationCommandPermissionType.USER)
        } else if (user is JSONObject) {
            for (key in user.keys()) add(key, user.optBoolean(key), ApplicationCommandPermissionType.USER)
        }
        return ret
    }

    private fun updateGuildSlashCommands(
        guildId: Long,
        nonce: String,
        observable: c
    ) {
        val cache: GuildSlashCache

        synchronized(guildCache) {
            var tmp = guildCache[guildId]
            if (tmp != null && !tmp.isExpired) {
                val cmds = tmp.commands.get()
                if (cmds != null) {
                    val fixed = GSON.f(JSONObject(GSON.m(cmds)).put("nonce", nonce).toString(), GuildApplicationCommands::class.java)
                    observable.onNext(fixed)
                } else {
                    tmp.nonces.add(nonce)
                }
                return
            } else {
                tmp = GuildSlashCache(expiresAt = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(10))
                tmp.nonces.add(nonce)
                guildCache[guildId] = tmp
                cache = tmp
            }
        }

        thread {
            try {
                val index = CommandIndex()
                addIndex("$API/guilds/$guildId/application-command-index", index)
                addUserIndex(index)

                val applications = toStoreApplications(index)
                val commands = toStoreCommands(index.commands.values)

                synchronized(guildCache) {
                    for (n in cache.nonces) {
                        val newJson = JSONObject().apply {
                            put("applications", applications)
                            put("application_commands", commands)
                            put("guild_id", guildId)
                            put("updated_at", System.currentTimeMillis())
                            put("nonce", n)
                        }
                        val guildAppCommands = GSON.f(newJson.toString(), GuildApplicationCommands::class.java)
                        cache.commands.set(guildAppCommands)
                        observable.onNext(guildAppCommands)
                    }
                    cache.nonces.clear()
                }
            } catch (e: Throwable) {
                synchronized(guildCache) {
                    guildCache.remove(guildId)
                }
                LogUtils.log(TAG, "updateGuildSlashCommands: ${e.message}")
            }
        }
    }

    /**
     * Called by RestAPI;->getApplicationCommands.
     * Returns null outside of DMs, so the original request is used.
     */
    @JvmStatic
    fun getDmApplicationCommands(botId: Long): Observable<List<ApplicationCommand>>? {
        val channelId = StoreUtils.getCurrentChannelId() ?: return null
        val channel = StoreUtils.getChannelById(channelId) ?: return null
        if (!StoreUtils.isChannelDm(channel)) return null

        val observable = BehaviorSubject.k0<List<ApplicationCommand>>()
        thread {
            try {
                val index = CommandIndex()
                addIndex("$API/channels/$channelId/application-command-index", index)
                addUserIndex(index)

                val id = botId.toString()
                val commands = index.commands.values.filter {
                    val appId = it.optString("application_id")
                    appId == id || index.applications[appId]?.optJSONObject("bot")?.optString("id") == id
                }
                val parsed = GSON.f(toStoreCommands(commands).toString(), Array<ApplicationCommand>::class.java)
                observable.onNext(parsed.toList())
                observable.onCompleted()
            } catch (e: Throwable) {
                observable.onError(e)
            }
        }
        return observable
    }

    private fun findCommand(
        commandId: String,
        applicationId: String,
        guildId: String?,
        channelId: String?
    ): JSONObject? {
        rawCommands[commandId]?.let { return JSONObject(it) }

        val index = CommandIndex()
        val url = if (guildId != null) {
            "$API/guilds/$guildId/application-command-index"
        } else {
            "$API/channels/$channelId/application-command-index"
        }
        runCatching { addIndex(url, index) }
        addUserIndex(index)
        index.commands[commandId]?.let { return it }

        val global = JSONArray(getString("$API/applications/$applicationId/commands"))
        for (i in 0 until global.length()) {
            val command = global.getJSONObject(i)
            if (command.getString("id") == commandId) return command
        }
        return null
    }

    @JvmStatic
    fun patchSendApplicationCommand(command: RestAPIParams.ApplicationCommand): Observable<Void> {
        val observable = BehaviorSubject.k0<Void>()

        thread {
            try {
                val json = JSONObject(GSON.m(command))
                val guildId = json.firstString("guild_id", "guildId")
                val channelId = json.firstString("channel_id", "channelId")
                val commandJson = findCommand(command.data.id, command.applicationId, guildId, channelId)
                    ?: throw IOException("could not find id for command")
                sendInteraction(observable, json, commandJson)
            } catch (e: Throwable) {
                LogUtils.log(TAG, "failed: ${e.message}")
                observable.onError(e)
            }
        }
        return observable
    }

    private fun JSONObject.firstString(vararg keys: String): String? =
        keys.firstOrNull { has(it) && !isNull(it) }?.let { getString(it) }

    @Suppress("NULLABILITY_MISMATCH_BASED_ON_JAVA_ANNOTATIONS")
    private fun sendInteraction(
        observable: BehaviorSubject<Void>,
        json: JSONObject,
        commandJson: JSONObject
    ) {
        val data = json.getJSONObject("data").apply {
            put("type", commandJson.optInt("type", 1))
            put("version", commandJson.optString("version"))
            if (commandJson.has("guild_id")) put("guild_id", commandJson.optString("guild_id"))
            put("application_command", commandJson)
        }

        val fixedJson = JSONObject().apply {
            put("type", 2) // APPLICATION_COMMAND
            put("application_id", json.firstString("application_id", "applicationId"))
            put("guild_id", json.firstString("guild_id", "guildId"))
            put("channel_id", json.firstString("channel_id", "channelId"))
            put("session_id", json.firstString("session_id", "sessionId"))
            put("data", data)
            put("nonce", json.optString("nonce"))
            put("analytics_location", "slash_ui")
        }.toString()

        var boundary = UUID.randomUUID().toString()
        while (boundary in fixedJson) {
            // Prevent collisions
            boundary = UUID.randomUUID().toString()
        }

        val contentType = "multipart/form-data; boundary=$boundary"
        val payload = "--$boundary\r\n" +
                "Content-Disposition: form-data; name=\"payload_json\"\r\n\r\n" +
                fixedJson + "\r\n--$boundary--\r\n"

        val response = client.newCall(RequestBuilder().apply {
            url("$API/interactions")
            setHeader("Content-Type", contentType)
            post(payload.toRequestBody())
        }.build()).execute()

        if (!response.isSuccessful) {
            val message = runCatching { response.json().getString("message") }.getOrNull() ?: "unknown error"
            throw IOException("HTTP ${response.code}: $message")
        }
        observable.onNext(null)
        observable.onCompleted()
    }
}
