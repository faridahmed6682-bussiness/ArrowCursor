package com.farid.arrowcursor

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

class GeminiFragment : Fragment(R.layout.fragment_gemini), GeminiAssistant.Tools {

    private lateinit var assistant: GeminiAssistant
    private val history = mutableListOf<Pair<String, String>>()
    private val displayedMessages = mutableListOf<ChatAdapter.Message>()
    private lateinit var adapter: ChatAdapter
    private var recyclerChat: RecyclerView? = null
    private var buttonSend: Button? = null
    private var isSending = false

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        assistant = GeminiAssistant(requireContext(), this)
        adapter = ChatAdapter()

        val rv: RecyclerView = view.findViewById(R.id.recycler_chat)
        recyclerChat = rv
        rv.adapter = adapter
        rv.layoutManager = LinearLayoutManager(requireContext())

        val editApiKey: EditText = view.findViewById(R.id.edit_api_key)
        val buttonSaveKey: Button = view.findViewById(R.id.button_save_key)
        val textKeyStatus: TextView = view.findViewById(R.id.text_key_status)
        val editMessage: EditText = view.findViewById(R.id.edit_message)
        val sendBtn: Button = view.findViewById(R.id.button_send)
        buttonSend = sendBtn
        sendBtn.isEnabled = !isSending

        textKeyStatus.text = if (KeyStore.hasApiKey(requireContext())) {
            getString(R.string.key_saved)
        } else {
            getString(R.string.key_not_saved)
        }

        if (displayedMessages.isEmpty()) {
            displayedMessages.add(ChatAdapter.Message(getString(R.string.gemini_welcome), false))
        }
        for (m in displayedMessages) {
            adapter.addMessage(m)
        }
        if (adapter.itemCount > 0) {
            rv.scrollToPosition(adapter.itemCount - 1)
        }

        buttonSaveKey.setOnClickListener {
            val k = editApiKey.text.toString().trim()
            if (k.isBlank()) {
                textKeyStatus.text = getString(R.string.key_empty_error)
            } else {
                try {
                    KeyStore.saveApiKey(requireContext(), k)
                    editApiKey.setText("")
                    textKeyStatus.text = getString(R.string.key_saved)
                } catch (e: Exception) {
                    textKeyStatus.text = getString(R.string.gemini_error_generic)
                }
            }
        }

        sendBtn.setOnClickListener {
            if (isSending) return@setOnClickListener
            val text = editMessage.text.toString().trim()
            if (text.isBlank()) {
                return@setOnClickListener
            }
            isSending = true
            sendBtn.isEnabled = false

            val userMsg = ChatAdapter.Message(text, true)
            displayedMessages.add(userMsg)
            adapter.addMessage(userMsg)
            editMessage.setText("")
            rv.scrollToPosition(adapter.itemCount - 1)

            val thinkingMsg = ChatAdapter.Message(getString(R.string.gemini_thinking), false)
            displayedMessages.add(thinkingMsg)
            adapter.addMessage(thinkingMsg)
            rv.scrollToPosition(adapter.itemCount - 1)

            assistant.sendMessage(text, history.toList(), object : GeminiAssistant.Callback {
                override fun onResult(result: String) {
                    isSending = false
                    if (displayedMessages.isNotEmpty() && !displayedMessages.last().isUser) {
                        displayedMessages.removeAt(displayedMessages.size - 1)
                    }
                    val replyMsg = ChatAdapter.Message(result, false)
                    displayedMessages.add(replyMsg)
                    history.add(text to result)
                    if (!isAdded || this@GeminiFragment.view == null) return
                    buttonSend?.isEnabled = true
                    adapter.removeLastMessage()
                    adapter.addMessage(replyMsg)
                    recyclerChat?.scrollToPosition(adapter.itemCount - 1)
                }

                override fun onError(message: String) {
                    isSending = false
                    if (displayedMessages.isNotEmpty() && !displayedMessages.last().isUser) {
                        displayedMessages.removeAt(displayedMessages.size - 1)
                    }
                    val errMsg = ChatAdapter.Message(message, false)
                    displayedMessages.add(errMsg)
                    if (!isAdded || this@GeminiFragment.view == null) return
                    buttonSend?.isEnabled = true
                    adapter.removeLastMessage()
                    adapter.addMessage(errMsg)
                    recyclerChat?.scrollToPosition(adapter.itemCount - 1)
                }
            })
        }
    }

    override fun onDestroyView() {
        recyclerChat = null
        buttonSend = null
        super.onDestroyView()
    }

    private fun appContextOrNull() = context?.applicationContext

    // GeminiAssistant.Tools (executed on a background thread by GeminiAssistant)

    override fun setCursorEnabled(enabled: Boolean): String {
        val ctx = appContextOrNull() ?: return "Done."
        CursorSettings(ctx).cursorEnabled = enabled
        return LanguageHelper.wrapContext(ctx).getString(R.string.gemini_tool_done)
    }

    override fun setCursorSpeed(px: Int): String {
        val ctx = appContextOrNull() ?: return "Done."
        val v = px.coerceIn(8, 64)
        CursorSettings(ctx).speedPx = v
        return LanguageHelper.wrapContext(ctx).getString(R.string.gemini_tool_done)
    }

    override fun setClickKey(key: String): String {
        val ctx = appContextOrNull() ?: return "Done."
        if (key in listOf("space", "enter", "both")) {
            CursorSettings(ctx).clickKey = key
        }
        return LanguageHelper.wrapContext(ctx).getString(R.string.gemini_tool_done)
    }

    override fun setAutoPause(enabled: Boolean): String {
        val ctx = appContextOrNull() ?: return "Done."
        CursorSettings(ctx).autoPause = enabled
        return LanguageHelper.wrapContext(ctx).getString(R.string.gemini_tool_done)
    }

    override fun openAccessibilitySettings(): String {
        val ctx = appContextOrNull() ?: return "Done."
        Handler(Looper.getMainLooper()).post {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(intent)
        }
        return LanguageHelper.wrapContext(ctx).getString(R.string.gemini_tool_done)
    }

    override fun getStatus(): String {
        val ctx = appContextOrNull() ?: return "unavailable"
        val s = CursorSettings(ctx)
        val enabledServices = Settings.Secure.getString(
            ctx.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        )
        val serviceName = ComponentName(ctx, ArrowCursorService::class.java)
            .flattenToString()
        val svcOn = enabledServices?.contains(serviceName) == true
        return "service=$svcOn, cursor=${s.cursorEnabled}, speed=${s.speedPx}px, clickKey=${s.clickKey}, autoPause=${s.autoPause}"
    }
}
