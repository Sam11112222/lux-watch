package com.luxwatch.gadget.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.background
import kotlinx.coroutines.launch
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.ExperimentalWearFoundationApi
import androidx.wear.compose.foundation.HierarchicalFocusCoordinator
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.rememberActiveFocusRequester
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.HorizontalPageIndicator
import androidx.wear.compose.material.ListHeader
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.PageIndicatorState
import androidx.wear.compose.material.Switch
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.ToggleChip
import com.luxwatch.gadget.ConversationLog
import com.luxwatch.gadget.avatar.AvatarArt
import com.luxwatch.gadget.avatar.AvatarMode
import kotlinx.coroutines.delay

/** Everything the talk page shows. */
data class TalkUi(
    val mode: AvatarMode,
    /** Short status under the avatar ("Tap to talk", "Listening…", an error…). */
    val prompt: String,
    /** Lux's reply (also in [chat]); null when there is none. */
    val reply: String?,
    /** Extra small lines (pairing / token notes) shown while unpaired. */
    val notes: List<String> = emptyList(),
    val isError: Boolean = false,
    /** This visit's conversation, oldest first; empty shows Lux large with the prompt. */
    val chat: List<ChatLine> = emptyList(),
    val backendLabel: String = "Muse",
)

/** A line of the talk page's chat: what you said, or Lux's reply ([from]: a message from Muse). */
data class ChatLine(val you: Boolean, val text: String, val from: String? = null)

/** Everything the settings page shows. */
data class SettingsUi(
    val paired: Boolean,
    val link: String,
    val tokenSet: Boolean,
    /** Changed since pairing: Muse uses it only after the watch pairs again. */
    val tokenNeedsRepair: Boolean = false,
    val haptics: Boolean,
    val version: String,
    val avatarName: String = "",
    /** Stay connected so Muse can send messages (watch.notify). */
    val museMessages: Boolean = false,
    val canChangeAvatar: Boolean = false,
    /** The watch's talks have their own chat in Muse. */
    val ownChat: Boolean = false,
    val customBackend: Boolean = false,
    val customSummary: String = "未配置",
)

class SettingsActions(
    val onReconnect: () -> Unit,
    val onHaptics: (Boolean) -> Unit,
    val onRepair: () -> Unit,
    /** Opens the token screen: sent from the phone's browser, or typed. */
    val onSetToken: () -> Unit = {},
    val onMuseMessages: (Boolean) -> Unit = {},
    /** Asks Muse to send its own avatar clips (avatar.set_clips). */
    val onGetAvatar: () -> Unit = {},
    /** Switches to the next avatar in the catalog. */
    val onNextAvatar: () -> Unit = {},
    val onOwnChat: (Boolean) -> Unit = {},
    val onToggleBackend: (Boolean) -> Unit = {},
    val onCustomSettings: () -> Unit = {},
)

/** Three pages, swiped horizontally: talk (default), history, settings. */
@OptIn(ExperimentalWearFoundationApi::class)
@Composable
fun LuxApp(
    talk: TalkUi,
    avatar: AvatarArt,
    settings: SettingsUi,
    actions: SettingsActions,
    level: () -> Float,
    happyAt: () -> Long,
    onTap: () -> Unit,
    /** A double tap on Lux (a live call); null when only single taps count, so they act at once. */
    onDoubleTap: (() -> Unit)? = null,
    /** Changes whenever the talk page should come to the front. */
    showTalk: Int = 0,
    history: List<ConversationLog.Entry> = emptyList(),
    onClearHistory: () -> Unit = {},
    onPageChanged: (Int) -> Unit = {},
    onTextInput: () -> Unit = {},
) {
    val pager = rememberPagerState(pageCount = { 3 })
    LaunchedEffect(pager) { snapshotFlow { pager.currentPage }.collect { onPageChanged(it) } }
    LaunchedEffect(showTalk) { if (showTalk > 0) pager.animateScrollToPage(0) }
    Box(Modifier.fillMaxSize()) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { page ->
            // The bezel goes to the page on screen.
            HierarchicalFocusCoordinator(requiresFocus = { pager.currentPage == page }) {
                when (page) {
                    0 -> TalkPage(talk, level, happyAt, onTap, avatar, onDoubleTap = onDoubleTap, onTextInput = onTextInput)
                    1 -> HistoryPage(history, onClearHistory)
                    else -> SettingsPage(settings, actions)
                }
            }
        }
        HorizontalPageIndicator(
            pageIndicatorState = pager.asIndicatorState(),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp),
        )
    }
}

private fun PagerState.asIndicatorState() = object : PageIndicatorState {
    override val pageOffset: Float get() = currentPageOffsetFraction
    override val selectedPage: Int get() = currentPage
    override val pageCount: Int get() = this@asIndicatorState.pageCount
}

@OptIn(ExperimentalWearFoundationApi::class)
@Composable
fun TalkPage(
    ui: TalkUi,
    level: () -> Float,
    happyAt: () -> Long,
    onTap: () -> Unit,
    avatar: AvatarArt,
    /** Hardware video for Lux's clips; screenshot tests turn it off (no GPU). */
    video: Boolean = true,
    onDoubleTap: (() -> Unit)? = null,
    onTextInput: () -> Unit = {},
) {
    // Battery: Lux moves only while it's doing something, or celebrating a reply.
    val lastHappy = happyAt()
    var celebrating by remember { mutableStateOf(false) }
    LaunchedEffect(lastHappy) {
        val left = CELEBRATE_MS - (android.os.SystemClock.elapsedRealtime() - lastHappy)
        if (lastHappy != 0L && left > 0) {
            celebrating = true
            delay(left)
        }
        celebrating = false
    }
    val animate = ui.mode in LIVELY || celebrating
    val chatting = ui.chat.isNotEmpty()
    val list = rememberScalingLazyListState()
    val scope = rememberCoroutineScope()
    // Follow the conversation as it grows, unless the user scrolled back a moment ago.
    var scrolledAt by remember { mutableStateOf(0L) }
    val lastText = ui.chat.lastOrNull()?.text?.length ?: 0
    LaunchedEffect(ui.chat.size, lastText) {
        if (chatting && android.os.SystemClock.elapsedRealtime() - scrolledAt > FOLLOW_AFTER_SCROLL_MS) {
            list.animateScrollToItem(ui.chat.size) // the last line (item 0 is Lux)
        }
    }
    val focus = rememberActiveFocusRequester()
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .pointerInput(onDoubleTap != null) {
                detectTapGestures(onDoubleTap = onDoubleTap?.let { call -> { call() } }, onTap = { onTap() })
            }
            .onRotaryScrollEvent { e ->
                if (chatting) {
                    scrolledAt = android.os.SystemClock.elapsedRealtime()
                    scope.launch { list.scrollBy(e.verticalScrollPixels) }
                }
                true
            }
            .focusRequester(focus)
            .focusable(),
        contentAlignment = Alignment.Center,
    ) {
        val accent = Color(avatar.accent(ui.mode))
        val side = minOf(maxWidth, maxHeight)
        if (chatting) {
            ScalingLazyColumn(
                state = list,
                modifier = Modifier.fillMaxSize(),
                autoCentering = null,
                // Inset from the round edge, more at the bottom where the circle narrows.
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    start = 22.dp, end = 22.dp, top = 18.dp, bottom = 48.dp,
                ),
            ) {
                item {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        BackendLabel(ui.backendLabel, accent)
                        AvatarView(
                            avatar, ui.mode, level, happyAt, Modifier.size(side * 0.3f),
                            animate = animate, video = video,
                        )
                        Prompt(ui, accent)
                    }
                }
                for (line in ui.chat) item { ChatBubble(line, accent) }
                item {
                    Chip(
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        label = { Text("文字输入") },
                        onClick = onTextInput,
                        colors = ChipDefaults.secondaryChipColors(),
                    )
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = 26.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                BackendLabel(ui.backendLabel, accent)
                val avatarSize = side * (if (ui.notes.isNotEmpty()) 0.4f else 0.52f)
                AvatarView(avatar, ui.mode, level, happyAt, Modifier.size(avatarSize), animate = animate, video = video)
                Spacer(Modifier.height(4.dp))
                Prompt(ui, accent)
                for (note in ui.notes) {
                    Text(
                        note,
                        style = MaterialTheme.typography.caption3,
                        color = MaterialTheme.colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Chip(
                    modifier = Modifier.padding(top = 8.dp),
                    label = { Text("文字输入") },
                    onClick = onTextInput,
                    colors = ChipDefaults.secondaryChipColors(),
                )
            }
        }
    }
}

@Composable
private fun BackendLabel(label: String, accent: Color) {
    Text(label, style = MaterialTheme.typography.caption3, color = accent,
        fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
}

@Composable
private fun Prompt(ui: TalkUi, accent: Color) {
    Text(
        ui.prompt,
        style = MaterialTheme.typography.caption1,
        color = if (ui.isError) accent else MaterialTheme.colors.onBackground,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

/** One line of the conversation: yours on the right, Lux's (or a message from Muse) on the left. */
@Composable
private fun ChatBubble(line: ChatLine, accent: Color) {
    Box(
        Modifier.fillMaxWidth().padding(start = if (line.you) 18.dp else 0.dp, end = if (line.you) 0.dp else 18.dp),
        contentAlignment = if (line.you) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Text(
            if (line.from != null) "${line.from}：${line.text}" else line.text,
            style = if (line.you) MaterialTheme.typography.caption2 else MaterialTheme.typography.caption1,
            color = if (line.you) MaterialTheme.colors.onSurfaceVariant else MaterialTheme.colors.onBackground,
            modifier = Modifier
                .background(
                    if (line.you) Color(0xFF26282C) else accent.copy(alpha = 0.22f),
                    androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                )
                .padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

/** States in which the avatar animates; otherwise it's a still frame. */
private val LIVELY = setOf(AvatarMode.LISTENING, AvatarMode.THINKING, AvatarMode.SPEAKING, AvatarMode.BOOT)

/** How long Lux stays animated after a reply or message. */
private const val CELEBRATE_MS = 8_000L

/** After the user scrolls the chat by hand, new text stops pulling it down for this long. */
private const val FOLLOW_AFTER_SCROLL_MS = 4_000L

/** Recent exchanges with Lux and messages from Muse, newest first. */
@Composable
fun HistoryPage(entries: List<ConversationLog.Entry>, onClear: () -> Unit) {
    var confirmClear by remember { mutableStateOf(false) }
    LaunchedEffect(confirmClear) {
        if (confirmClear) {
            delay(4_000)
            confirmClear = false
        }
    }
    ScalingLazyColumn(modifier = Modifier.fillMaxSize()) {
        item { ListHeader { Text("历史记录") } }
        if (entries.isEmpty()) {
            item {
                Text(
                    "还没有记录，点按头像问一句吧",
                    style = MaterialTheme.typography.caption2,
                    color = MaterialTheme.colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
        for (e in entries) {
            item(key = e.time) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // The time today, the date before that.
                    Text(
                        android.text.format.DateUtils.formatSameDayTime(
                            e.time, System.currentTimeMillis(), java.text.DateFormat.SHORT, java.text.DateFormat.SHORT,
                        ).toString() + " · " + sourceLabel(e.from),
                        style = MaterialTheme.typography.caption3,
                        color = MaterialTheme.colors.onSurfaceVariant,
                    )
                    if (e.you != null) {
                        Text(
                            "「${e.you}」",
                            style = MaterialTheme.typography.caption2,
                            color = MaterialTheme.colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                    Text(
                        e.reply,
                        style = MaterialTheme.typography.body2,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        if (entries.isNotEmpty()) item {
            Chip(
                modifier = Modifier.fillMaxWidth(),
                label = { Text(if (confirmClear) "再点一次清空" else "清空历史") },
                onClick = {
                    if (confirmClear) {
                        confirmClear = false
                        onClear()
                    } else {
                        confirmClear = true
                    }
                },
                colors = ChipDefaults.secondaryChipColors(),
            )
        }
    }
}

private fun sourceLabel(from: String): String = when (from) {
    "Lux", "Muse" -> "Muse"
    "自定义 API" -> "自定义 API"
    else -> from
}

@Composable
fun SettingsPage(ui: SettingsUi, actions: SettingsActions) {
    var confirmRepair by remember { mutableStateOf(false) }
    LaunchedEffect(confirmRepair) {
        if (confirmRepair) {
            delay(4_000)
            confirmRepair = false
        }
    }
    ScalingLazyColumn(modifier = Modifier.fillMaxSize()) {
        item { ListHeader { Text("设置") } }
        item {
            ToggleChip(
                modifier = Modifier.fillMaxWidth(),
                checked = ui.customBackend,
                onCheckedChange = actions.onToggleBackend,
                label = { Text("后端：${if (ui.customBackend) "自定义 API" else "Muse"}") },
                secondaryLabel = { Text(if (ui.customBackend) "点按切回 Muse" else "点按切换到自定义 API") },
                toggleControl = { Switch(checked = ui.customBackend) },
            )
        }
        item {
            Chip(
                modifier = Modifier.fillMaxWidth(),
                label = { Text("自定义 API 设置") },
                secondaryLabel = { Text(ui.customSummary, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                onClick = actions.onCustomSettings,
                colors = ChipDefaults.secondaryChipColors(),
            )
        }
        item {
            Chip(
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Muse 连接") },
                secondaryLabel = { Text(ui.link, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                onClick = actions.onReconnect,
                colors = ChipDefaults.secondaryChipColors(),
            )
        }
        item {
            Chip(
                modifier = Modifier.fillMaxWidth(),
                label = { Text("SDK token") },
                secondaryLabel = {
                    Text(
                        when {
                            ui.tokenNeedsRepair -> "已更改：重新配对后生效"
                            ui.tokenSet -> "已设置，点按可更改"
                            else -> "配对前先设置"
                        },
                    )
                },
                onClick = actions.onSetToken,
                colors = ChipDefaults.secondaryChipColors(),
            )
        }
        item {
            Chip(
                modifier = Modifier.fillMaxWidth(),
                label = { Text("获取我的头像") },
                secondaryLabel = { Text("让 Muse 把头像发到手表") },
                onClick = actions.onGetAvatar,
                colors = ChipDefaults.secondaryChipColors(),
            )
        }
        if (ui.canChangeAvatar) item {
            Chip(
                modifier = Modifier.fillMaxWidth(),
                label = { Text("头像") },
                secondaryLabel = { Text(ui.avatarName) },
                onClick = actions.onNextAvatar,
                colors = ChipDefaults.secondaryChipColors(),
            )
        }
        item {
            ToggleChip(
                modifier = Modifier.fillMaxWidth(),
                checked = ui.museMessages,
                onCheckedChange = actions.onMuseMessages,
                label = { Text("接收 Muse 消息") },
                secondaryLabel = { Text(if (ui.museMessages) "保持连接，更耗电" else "已关，省电") },
                toggleControl = { Switch(checked = ui.museMessages) },
            )
        }
        item {
            ToggleChip(
                modifier = Modifier.fillMaxWidth(),
                checked = ui.ownChat,
                onCheckedChange = actions.onOwnChat,
                label = { Text("手表独立对话") },
                secondaryLabel = { Text(if (ui.ownChat) "手表对话单独成一个聊天" else "并入 Muse 主对话") },
                toggleControl = { Switch(checked = ui.ownChat) },
            )
        }
        item {
            ToggleChip(
                modifier = Modifier.fillMaxWidth(),
                checked = ui.haptics,
                onCheckedChange = actions.onHaptics,
                label = { Text("震动反馈") },
                toggleControl = { Switch(checked = ui.haptics) },
            )
        }
        item {
            Chip(
                modifier = Modifier.fillMaxWidth(),
                label = { Text(if (confirmRepair) "再点一次确认" else if (ui.paired) "重新配对" else "开始配对") },
                secondaryLabel = {
                    Text(if (ui.paired) "会忘记当前配对" else "在手机 Muse 应用里添加")
                },
                onClick = {
                    if (!ui.paired || confirmRepair) {
                        confirmRepair = false
                        actions.onRepair()
                    } else {
                        confirmRepair = true
                    }
                },
                colors = ChipDefaults.secondaryChipColors(),
            )
        }
        item {
            Text(
                "Muse 手表 ${ui.version}",
                style = MaterialTheme.typography.caption3,
                color = MaterialTheme.colors.onSurfaceVariant,
            )
        }
    }
}
