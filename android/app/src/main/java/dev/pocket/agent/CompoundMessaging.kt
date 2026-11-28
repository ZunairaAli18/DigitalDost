package dev.pocket.agent

import android.app.AlertDialog
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * CompoundMessaging provides Cupertino / Telegram styling for chat messages,
 * modeled directly after 6xingyv/compound:
 * - Continuous curved tails and grouped bubbles (BubbleContinuousShape)
 * - Bot avatars alongside incoming messages
 * - Message timestamps
 * - Cupertino floating reaction bar (👍, ❤️, 🔥, 😂, 💡, 👏) on tap / long press
 * - Cupertino reply preview quoting
 * - Cupertino glass '+' attachment menu & pill composer
 */
object CompoundMessaging {

    fun interface ReplyCallback {
        fun onReply(author: String, snippet: String)
    }

    fun interface ActionCallback {
        fun run()
    }

    fun interface PromptCallback {
        fun onSelect(prompt: String)
    }

    private val timeFormat = SimpleDateFormat("h:mm a", Locale.getDefault())

    private fun dp(context: Context, value: Int): Int {
        val density = context.resources.displayMetrics.density
        return (value * density + 0.5f).toInt()
    }

    /**
     * Renders a Cupertino message bubble row into the thread container.
     */
    @JvmStatic
    fun renderBubble(
        activity: BotsActivity,
        thread: LinearLayout,
        text: String,
        isUser: Boolean,
        isFirstInGroup: Boolean,
        isLastInGroup: Boolean,
        botName: String,
        botAvatar: String,
        botAccent: String,
        markdown: ChatMarkdown,
        timestamp: Long,
        onReply: ReplyCallback
    ) {
        val ctx = activity
        val isDark = AgentStyle.dark

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (isUser) Gravity.RIGHT or Gravity.BOTTOM else Gravity.LEFT or Gravity.BOTTOM
            val startPad = if (isUser) dp(ctx, 56) else dp(ctx, 10)
            val endPad = if (isUser) dp(ctx, 10) else dp(ctx, 56)
            val topPad = if (isFirstInGroup) dp(ctx, 6) else dp(ctx, 2)
            val bottomPad = if (isLastInGroup) dp(ctx, 8) else dp(ctx, 2)
            setPadding(startPad, topPad, endPad, bottomPad)
        }

        // Incoming Dost Amber Speech-Bubble Mascot Avatar (bottom-left on last message of cluster)
        if (!isUser) {
            val avatarSlot = FrameLayout(ctx)
            val avatarSize = dp(ctx, 34)
            if (isLastInGroup) {
                val mascotView = View(ctx).apply {
                    background = MascotDrawable(avatarSize)
                    contentDescription = "Dost mascot"
                }
                avatarSlot.addView(mascotView, FrameLayout.LayoutParams(avatarSize, avatarSize))
            }
            val lpAvatar = LinearLayout.LayoutParams(avatarSize, avatarSize).apply {
                rightMargin = dp(ctx, 8)
                gravity = Gravity.BOTTOM
            }
            row.addView(avatarSlot, lpAvatar)
        }

        // Bubble Content Column
        val contentCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (isUser) Gravity.RIGHT else Gravity.LEFT
        }

        // Bubble Container Frame
        val bubbleFrame = FrameLayout(ctx).apply {
            isClickable = true
            isFocusable = true
        }

        // Background Drawable with Cupertino curve & tail
        val primaryColor = if (isUser) {
            0xFF007AFF.toInt() // Cupertino Telegram blue
        } else {
            if (isDark) 0xFF242429.toInt() else 0xFFE9E9EB.toInt()
        }
        val secondaryColor = if (isUser) 0xFF0062D6.toInt() else primaryColor

        bubbleFrame.background = CupertinoChatBubbleDrawable(
            isOutgoing = isUser,
            hasTail = isLastInGroup,
            primaryColor = primaryColor,
            secondaryColor = secondaryColor,
            cornerRadiusPx = dp(ctx, 18).toFloat()
        )

        // Inside the bubble
        val bubbleLayout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val bPad = if (isLastInGroup) dp(ctx, 10) else dp(ctx, 8)
            setPadding(dp(ctx, 14), dp(ctx, 8), dp(ctx, 14), bPad)
        }

        // Message text
        val messageText = TextView(ctx).apply {
            letterSpacing = -0.04f
            textSize = AgentStyle.scaled(15f)
            typeface = AgentStyle.font(ctx)
            if (isUser) {
                setTextColor(0xFFFFFFFF.toInt())
                this.text = text
            } else {
                setTextColor(if (isDark) 0xFFF4F4F5.toInt() else 0xFF18181B.toInt())
                markdown.set(this, text)
            }
        }
        if (isUser || !ChatCards.render(activity, bubbleLayout, text, markdown)) bubbleLayout.addView(messageText)

        // Bottom metadata row: Timestamp
        val metaRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.RIGHT or Gravity.CENTER_VERTICAL
            setPadding(0, dp(ctx, 2), 0, 0)
        }

        val timeView = TextView(ctx).apply {
                letterSpacing = -0.06f
                typeface = AgentStyle.font(ctx)
            typeface = AgentStyle.font(ctx)
            this.text = timeFormat.format(Date(timestamp))
            textSize = 10f
            if (isUser) {
                setTextColor(0xAAFFFFFF.toInt())
            } else {
                setTextColor(if (isDark) 0x88A1A1AA.toInt() else 0x8871717A.toInt())
            }
        }
        metaRow.addView(timeView)

        bubbleLayout.addView(metaRow)
        bubbleFrame.addView(bubbleLayout)

        // Reaction Bar on click or long press
        val showReactionBar = View.OnClickListener {
            showCupertinoPopup(activity, bubbleFrame, text, isUser, onReply)
        }
        val showReactionLong = View.OnLongClickListener {
            showCupertinoPopup(activity, bubbleFrame, text, isUser, onReply)
            true
        }
        bubbleFrame.setOnClickListener(showReactionBar)
        bubbleFrame.setOnLongClickListener(showReactionLong)
        bubbleLayout.setOnClickListener(showReactionBar)
        bubbleLayout.setOnLongClickListener(showReactionLong)
        messageText.setOnClickListener(showReactionBar)
        messageText.setOnLongClickListener(showReactionLong)

        contentCol.addView(bubbleFrame)
        row.addView(contentCol, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        thread.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    /**
     * Displays a Cupertino Telegram style floating reaction bar for the tapped bubble.
     */
    private fun showCupertinoPopup(
        activity: BotsActivity,
        anchor: View,
        text: String,
        isUser: Boolean,
        onReply: ReplyCallback
    ) {
        val ctx = activity
        val isDark = AgentStyle.dark

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val bg = GradientDrawable().apply {
                cornerRadius = dp(ctx, 24).toFloat()
                setColor(if (isDark) 0xF01C1C1E.toInt() else 0xF8FFFFFF.toInt())
                setStroke(dp(ctx, 1), if (isDark) 0x33FFFFFF.toInt() else 0x1A000000.toInt())
            }
            background = bg
            setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12))
            elevation = dp(ctx, 16).toFloat()
        }

        // Emoji Reaction Row (👍, ❤️, 🔥, 😂, 💡, 👏)
        val emojiRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(ctx, 4), 0, dp(ctx, 10))
        }

        val emojis = arrayOf("👍", "❤️", "🔥", "😂", "💡", "👏")
        for (emoji in emojis) {
            val emojiBtn = TextView(ctx).apply {
                letterSpacing = -0.06f
                typeface = AgentStyle.font(ctx)
                this.text = emoji
                textSize = 26f
                setPadding(dp(ctx, 8), dp(ctx, 4), dp(ctx, 8), dp(ctx, 4))
                isClickable = true
                setOnClickListener {
                    Toast.makeText(ctx, "Reacted $emoji", Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                }
            }
            emojiRow.addView(emojiBtn)
        }
        card.addView(emojiRow)

        val divider = View(ctx).apply {
            setBackgroundColor(if (isDark) 0x22FFFFFF.toInt() else 0x15000000.toInt())
        }
        card.addView(divider, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(ctx, 1)))

        // Actions Row (Reply, Copy)
        val actionRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(ctx, 10), 0, dp(ctx, 4))
        }

        val btnReply = TextView(ctx).apply {
                letterSpacing = -0.06f
                typeface = AgentStyle.font(ctx)
            this.text = "↩  Reply"
            textSize = 14f
            typeface = Typeface.create(AgentStyle.font(ctx), Typeface.BOLD)
            setTextColor(0xFF007AFF.toInt())
            setPadding(dp(ctx, 16), dp(ctx, 8), dp(ctx, 16), dp(ctx, 8))
            isClickable = true
            setOnClickListener {
                dialog.dismiss()
                onReply.onReply(if (isUser) "You" else "Bot", text)
            }
        }
        actionRow.addView(btnReply)

        val btnCopy = TextView(ctx).apply {
                letterSpacing = -0.06f
                typeface = AgentStyle.font(ctx)
            this.text = "📋  Copy"
            textSize = 14f
            typeface = Typeface.create(AgentStyle.font(ctx), Typeface.BOLD)
            setTextColor(if (isDark) 0xFFD4D4D8.toInt() else 0xFF3F3F46.toInt())
            setPadding(dp(ctx, 16), dp(ctx, 8), dp(ctx, 16), dp(ctx, 8))
            isClickable = true
            setOnClickListener {
                val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Message", text))
                Toast.makeText(ctx, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        actionRow.addView(btnCopy)
        card.addView(actionRow)

        dialog.setContentView(card)
        dialog.window?.let { win ->
            win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            win.setDimAmount(0.35f)
            win.setLayout(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            win.setGravity(Gravity.CENTER)
        }
        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
    }

    /**
     * Displays an app-styled obsidian/porcelain glass modal sheet matching PockoBots UI/UX
     * for attaching an image, taking a photo, or choosing example requests.
     */
    @JvmStatic
    fun showAttachmentSheet(
        activity: BotsActivity,
        onAttachImage: ActionCallback,
        onTakeImage: ActionCallback,
        onQuickPrompt: PromptCallback,
        onClearChat: ActionCallback
    ) {
        val ctx = activity
        val isDark = AgentStyle.dark
        val dialog = Dialog(ctx)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = AgentStyle.surface(ctx, if (isDark) 0xF518181B.toInt() else 0xFAFFFFFF.toInt(), 24, true)
            setPadding(dp(ctx, 18), dp(ctx, 18), dp(ctx, 18), dp(ctx, 14))
            elevation = dp(ctx, 16).toFloat()
        }

        val heading = TextView(ctx).apply {
            text = "Add to Dost"
            textSize = AgentStyle.scaled(18f)
            typeface = Typeface.create(AgentStyle.font(ctx), Typeface.BOLD)
            letterSpacing = -0.04f
            setTextColor(AgentStyle.TEXT)
            setPadding(dp(ctx, 4), 0, dp(ctx, 4), dp(ctx, 12))
        }
        card.addView(heading)

        fun addSheetOption(label: String, subtitle: String, primary: Boolean, action: () -> Unit) {
            val btn = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                isClickable = true
                isFocusable = true
                minimumHeight = dp(ctx, 54)
                setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12))
                background = AgentStyle.surface(
                    ctx,
                    if (primary) AgentStyle.BLUE else (if (isDark) 0xFF27272A.toInt() else 0xFFF1F5F9.toInt()),
                    16,
                    !primary
                )
                setOnClickListener {
                    dialog.dismiss()
                    action()
                }
            }
            val titleView = TextView(ctx).apply {
                text = label
                textSize = AgentStyle.scaled(15f)
                typeface = Typeface.create(AgentStyle.font(ctx), Typeface.BOLD)
                letterSpacing = -0.04f
                setTextColor(if (primary) Color.WHITE else AgentStyle.TEXT)
            }
            btn.addView(titleView)
            if (subtitle.isNotEmpty()) {
                val subView = TextView(ctx).apply {
                    text = subtitle
                    textSize = AgentStyle.scaled(12f)
                    typeface = AgentStyle.font(ctx)
                    letterSpacing = -0.03f
                    setTextColor(if (primary) 0xDDFFFFFF.toInt() else AgentStyle.MUTED)
                }
                btn.addView(subView)
            }
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(ctx, 8)
            }
            card.addView(btn, lp)
        }

        addSheetOption("Attach image", "Choose a screenshot or photo from your phone", true) { onAttachImage.run() }
        addSheetOption("Take image", "Use your camera to capture what is in front of you", false) { onTakeImage.run() }
        addSheetOption("Example requests", "Try English & Roman Urdu commands", false) { showQuickPromptDialog(activity, onQuickPrompt) }
        addSheetOption("Copy conversation", "", false) { activity.copyConversation() }
        addSheetOption("Clear messages", "", false) { onClearChat.run() }

        val cancel = TextView(ctx).apply {
            text = "Cancel"
            textSize = AgentStyle.scaled(14f)
            typeface = Typeface.create(AgentStyle.font(ctx), Typeface.BOLD)
            setTextColor(AgentStyle.MUTED)
            gravity = Gravity.CENTER
            minimumHeight = dp(ctx, 48)
            isClickable = true
            isFocusable = true
            setOnClickListener { dialog.dismiss() }
        }
        card.addView(cancel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        dialog.setContentView(card)
        dialog.window?.let { win ->
            win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            win.setDimAmount(0.45f)
            win.setLayout((ctx.resources.displayMetrics.widthPixels * 0.90).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            win.setGravity(Gravity.BOTTOM)
        }
        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
    }

    private fun showQuickPromptDialog(activity: BotsActivity, onSelect: PromptCallback) {
        val prompts = arrayOf(
            "YouTube kholo phir cats search karo",
            "Mujhe next week subah ki appointment chahiye.",
            "Ammi ko call karo",
            "screen parho",
            "open Settings",
            "help"
        )
        AlertDialog.Builder(activity)
            .setTitle("Example Requests")
            .setItems(prompts) { _, which ->
                onSelect.onSelect(prompts[which])
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
