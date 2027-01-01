package jp.co.soramitsu.common_wallet.presentation.compose.send

import android.graphics.drawable.Drawable
import jp.co.soramitsu.common.nexus.WalletNetworkId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Someone the wallet can send to: another of this phone's wallets ([name]), or an address it has sent to. */
data class SendRecipientRow(val address: String, val name: String? = null)

/** A recipient as the form and the review draw it. */
data class SendRecipientItem(val address: String, val name: String? = null, val avatar: Drawable? = null)

/** The one line under the recipient field. */
sealed interface SendRecipientNotice {
    data object NotAnAddress : SendRecipientNotice
    data object OwnAddress : SendRecipientNotice

    /** A payment request that cannot be read, or that asks for a token this wallet does not list. */
    data object UnreadableRequest : SendRecipientNotice

    /** The camera was refused: the address can still be pasted. */
    data object CameraUnavailable : SendRecipientNotice

    /** [text] belongs to [network]; the person decides whether to send there. */
    data class OtherNetwork(val network: WalletNetworkId, val text: String) : SendRecipientNotice
}

data class SendRecipientState(
    /** What is in the field; nothing once a recipient is [chosen]. */
    val text: String = "",
    val chosen: SendRecipientItem? = null,
    /** The rows under the field: all of them while it is empty, those that match while typing. */
    val rows: List<SendRecipientItem> = emptyList(),
    val notice: SendRecipientNotice? = null,
)

/**
 * The recipient part of the Send form, the same on every network: what is in its field, the rows
 * under it, and the moment a text becomes the recipient. The send itself (fee, checks, signing)
 * belongs to the screen's view model, which is told the recipient through [onRecipient] ("" when
 * there is none any more).
 *
 * @param onRequest reads a SORA2 payment request; only SORA2's form gets one.
 */
class SendRecipientModel(
    private val avatar: (String) -> Drawable?,
    private val onRecipient: (String) -> Unit,
    private val onRequest: (String) -> Unit = {},
    private val canEdit: () -> Boolean = { true },
) {
    private val _state = MutableStateFlow(SendRecipientState())
    val state = _state.asStateFlow()

    private var rules: SendRecipientRules? = null
    private var known = emptyMap<String, SendRecipientRow>()
    private val avatars = HashMap<String, Drawable?>()

    /** A new form: for [rules]' network, with nobody chosen and nobody suggested yet. */
    fun start(rules: SendRecipientRules) {
        this.rules = rules
        known = emptyMap()
        avatars.clear()
        _state.value = SendRecipientState()
    }

    /** The form is closed: nothing of it (or of the wallet it was for) is kept. */
    fun stop() {
        rules = null
        known = emptyMap()
        avatars.clear()
        _state.value = SendRecipientState()
    }

    /**
     * The wallet's address or its other networks became known (they are read beside the form).
     * What is entered stays, unless it turns out to be the wallet itself or another network's.
     */
    fun update(rules: SendRecipientRules) {
        this.rules = rules
        val current = _state.value
        when {
            current.chosen?.address == rules.ownAddress && current.chosen != null ->
                take(current.chosen.address)
            current.notice == SendRecipientNotice.NotAnAddress || current.notice is SendRecipientNotice.OtherNetwork ->
                take(current.text)
            current.chosen == null -> _state.value = current.copy(rows = rowsFor(current.text))
        }
    }

    /** Own other wallets first, then the addresses this wallet has sent to. */
    fun suggest(rows: List<SendRecipientRow>) {
        known = buildMap {
            for (row in rows) putIfAbsent(row.address, row)
        }
        val current = _state.value
        val matches = if (current.chosen == null) rowsFor(current.text) else emptyList()
        _state.value = current.copy(
            rows = matches,
            notice = current.notice.takeUnless { it == SendRecipientNotice.NotAnAddress && matches.isNotEmpty() },
            chosen = current.chosen?.let { item(it.address) },
        )
    }

    /** Typed, letter by letter: a text that is no address yet says nothing, it only filters the rows. */
    fun edit(text: String) {
        val current = _state.value
        if (current.chosen != null || text == current.text) return
        take(text, fromKeyboard = true)
    }

    /** Pasted or scanned: judged at once, in place of whatever was in the field. */
    fun paste(text: String) = take(text.trim())

    /** Only an unmatched search needs an error. A request was already submitted when entered. */
    fun leave() {
        if (!canEdit()) return
        val current = _state.value
        if (current.chosen != null || current.text.isBlank() || current.rows.isNotEmpty() || current.notice != null) return
        if (rules?.check(current.text) == SendRecipientCheck.NotAnAddress) {
            _state.value = current.copy(notice = SendRecipientNotice.NotAnAddress)
        }
    }

    fun pick(address: String) {
        // A tap from a previous search or wallet may arrive after the offered rows changed.
        val current = _state.value
        if (!canEdit() || current.rows.none { it.address == address }) return
        val row = known[address] ?: return
        if (rules?.offers(row) == true) {
            accept(address)
        } else {
            _state.value = current.copy(rows = rowsFor(current.text))
        }
    }

    /** [address] is the recipient: chosen on another screen, or read out of a payment request. */
    fun accept(address: String) {
        if (!canEdit()) return
        _state.value = SendRecipientState(chosen = item(address))
        onRecipient(address)
    }

    fun clear() {
        if (!canEdit()) return
        _state.value = SendRecipientState(rows = rowsFor(""))
        onRecipient("")
    }

    /** Something outside the field (a payment request, the camera) has to say why there is no recipient. */
    fun say(notice: SendRecipientNotice) {
        if (!canEdit()) return
        val current = _state.value
        if (current.chosen == null) _state.value = current.copy(notice = notice)
    }

    private fun take(text: String, fromKeyboard: Boolean = false) {
        if (!canEdit()) return
        val current = _state.value
        fun show(notice: SendRecipientNotice?, rows: List<SendRecipientItem> = rowsFor(text)) {
            _state.value = SendRecipientState(text = text, rows = rows, notice = notice)
            if (current.chosen != null) onRecipient("")
        }
        when (val check = rules?.check(text) ?: SendRecipientCheck.NotAnAddress) {
            SendRecipientCheck.Empty -> show(null)
            is SendRecipientCheck.Recipient -> accept(check.address)
            SendRecipientCheck.OwnAddress -> show(SendRecipientNotice.OwnAddress)
            is SendRecipientCheck.OtherNetwork -> show(SendRecipientNotice.OtherNetwork(check.network, check.text))
            is SendRecipientCheck.PaymentRequest -> {
                show(null)
                onRequest(check.text)
            }
            SendRecipientCheck.NotAnAddress -> {
                val rows = rowsFor(text)
                // A keyboard paste is judged at once unless it found someone by name or address.
                val judged = !fromKeyboard || (text.length - current.text.length > TYPED_AT_ONCE && rows.isEmpty())
                show(SendRecipientNotice.NotAnAddress.takeIf { judged }, rows)
            }
        }
    }

    private fun rowsFor(text: String): List<SendRecipientItem> {
        val currentRules = rules ?: return emptyList()
        val query = text.trim()
        return known.values.asSequence()
            .filter { row ->
                query.isEmpty() || row.address.contains(query, ignoreCase = true) ||
                    row.name.orEmpty().contains(query, ignoreCase = true)
            }
            .filter(currentRules::offers)
            .take(MAX_ROWS)
            .map { item(it.address) }
            .toList()
    }

    private fun item(address: String) = SendRecipientItem(
        address = address,
        name = known[address]?.name?.takeIf { it.isNotBlank() },
        avatar = avatars.getOrPut(address) { avatar(address) },
    )

    companion object {
        /** How many people stand under the field. */
        const val MAX_ROWS = 5

        /** The size every recipient's avatar is made for and shown at: an avatar's picture is not scaled. */
        const val AVATAR_SIZE_DP = 40
        private const val TYPED_AT_ONCE = 2
    }
}

/** "cnVkoGs3…e8qm": enough of an address to tell it apart; the review shows all of it. */
fun shortAddress(address: String): String =
    if (address.length <= 20) address else "${address.take(8)}…${address.takeLast(8)}"
