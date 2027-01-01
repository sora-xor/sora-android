package jp.co.soramitsu.common_wallet.presentation.compose.send

/** What the Send form's one button says: what is missing, or that the review can be opened. */
sealed interface SendButton {
    /** Something is being read that a review needs: its title and a turning mark. */
    data object Checking : SendButton

    /** Tapped, it puts the cursor into the recipient field. */
    data object EnterRecipient : SendButton

    /** Tapped, it puts the cursor into the amount. */
    data object EnterAmount : SendButton

    data class NotEnough(val symbol: String) : SendButton
    data object BalanceUnavailable : SendButton
    data object FeeUnavailable : SendButton

    /** Off while the form itself says why (a locked balance, a failed quote). */
    data class Review(val enabled: Boolean) : SendButton

    companion object {
        /**
         * @param checking the network is being checked, or the exact fee of this transfer is read
         * with the form locked: nothing else matters meanwhile.
         * @param shortOf the symbol of the token there is too little of, null when there is enough
         * (or when that is not known).
         * @param readingFee the fee of what is entered is being read; the form stays open.
         */
        fun of(
            checking: Boolean,
            hasRecipient: Boolean,
            hasAmount: Boolean,
            shortOf: String?,
            balanceKnown: Boolean,
            feeUnavailable: Boolean,
            readingFee: Boolean,
            ready: Boolean,
        ): SendButton = when {
            checking -> Checking
            !hasRecipient -> EnterRecipient
            !hasAmount -> EnterAmount
            shortOf != null -> NotEnough(shortOf)
            !balanceKnown -> BalanceUnavailable
            readingFee -> Checking
            feeUnavailable -> FeeUnavailable
            else -> Review(enabled = ready)
        }
    }
}
