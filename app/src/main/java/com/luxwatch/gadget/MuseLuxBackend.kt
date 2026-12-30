package com.luxwatch.gadget

import com.luxwatch.gadget.noise.MuseSession
import kotlinx.coroutines.CancellationException

/** Where a talk turn is. SPEAKING is only for live calls. */
enum class TalkStatus { IDLE, LISTENING, THINKING, SPEAKING }

/**
 * Production voice turns: the recording goes to Muse as a voice note over the
 * Noise channel; the text reply streams onto the screen as Muse writes it.
 * Replies are shown as text only (no voice broadcast in this build).
 * Callbacks may arrive on a background thread.
 */
class MuseLuxBackend(
    private val connection: GadgetConnection,
    private val onStatus: (TalkStatus) -> Unit = {},
    private val onHeard: (String) -> Unit = {},
    private val onReply: (text: String, final: Boolean) -> Unit = { _, _ -> },
    private val onError: (String) -> Unit = {},
) {
    suspend fun voiceTurn(audio: ByteArray) = turn { onText -> connection.voiceTurn(audio, onHeard, onText) }

    suspend fun textTurn(text: String) = turn { onText -> connection.textTurn(text, onText) }

    private suspend fun turn(ask: suspend (onText: (String) -> Unit) -> String) {
        onStatus(TalkStatus.THINKING)
        try {
            val reply = ask { soFar -> onReply(soFar, false) }
            if (reply.isBlank()) {
                onError("Muse 没有回复")
                return
            }
            onReply(reply, true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onError(friendly(e))
        } finally {
            onStatus(TalkStatus.IDLE)
        }
    }

    private fun friendly(e: Exception): String = when (e) {
        is MuseSession.SessionError -> e.message ?: "Muse 没有回复"
        else -> "连不上 Muse"
    }
}
