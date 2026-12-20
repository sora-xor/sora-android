package jp.co.soramitsu.feature_account_api.domain.model

/**
 * The files the encrypted JSON export of accounts is written to for sharing (the app's external
 * cache): the address for one account, one batch name for several.
 */
object WalletJsonExport {
    private const val BATCH_NAME = "batch_exported_sora_accounts"
    private const val EXTENSION = ".json"

    /** The file the export of [addresses] is written to. */
    fun fileName(addresses: List<String>): String =
        (addresses.singleOrNull() ?: BATCH_NAME) + EXTENSION

    /** Every export file that can hold one of [addresses]: each one's own and the batch file. */
    fun fileNamesHolding(addresses: Collection<String>): List<String> =
        addresses.distinct().map { it + EXTENSION } + (BATCH_NAME + EXTENSION)
}
