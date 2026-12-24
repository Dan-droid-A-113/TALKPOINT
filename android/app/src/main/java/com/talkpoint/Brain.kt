package com.talkpoint

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.tool

/**
 * A language model that runs on the phone through Google's LiteRT-LM: Talkpoint's own small one
 * (FunctionGemma 270M), or any other .litertlm model the person chose.
 *
 * It never acts by itself: given what the user said and the list of actions Talkpoint allows,
 * it only proposes ONE action with its arguments. Talkpoint checks it and carries it out.
 *
 * Loading takes several seconds and every call blocks, so use it from one background thread only.
 */
class Brain(modelPath: String, cacheDir: String, system: String, actions: List<OpenApiTool>, own: Boolean, private val limitMs: Long) : AutoCloseable {

    /** The action the model chose, e.g. name "open_app", args {app=WhatsApp}. */
    class Call(@JvmField val name: String, @JvmField val args: Map<String, Any?>)

    /** The CPU: on this phone the graphics chip took 37 s and returned garbage for this model. */
    @JvmField val backendName: String = "CPU"

    fun limit(): Long = limitMs

    private val engine = Engine(
        EngineConfig(modelPath = modelPath, backend = Backend.CPU(), maxNumTokens = if (own) 1024 else 2048, cacheDir = cacheDir)
    ).also { it.initialize() }

    private val config = ConversationConfig(
        systemInstruction = Contents.of(system),
        tools = actions.map { tool(it) },
        // Greedy decoding: the same words always give the same action.
        samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 1.0, seed = 0),
        automaticToolCalling = false,
    )

    /** Qwen 3 thinks out loud first unless it's told not to, which takes far too long here. */
    private val tail = if (modelPath.substringAfterLast('/').contains("qwen3", ignoreCase = true)) " /no_think" else ""

    private val clock = java.util.concurrent.Executors.newSingleThreadScheduledExecutor()

    /** A conversation made ahead of time, so the next answer starts sooner. */
    private var warm: Conversation? = null

    /** Text the model wrote, for the log. */
    @JvmField var lastText: String = ""

    /** Prepares the next conversation. Call on the model's thread when idle. */
    fun warmUp() {
        if (warm == null) warm = engine.createConversation(config)
    }

    fun ask(said: String): Call? {
        val conversation = warm ?: engine.createConversation(config)
        warm = null
        conversation.use { c ->
            // A small model sometimes goes round in circles. It's stopped, not waited for.
            val stop = clock.schedule({ try { c.cancelProcess() } catch (e: Throwable) {} }, limitMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            val reply = try { c.sendMessage(said + tail) } finally { stop.cancel(false) }
            lastText = reply.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
            reply.toolCalls.firstOrNull()?.let { return Call(it.name, it.arguments) }
            return parse(lastText)
        }
    }

    /** Plain writing, without the actions: for ultra mode's plans. [feature: ultra mode] */
    fun write(system: String?, text: String, ms: Long): String {
        val plain = if (system == null) ConversationConfig(samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 1.0, seed = 0))
            else ConversationConfig(systemInstruction = Contents.of(system), samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 1.0, seed = 0))
        // The engine has room for one conversation at a time.
        warm?.close()
        warm = null
        engine.createConversation(plain).use { c ->
            val stop = clock.schedule({ try { c.cancelProcess() } catch (e: Throwable) {} }, ms, java.util.concurrent.TimeUnit.MILLISECONDS)
            val reply = try { c.sendMessage(text + tail) } finally { stop.cancel(false) }
            return reply.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
        }
    }

    override fun close() {
        clock.shutdownNow()
        warm?.close()
        engine.close()
    }

    companion object {
        private val CALL = Regex("<start_function_call>\\s*call:([A-Za-z_]\\w*)\\{(.*?)\\}\\s*<end_function_call>", RegexOption.DOT_MATCHES_ALL)
        private val ARG = Regex("([A-Za-z_]\\w*):(?:<escape>(.*?)<escape>|([^,}]*))", RegexOption.DOT_MATCHES_ALL)

        /** Reads FunctionGemma's own call format, for runtimes that return it as plain text. */
        @JvmStatic
        fun parse(text: String): Call? {
            val m = CALL.find(text) ?: return json(text)
            val args = LinkedHashMap<String, Any?>()
            for (a in ARG.findAll(m.groupValues[2])) {
                val v = if (a.groups[2] != null) a.groupValues[2] else a.groupValues[3].trim()
                args[a.groupValues[1]] = v
            }
            return Call(m.groupValues[1], args)
        }

        /** Other models write a call as {"name": "open_app", "arguments": {"app": "Camera"}}. */
        private fun json(text: String): Call? {
            val from = text.indexOf('{'); val to = text.lastIndexOf('}')
            if (from < 0 || to <= from) return null
            return try {
                val o = org.json.JSONObject(text.substring(from, to + 1))
                val a = o.optJSONObject("arguments") ?: o.optJSONObject("parameters") ?: return null
                val args = LinkedHashMap<String, Any?>()
                for (k in a.keys()) args[k] = a.get(k)
                Call(o.getString("name"), args)
            } catch (e: org.json.JSONException) { null }
        }
    }
}
