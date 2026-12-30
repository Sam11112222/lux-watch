package com.luxwatch.gadget

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import androidx.wear.compose.material.MaterialTheme
import com.luxwatch.gadget.avatar.AvatarMode
import com.luxwatch.gadget.avatar.AvatarArt
import com.luxwatch.gadget.avatar.AvatarCatalog
import com.luxwatch.gadget.avatar.AvatarLinks
import com.luxwatch.gadget.avatar.ClipImporter
import com.luxwatch.gadget.noise.SdkToken
import com.luxwatch.gadget.noise.VoiceNote
import com.luxwatch.gadget.ui.ChatLine
import com.luxwatch.gadget.ui.LuxApp
import com.luxwatch.gadget.ui.SettingsActions
import com.luxwatch.gadget.ui.SettingsUi
import com.luxwatch.gadget.ui.TalkUi
import com.luxwatch.gadget.ui.TokenActions
import com.luxwatch.gadget.ui.TokenScreen
import com.luxwatch.gadget.ui.TokenUi
import com.luxwatch.gadget.ui.CustomApiActions
import com.luxwatch.gadget.ui.CustomApiScreen
import com.luxwatch.gadget.ui.CustomField
import com.luxwatch.gadget.ui.TextInputScreen
import com.luxwatch.gadget.ui.valueOf
import com.luxwatch.gadget.ui.with
import com.luxwatch.gadget.pairing.TokenTransfer
import com.luxwatch.gadget.voice.Endpointer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    companion object {
        const val EXTRA_SDK_TOKEN = "sdk_token"

        const val EXTRA_TALK = "talk"
        const val EXTRA_CALL = "call"
        private const val AVATAR_REQUEST =
            "Please put your avatar on my watch: use this watch's avatar.set_clips command with your " +
                "avatar video clips (idle, plus any of listening, thinking, speaking, happy and error that " +
                "you have) and your name. For each clip give the path of the video file on your computer " +
                "(the watch reads it over its connection to you) or an HTTPS link. If you can't run the " +
                "command, reply with only those instead, one per line as \"state: /path/to/clip.mp4\" " +
                "or \"state: https://link\", using those state names, and a line \"name: your name\"; " +
                "the watch will fetch them itself."

        /** Muse stops listening to a voice note after 15 s, so stop and send there. */
        private const val MAX_RECORD_MS = VoiceNote.MAX_SECONDS * 1000L
        private const val ERROR_SHOW_MS = 4_000L
        private const val MAX_CHAT_LINES = 40
        /** How long a picture from Muse stays up unless tapped away. */
        private const val PICTURE_SHOW_MS = 60_000L
        /** How long Settings → SDK token waits for the phone. */
        private const val TOKEN_WAIT_MS = 5 * 60_000L
    }

    private lateinit var storage: GadgetStorage
    private lateinit var connection: GadgetConnection
    private lateinit var backend: MuseLuxBackend
    private lateinit var haptics: Haptics
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // ---- UI state ----
    private var status by mutableStateOf(TalkStatus.IDLE)
    private var paired by mutableStateOf(false)
    private var pairingError by mutableStateOf<String?>(null)
    /** Why pairing is needed again (Muse removed the watch or refused its tokens). */
    private var unpairedNote by mutableStateOf<String?>(null)
    private var linkState by mutableStateOf<GadgetConnection.State>(GadgetConnection.State.NotPaired)
    private var tokenSet by mutableStateOf(false)
    /** The SDK token changed since pairing: it takes effect after pairing again. */
    private var tokenNeedsRepair by mutableStateOf(false)
    private var tokenNote by mutableStateOf<String?>(null)
    private var heard by mutableStateOf<String?>(null)
    /** Earlier lines of this visit's chat; the current turn is [heard] and [reply]. */
    private var pastChat by mutableStateOf<List<ChatLine>>(emptyList())
    /** Who [reply] is from when it isn't Lux's answer (a message from Muse). */
    private var replyFrom by mutableStateOf<String?>(null)
    private var reply by mutableStateOf<String?>(null)
    private var error by mutableStateOf<String?>(null)
    private var hapticsOn by mutableStateOf(true)
    private var happyAt by mutableLongStateOf(0L)
    private var museMessages by mutableStateOf(false)
    private var ownChat by mutableStateOf(false)
    /** Backend: false = Muse, true = custom OpenAI-compatible API. */
    private var customBackend by mutableStateOf(false)
    private var customConfig by mutableStateOf(CustomApiConfig())
    private var showCustomSettings by mutableStateOf(false)
    private var editingField by mutableStateOf<CustomField?>(null)
    private var customTestResult by mutableStateOf<String?>(null)
    private var customTesting by mutableStateOf(false)
    /** Recent custom-API turns (role to content), newest last. */
    private val customContext = ArrayList<Pair<String, String>>()
    /** Prompt override while waiting for a cold local model. */
    private var waitingNote by mutableStateOf<String?>(null)
    private enum class TextInputKind { CHAT, TOKEN }
    private var textInput by mutableStateOf<TextInputKind?>(null)
    private var textInputNote by mutableStateOf<String?>(null)
    /** A live call is on (connecting, listening or Muse speaking). */
    private var inCall by mutableStateOf(false)
    private var luxCall: LuxCall? = null
    /** The mic permission was asked for to start a call. */
    private var pendingCall = false
    private var callJob: Job? = null
    private var showTalk by mutableStateOf(0)
    private var history by mutableStateOf<List<ConversationLog.Entry>>(emptyList())
    private lateinit var avatars: List<AvatarArt>
    private var avatar by mutableStateOf<AvatarArt?>(null)
    /** A picture from Muse on screen (display.draw_file / draw_url), with its caption. */
    private var picture by mutableStateOf<Pair<androidx.compose.ui.graphics.ImageBitmap, String?>?>(null)
    private var clearPicture: Job? = null

    /** Settings → SDK token is open (null = closed). */
    private var tokenUi by mutableStateOf<TokenUi?>(null)
    private var tokenReceiver: TokenReceiver? = null
    /** Received over Bluetooth, waiting for Save; never logged. */
    private var pendingToken: String? = null
    private var tokenTimeout: Job? = null

    private var capture: AudioCapture? = null
    private var autoStop: Job? = null
    private var turn: Job? = null
    private var clearError: Job? = null

    private val stateListener: (GadgetConnection.State) -> Unit = { state -> runOnUiThread { linkState = state } }
    private val unpairedListener: () -> Unit = {
        runOnUiThread {
            paired = false
            unpairedNote = "Muse 已不认这块手表，请重新配对"
            requestPairing()
        }
    }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val micPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) showError("需要麦克风权限")
            else if (pendingCall) startCall() else startListening()
            pendingCall = false
        }

    private val tokenPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            if (results.values.all { it }) {
                startTokenReceiver()
            } else {
                tokenUi = TokenUi(TokenUi.Stage.WAITING, note = "需要蓝牙权限，也可以手动输入")
            }
        }

    /** Settings → SDK token: wait for the phone's "Send token to watch" page over Bluetooth. */
    private fun openTokenScreen() {
        tokenUi = TokenUi(TokenUi.Stage.WAITING)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        tokenTimeout?.cancel()
        tokenTimeout = scope.launch {
            delay(TOKEN_WAIT_MS)
            closeTokenScreen()
        }
        val missing = BlePairingServer.requiredPermissions().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) startTokenReceiver() else tokenPermissionLauncher.launch(missing.toTypedArray())
    }

    private fun startTokenReceiver() {
        if (tokenUi == null || tokenReceiver != null) return
        val r = TokenReceiver(
            this,
            onReceived = { token ->
                pendingToken = token
                tokenUi = TokenUi(TokenUi.Stage.CONFIRM, tail = token.takeLast(4))
                haptics.reply()
            },
            onInvalid = {
                tokenUi = TokenUi(TokenUi.Stage.WAITING, note = "没收到，请再发一次")
            },
            onError = { message -> tokenUi = tokenUi?.copy(note = "$message，也可以手动输入") },
        )
        try {
            r.start()
            tokenReceiver = r
        } catch (e: Exception) {
            r.stop()
            tokenUi = tokenUi?.copy(note = "${e.message ?: "蓝牙出错"}，也可以手动输入")
        }
    }

    private fun saveReceivedToken() {
        val token = pendingToken ?: return
        pendingToken = null
        applySdkToken(token)
        tokenReceiver?.status = TokenTransfer.Status.SAVED
        tokenUi = TokenUi(TokenUi.Stage.SAVED)
        tokenTimeout?.cancel()
        // Long enough for the page to read "saved".
        tokenTimeout = scope.launch {
            delay(3_000)
            closeTokenScreen()
        }
    }

    private fun rejectReceivedToken() {
        pendingToken = null
        tokenReceiver?.status = TokenTransfer.Status.CANCELLED
        tokenUi = TokenUi(TokenUi.Stage.WAITING)
    }

    private fun closeTokenScreen() {
        tokenTimeout?.cancel()
        tokenTimeout = null
        tokenReceiver?.stop()
        tokenReceiver = null
        pendingToken = null
        tokenUi = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** Manual SDK token entry with the watch keyboard. */
    private fun requestTokenInput() {
        textInputNote = null
        textInput = TextInputKind.TOKEN
    }

    private fun submitTokenText(text: String) {
        val token = SdkToken.find(text)
        if (token == null) {
            textInputNote = "这不是有效的 SDK token，请从 gadgets.muse.ai 重新复制"
            return
        }
        textInput = null
        applySdkToken(token)
    }

    private val blePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            if (results.values.all { it }) {
                startPairingServer()
            } else {
                pairingError = "无法配对：蓝牙权限被拒绝。请在手表设置里允许本应用的蓝牙/附近设备权限后重开"
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        storage = LuxRuntime.storage(this)
        customBackend = storage.customBackend
        customConfig = storage.customConfig
        connection = LuxRuntime.connection(this)
        haptics = Haptics(this)
        hapticsOn = haptics.enabled
        val prefs = getSharedPreferences("lux_prefs", MODE_PRIVATE)
        avatars = AvatarCatalog.all(this)
        museMessages = LuxRuntime.stayConnected(this)
        ownChat = storage.ownChat
        // Muse's messages arrive as notifications while Lux isn't open.
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        avatar = AvatarCatalog.byName(this, prefs.getString("avatar", null))
        backend = MuseLuxBackend(
            connection,
            onStatus = { s -> runOnUiThread { onStatus(s) } },
            onHeard = { h -> runOnUiThread { heard = h } },
            onReply = { r, final -> runOnUiThread { onReply(r, final) } },
            onError = { e -> runOnUiThread { showError(e) } },
        )
        consumeSdkTokenExtra(intent)
        linkState = connection.state
        connection.onStateChanged = stateListener
        connection.onUnpaired = unpairedListener
        paired = connection.isPaired
        LuxStatus.mode = modeSource
        LuxStatus.happyAt = { happyAt }
        setContent {
            MaterialTheme {
                val token = tokenUi
                val shown = picture
                BackHandler(enabled = token != null) { closeTokenScreen() }
                BackHandler(enabled = shown != null) { closePicture() }
                BackHandler(enabled = textInput != null) { textInput = null }
                BackHandler(enabled = showCustomSettings && editingField == null) { showCustomSettings = false }
                BackHandler(enabled = editingField != null) { editingField = null }
                val field = editingField
                if (field != null) {
                    TextInputScreen(
                        title = field.title,
                        hint = field.hint,
                        initial = customConfig.valueOf(field),
                        password = field.password,
                        submitLabel = "保存",
                        onSubmit = { value ->
                            customConfig = customConfig.with(field, value)
                            storage.customConfig = customConfig
                            customTestResult = null
                            editingField = null
                        },
                        onClose = { editingField = null },
                    )
                } else if (showCustomSettings) {
                    CustomApiScreen(
                        config = customConfig,
                        testResult = customTestResult,
                        testing = customTesting,
                        actions = CustomApiActions(
                            onEdit = { editingField = it },
                            onNotebookPreset = {
                                customConfig = customConfig.copy(
                                    baseUrl = "http://192.168.31.141:8080/v1",
                                    model = "qwen4-35b-a3b-abliterated-ud-q4_k_m",
                                )
                                storage.customConfig = customConfig
                                customTestResult = "已填入笔记本地址和模型，请再填 API Key"
                            },
                            onTest = ::testCustomApi,
                            onClose = { showCustomSettings = false },
                        ),
                    )
                } else if (textInput == TextInputKind.TOKEN) {
                    TextInputScreen(
                        title = "SDK token",
                        hint = "mgst_…",
                        submitLabel = "保存",
                        note = textInputNote,
                        onSubmit = ::submitTokenText,
                        onClose = { textInput = null },
                    )
                } else if (textInput == TextInputKind.CHAT) {
                    TextInputScreen(
                        title = "文字输入",
                        hint = "输入想说的话",
                        submitLabel = "发送",
                        note = textInputNote,
                        onSubmit = { text ->
                            textInput = null
                            if (text.isNotBlank()) sendText(text)
                        },
                        onClose = { textInput = null },
                    )
                } else if (shown != null) {
                    com.luxwatch.gadget.ui.PictureScreen(shown.first, shown.second, onClose = ::closePicture)
                } else if (token != null) {
                    TokenScreen(
                        token,
                        TokenActions(
                            onSave = ::saveReceivedToken,
                            onReject = ::rejectReceivedToken,
                            onTypeInstead = {
                                closeTokenScreen()
                                requestTokenInput()
                            },
                            onClose = ::closeTokenScreen,
                        ),
                    )
                } else LuxApp(
                    talk = talkUi(),
                    avatar = avatar ?: avatars.first(),
                    settings = SettingsUi(
                        paired = paired,
                        link = linkLabel(linkState),
                        tokenSet = tokenSet,
                        tokenNeedsRepair = tokenNeedsRepair,
                        haptics = hapticsOn,
                        version = appVersion,
                        avatarName = avatar?.name ?: "",
                        canChangeAvatar = avatars.size > 1,
                        museMessages = museMessages,
                        ownChat = ownChat,
                        customBackend = customBackend,
                        customSummary = customSummary(),
                    ),
                    actions = SettingsActions(
                        onReconnect = ::reconnect,
                        onHaptics = { on -> haptics.enabled = on; hapticsOn = on },
                        onRepair = ::repair,
                        onSetToken = ::openTokenScreen,
                        onGetAvatar = ::askMuseForAvatar,
                        onOwnChat = { on ->
                            storage.ownChat = on
                            ownChat = on
                        },
                        onMuseMessages = { on ->
                            museMessages = on
                            LuxRuntime.setStayConnected(this, on)
                        },
                        onNextAvatar = {
                            val next = avatars[(avatars.indexOf(avatar) + 1) % avatars.size]
                            avatar = next
                            prefs.edit().putString("avatar", next.name).apply()
                        },
                        onToggleBackend = { custom ->
                            customBackend = custom
                            storage.customBackend = custom
                            clearMessages()
                            showTalk++
                        },
                        onCustomSettings = { showCustomSettings = true },
                    ),
                    level = { capture?.level ?: luxCall?.level ?: 0f },
                    happyAt = { happyAt },
                    onTap = ::onTap,
                    // Double tap to call, only when a single tap would start a voice message.
                    onDoubleTap = if (!customBackend && paired && status == TalkStatus.IDLE && !inCall) ::startCall else null,
                    showTalk = showTalk,
                    history = history,
                    onClearHistory = { LuxRuntime.history(this).clear() },
                    onPageChanged = ::onPageChanged,
                    onTextInput = {
                        textInputNote = null
                        textInput = TextInputKind.CHAT
                    },
                )
            }
        }
        // Start BLE pairing advertisement if not paired yet; otherwise onResume connects.
        if (!connection.isPaired && !customBackend) requestPairing()
        if (savedInstanceState == null) handleLaunch(intent)
    }

    override fun onResume() {
        super.onResume()
        LuxRuntime.markUsed()
        LuxRuntime.warmUp(this)
        LuxRuntime.onMessage = messageListener
        LuxRuntime.onImage = imageListener
        LuxRuntime.onAvatarsChanged = avatarsListener
        avatarsListener()
        val log = LuxRuntime.history(this)
        log.onChange = historyListener
        historyListener()
    }

    private val historyListener: () -> Unit = { history = LuxRuntime.history(this).all() }

    private val avatarsListener: () -> Unit = {
        avatars = AvatarCatalog.all(this)
        avatar = AvatarCatalog.byName(this, getSharedPreferences("lux_prefs", MODE_PRIVATE).getString("avatar", null))
    }

    /** Settings → Get my avatar: asks Muse to send its clips with avatar.set_clips. */
    private fun askMuseForAvatar() {
        if (!paired) {
            showError("请先和 Muse 配对")
            return
        }
        if (status != TalkStatus.IDLE) return
        showTalk++
        clearMessages()
        heard = "把你的头像发到手表"
        status = TalkStatus.THINKING
        val asked = SystemClock.elapsedRealtime()
        turn = scope.launch {
            // Not through the backend: the reply may be a list of links, which shouldn't be read out.
            val answer = try {
                connection.textTurn(AVATAR_REQUEST)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = TalkStatus.IDLE
                showError("连不上 Muse")
                return@launch
            }
            status = TalkStatus.IDLE
            LuxRuntime.history(this@MainActivity).add(
                ConversationLog.Entry(System.currentTimeMillis(), heard, answer),
            )
            val found = AvatarLinks.parse(answer)
            when {
                // Muse called avatar.set_clips during the turn: the import is already under way.
                LuxRuntime.avatarImportAt > asked -> reply = "正在获取头像…"
                // Muse sent the links as text instead: import them here.
                found != null -> {
                    reply = "正在获取头像…"
                    try {
                        LuxRuntime.commands(this@MainActivity).importAvatar(found.name ?: "我的 Muse", found.clips)
                    } catch (e: ClipImporter.ImportError) {
                        reply = null
                        showError(e.message ?: "头像下载失败")
                    }
                }
                else -> reply = answer.ifBlank { null }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        if (LuxRuntime.onMessage === messageListener) LuxRuntime.onMessage = null
        if (LuxRuntime.onImage === imageListener) LuxRuntime.onImage = null
        if (LuxRuntime.onAvatarsChanged === avatarsListener) LuxRuntime.onAvatarsChanged = null
        val log = LuxRuntime.history(this)
        if (log.onChange === historyListener) log.onChange = null
    }

    private val messageListener: (String, String) -> Boolean = ::showMuseMessage

    private val imageListener: (android.graphics.Bitmap, String?) -> Boolean = { bitmap, caption ->
        if (tokenUi != null) {
            false // busy with the token screen: it goes to a notification
        } else {
            picture = bitmap.asImageBitmap() to caption
            haptics.reply()
            clearPicture?.cancel()
            clearPicture = scope.launch {
                delay(PICTURE_SHOW_MS)
                picture = null
            }
            true
        }
    }

    private fun closePicture() {
        clearPicture?.cancel()
        picture = null
    }

    /** A message from Muse while the app is on screen: show it as text. */
    private fun showMuseMessage(title: String, text: String): Boolean {
        if (status != TalkStatus.IDLE) return false
        clearMessages()
        reply = text
        replyFrom = title.takeIf { it != "Muse" }
        happyAt = SystemClock.elapsedRealtime()
        haptics.reply()
        onStatus(TalkStatus.IDLE)
        return true
    }

    override fun onStop() {
        super.onStop()
        closeTokenScreen() // stop advertising when the watch goes dark
        hangUp()
        // Lux left the screen: the next visit starts a fresh chat (History keeps the old one).
        if (status == TalkStatus.IDLE) {
            pastChat = emptyList()
            reply = null
            replyFrom = null
            heard = null
        }
        LuxRuntime.markUsed() // a talk just now: the next wrist raise warms up
        LuxRuntime.coolDown(this)
    }

    private fun handleLaunch(intent: Intent) {
        val call = intent.getBooleanExtra(EXTRA_CALL, false)
        if (!call && !intent.getBooleanExtra(EXTRA_TALK, false)) return
        intent.removeExtra(EXTRA_TALK)
        intent.removeExtra(EXTRA_CALL)
        if (customBackend) {
            if (status == TalkStatus.IDLE) startListening()
            return
        }
        if (!paired) return
        if (call) {
            if (inCall) return
            if (status == TalkStatus.IDLE) startCall()
            return
        }
        if (status == TalkStatus.IDLE) startListening()
    }

    // ---- talk page ----

    private val modeSource: () -> AvatarMode = ::avatarMode

    private fun avatarMode(): AvatarMode {
        val link = linkState
        return when {
            error != null -> AvatarMode.ERROR
            status == TalkStatus.LISTENING -> AvatarMode.LISTENING
            status == TalkStatus.THINKING -> AvatarMode.THINKING
            status == TalkStatus.SPEAKING -> AvatarMode.SPEAKING
            paired && link is GadgetConnection.State.Connecting -> AvatarMode.BOOT
            else -> AvatarMode.IDLE
        }
    }

    private fun talkUi(): TalkUi {
        val link = linkState
        val mode = avatarMode()
        val prompt = when {
            error != null -> error!!
            waitingNote != null -> waitingNote!!
            customBackend && !customConfig.isComplete -> "自定义 API 未配置，左滑到设置填写"
            !customBackend && !paired -> "还没配对"
            inCall && status == TalkStatus.THINKING -> "正在接通 Muse…"
            inCall && status == TalkStatus.SPEAKING -> "点按打断"
            inCall -> "通话中 · 点按挂断"
            status == TalkStatus.LISTENING -> "正在听…"
            status == TalkStatus.THINKING -> "正在思考…"
            !customBackend && link is GadgetConnection.State.Connecting -> "正在连接 Muse…"
            !customBackend && link is GadgetConnection.State.Failed -> "Muse 离线，左滑看设置"
            customBackend -> "点按说话 · 或用文字输入"
            else -> "点按说话 · 双击通话"
        }
        val notes = if (customBackend || paired) emptyList() else listOfNotNull(unpairedNote, "在手机 Muse 应用里添加这块手表", tokenNote, pairingError)
        // Replies show as Muse writes them (and, on a call, as it says them).
        val chat = pastChat + listOfNotNull(
            heard?.let { ChatLine(you = true, text = it) },
            reply?.let { ChatLine(you = false, text = it, from = replyFrom) },
        )
        return TalkUi(
            mode = mode,
            prompt = prompt,
            reply = reply,
            notes = notes,
            isError = error != null,
            chat = chat,
            backendLabel = if (customBackend) "自定义 Qwen" else "Muse",
        )
    }

    private fun onTap() {
        when {
            customBackend && !customConfig.isComplete -> showCustomSettings = true
            !customBackend && !paired -> if (pairingServer == null) requestPairing()
            inCall && status == TalkStatus.SPEAKING -> luxCall?.interrupt()
            inCall -> hangUp()
            status == TalkStatus.IDLE -> startListening()
            status == TalkStatus.LISTENING -> stopListeningAndSend()
            status == TalkStatus.THINKING -> {
                turn?.cancel()
                waitingNote = null
                status = TalkStatus.IDLE
            }
            else -> {}
        }
    }

    /** A double tap: a realtime call with Muse, in its own voice; tap to interrupt or hang up. */
    private fun startCall() {
        if (callJob != null) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            pendingCall = true
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        clearMessages()
        inCall = true
        status = TalkStatus.THINKING
        haptics.listen()
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val call = LuxCall(connection, object : com.luxwatch.gadget.noise.VoiceCall.Listener {
            override fun onReady() = runOnUiThread { if (inCall) status = TalkStatus.LISTENING }
            override fun onHeld(held: Boolean) = runOnUiThread {
                if (inCall) status = if (held) TalkStatus.THINKING else TalkStatus.LISTENING
            }
            override fun onSpeaking(speaking: Boolean) = runOnUiThread {
                if (inCall) status = if (speaking) TalkStatus.SPEAKING else TalkStatus.LISTENING
            }
            override fun onCaption(you: Boolean, text: String) = runOnUiThread {
                if (you) {
                    // A new thing said: the last exchange moves up the chat.
                    if (reply != null) clearMessages()
                    heard = text
                } else {
                    reply = text
                }
            }
        })
        luxCall = call
        callJob = scope.launch {
            val ended = try {
                call.run()
            } catch (e: CancellationException) {
                "hung_up"
            } catch (e: Exception) {
                showError(if (e is IllegalStateException) e.message ?: "通话失败" else "通话失败")
                null
            }
            inCall = false
            luxCall = null
            callJob = null
            status = TalkStatus.IDLE
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            haptics.send()
            reply?.let { LuxRuntime.history(this@MainActivity).add(ConversationLog.Entry(System.currentTimeMillis(), heard, it)) }
            if (ended == "idle_timeout") showError("通话结束：没人说话")
        }
    }

    private fun hangUp() {
        callJob?.cancel()
    }

    private fun startListening() {
        if (capture != null) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        val cap = AudioCapture()
        if (!cap.start()) {
            showError("麦克风不可用")
            return
        }
        capture = cap
        clearMessages()
        status = TalkStatus.LISTENING
        haptics.listen()
        // Connect while the user speaks, so the reply doesn't wait on it.
        LuxRuntime.warmUp(this)
        // Send when the speaker stops (or at Muse's 15 s limit); a tap sends sooner.
        autoStop = scope.launch {
            val endpointer = Endpointer()
            val start = SystemClock.elapsedRealtime()
            while (true) {
                delay(50)
                val elapsed = SystemClock.elapsedRealtime() - start
                val decision = endpointer.update(cap.level, elapsed)
                when {
                    decision == Endpointer.Decision.SEND || elapsed >= MAX_RECORD_MS -> {
                        stopListeningAndSend()
                        return@launch
                    }
                    decision == Endpointer.Decision.GIVE_UP -> {
                        cancelListening("没听到声音")
                        return@launch
                    }
                }
            }
        }
    }

    /**
     * Swiped away from the talk page: the user is doing something else, so stop
     * listening without a fuss and stay in Lux (no trip back to the watch face).
     */
    private fun onPageChanged(page: Int) {
        if (page == 0) return
        autoStop?.cancel()
        val cap = capture ?: return
        capture = null
        scope.launch(Dispatchers.IO) { cap.stop() }
        status = TalkStatus.IDLE
    }

    private fun cancelListening(message: String) {
        autoStop?.cancel()
        val cap = capture ?: return
        capture = null
        scope.launch(Dispatchers.IO) { cap.stop() }
        status = TalkStatus.IDLE
        showError(message)
    }

    private fun stopListeningAndSend() {
        autoStop?.cancel()
        val cap = capture ?: return
        capture = null
        haptics.send()
        status = TalkStatus.THINKING
        turn = scope.launch {
            val audio = withContext(Dispatchers.IO) { cap.stop() }
            if (VoiceNote.durationMs(audio, AudioCapture.SAMPLE_RATE) < VoiceNote.MIN_MS) {
                status = TalkStatus.IDLE
                showError("没听清，再说一次")
                return@launch
            }
            if (customBackend) {
                waitingNote = "正在转写语音…"
                val text = try {
                    CustomApiClient(customConfig).transcribe(audio)
                } catch (e: Exception) {
                    waitingNote = null
                    status = TalkStatus.IDLE
                    textInputNote = (e as? CustomApiError)?.message ?: "语音转写失败，可以改用文字输入"
                    textInput = TextInputKind.CHAT
                    return@launch
                }
                waitingNote = null
                sendCustomText(text)
            } else {
                backend.voiceTurn(audio)
            }
        }
    }

    /** Text input fallback / typed message, routed to the current backend. */
    private fun sendText(text: String) {
        if (status != TalkStatus.IDLE) return
        clearMessages()
        heard = text
        status = TalkStatus.THINKING
        turn = scope.launch {
            if (customBackend) sendCustomText(text, alreadyShown = true)
            else backend.textTurn(text)
        }
    }

    /** One custom-API turn: SSE-streamed text reply, recent context included. */
    private suspend fun sendCustomText(text: String, alreadyShown: Boolean = false) {
        if (!alreadyShown) {
            clearMessages()
            heard = text
        }
        status = TalkStatus.THINKING
        val waking = scope.launch {
            delay(8_000)
            if (reply == null) waitingNote = "正在唤醒模型…首次可能要等约 20 秒"
        }
        try {
            val messages = customContext.takeLast(12) + ("user" to text)
            val full = CustomApiClient(customConfig).chat(messages) { soFar ->
                runOnUiThread {
                    if (reply == null) {
                        happyAt = SystemClock.elapsedRealtime()
                        haptics.reply()
                    }
                    waitingNote = null
                    reply = soFar
                }
            }
            waking.cancel()
            waitingNote = null
            if (full.isBlank()) {
                showError("模型没有回复")
            } else {
                reply = full
                customContext += "user" to text
                customContext += "assistant" to full
                while (customContext.size > 24) customContext.removeAt(0)
                LuxRuntime.history(this).add(
                    ConversationLog.Entry(System.currentTimeMillis(), text, full, "自定义 API"),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            showError((e as? CustomApiError)?.message ?: "连不上自定义 API")
        } finally {
            waking.cancel()
            waitingNote = null
            status = TalkStatus.IDLE
        }
    }

    private fun customSummary(): String = when {
        customConfig.baseUrl.isBlank() -> "未配置，点按填写"
        customConfig.model.isBlank() -> "${customConfig.baseUrl}（缺模型名）"
        else -> "${customConfig.model} · ${customConfig.baseUrl}"
    }

    private fun testCustomApi() {
        if (customTesting) return
        customTesting = true
        customTestResult = "正在测试，模型冷启动可能要等一会儿…"
        scope.launch {
            customTestResult = try {
                CustomApiClient(customConfig).testConnection()
            } catch (e: Exception) {
                (e as? CustomApiError)?.message ?: "测试失败"
            }
            customTesting = false
        }
    }

    private fun onStatus(s: TalkStatus) {
        // A cancelled or finished turn returns to idle; keep listening state ours.
        if (status == TalkStatus.LISTENING && s == TalkStatus.IDLE) return
        status = s
    }

    /** The reply so far while it streams in; [final] once, with all of it. */
    private fun onReply(text: String, final: Boolean) {
        if (reply == null) {
            happyAt = SystemClock.elapsedRealtime()
            haptics.reply()
        }
        reply = text
        if (final) {
            LuxRuntime.history(this).add(ConversationLog.Entry(System.currentTimeMillis(), heard ?: "（语音消息）", text, "Muse"))
        }
    }

    private fun showError(message: String) {
        error = message
        haptics.error()
        clearError?.cancel()
        clearError = scope.launch {
            delay(ERROR_SHOW_MS)
            error = null
        }
    }

    /**
     * Before a new turn: the last exchange moves up the chat, and the prompt
     * and error clear. The chat itself lasts until Lux leaves the screen.
     */
    private fun clearMessages() {
        clearError?.cancel()
        val lastReply = reply
        if (heard != null || lastReply != null) {
            pastChat = (pastChat + listOfNotNull(
                heard?.let { ChatLine(you = true, text = it) },
                lastReply?.let { ChatLine(you = false, text = it, from = replyFrom) },
            )).takeLast(MAX_CHAT_LINES)
        }
        error = null
        reply = null
        replyFrom = null
        heard = null
    }

    // ---- connection / settings ----

    /**
     * Connects to Muse (fetch_vms → Noise → link.register) in the background,
     * like the SDK's service does right after setup: the Muse app expects a
     * newly paired gadget to come online.
     */
    private fun connectToMuse() {
        // The shared runtime's scope: the connection outlives this screen.
        LuxRuntime.warmUp(this)
    }

    private fun reconnect() {
        if (!paired) return
        connection.disconnect()
        connectToMuse()
    }

    private fun repair() {
        if (paired) {
            storage.clearPairing()
            connection.disconnect()
            paired = false
        }
        requestPairing()
    }

    /** Read once: it's a package manager call, too slow for every recomposition. */
    private val appVersion: String by lazy { versionName() }

    private fun versionName(): String =
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""

    private fun linkLabel(state: GadgetConnection.State): String = when (state) {
        GadgetConnection.State.NotPaired -> "未配对"
        GadgetConnection.State.Disconnected -> "离线，点按连接"
        GadgetConnection.State.Connecting -> "正在连接…"
        GadgetConnection.State.Ready -> "已连接"
        is GadgetConnection.State.Failed -> "连接失败，点按重试"
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        consumeSdkTokenExtra(intent)
        handleLaunch(intent)
    }

    /**
     * Takes the gadget SDK token from an adb launch, so it never has to be typed
     * on the watch:
     *   adb shell am start -S -n com.luxwatch.gadget.debug/com.luxwatch.gadget.MainActivity --es sdk_token mgst_…
     * (-S: if the app is already open, Android otherwise just brings its task forward
     * and drops the extra.)
     * Stored encrypted; the value is never logged or shown.
     */
    private fun consumeSdkTokenExtra(intent: Intent?) {
        // Debug builds only: MainActivity is exported, so in a release any app on
        // the watch could hand it a token. Everyone else enters it in Settings.
        val debuggable = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val token = intent?.getStringExtra(EXTRA_SDK_TOKEN)?.trim()?.takeIf { debuggable }
        intent?.removeExtra(EXTRA_SDK_TOKEN)
        tokenSet = storage.sdkToken != null
        tokenNeedsRepair = storage.sdkTokenNeedsRepair
        if (token == null) {
            tokenNote = if (tokenSet) "SDK token 已设置" else "先设置 SDK token：左滑到设置"
            return
        }
        if (!SdkToken.isValid(token)) {
            tokenNote = "这个 SDK token 无效，请从 gadgets.muse.ai 重新复制"
            return
        }
        applySdkToken(token)
    }

    /** Saves a valid SDK token (from adb or the watch's input) and reports it to Muse. */
    private fun applySdkToken(token: String) {
        storage.sdkToken = token
        tokenSet = true
        tokenNeedsRepair = storage.sdkTokenNeedsRepair
        // Muse records the token only when the watch pairs.
        tokenNote = if (tokenNeedsRepair) "Token 已保存，重新配对后生效" else "SDK token 已保存"
        if (!connection.isPaired && pairingServer != null) {
            // Restart advertising so pairing_confirmed carries the token.
            pairingServer?.stop()
            pairingServer = null
            requestPairing()
        }
    }

    private var pairingServer: BlePairingServer? = null

    /** Gets the Bluetooth runtime permissions if needed, then starts pairing. */
    private fun requestPairing() {
        val missing = BlePairingServer.requiredPermissions().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            startPairingServer()
        } else {
            blePermissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun startPairingServer() {
        if (pairingServer != null) return
        pairingError = null
        val sentToken = storage.sdkToken
        try {
            pairingServer = BlePairingServer(
                context = this,
                bleName = storage.bleName,
                nodeId = storage.nodeId,
                deviceId = storage.deviceId,
                mac = storage.mac,
                sdkToken = sentToken, // sent in the encrypted pairing_confirmed status
                callbacks = object : BlePairingServer.PairingCallbacks {
                    override fun onProvisioned(
                        accessToken: String,
                        refreshToken: String,
                        tokenType: String,
                        username: String,
                        apiUrl: String,
                        apiUrlV2: String?,
                        noiseHost: String,
                    ) {
                        storage.savePairing(
                            accessToken, refreshToken, tokenType,
                            username, apiUrl, apiUrlV2, noiseHost, sentToken,
                        )
                        scope.launch {
                            pairingError = null
                            unpairedNote = null
                            tokenNeedsRepair = storage.sdkTokenNeedsRepair
                            paired = true
                            connectToMuse()
                            // handleProvision sends auth_ok after this callback returns;
                            // give that notification time to go out before closing GATT.
                            launch {
                                delay(3_000)
                                pairingServer?.stop()
                                pairingServer = null
                            }
                            happyAt = SystemClock.elapsedRealtime()
                            reply = "配对成功，点按头像说话"
                            haptics.reply()
                        }
                    }

                    override fun onUnpair() {
                        storage.clearPairing()
                        connection.disconnect()
                        runOnUiThread { paired = false }
                    }

                    override fun onError(message: String) {
                        runOnUiThread { pairingError = message }
                    }
                },
            ).also { it.start() }
        } catch (e: Exception) {
            pairingServer?.stop()
            pairingServer = null
            pairingError = "配对失败：${e.message ?: e.javaClass.simpleName}"
        }
    }

    override fun onDestroy() {
        if (LuxStatus.mode === modeSource) LuxStatus.reset()
        if (connection.onStateChanged === stateListener) connection.onStateChanged = null
        if (connection.onUnpaired === unpairedListener) connection.onUnpaired = null
        scope.cancel()
        capture?.stop()
        pairingServer?.stop()
        tokenReceiver?.stop()
        super.onDestroy()
    }
}
