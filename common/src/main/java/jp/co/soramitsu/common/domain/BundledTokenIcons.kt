// SPDX-License-Identifier: Apache-2.0
package jp.co.soramitsu.common.domain

/** Offline artwork shared with SoraPassport/Resources/whitelist.json. Symbols are not identities. */
internal fun bundledTokenIcon(id: String): String? = when (id) {
    AssetHolder.XOR_ASSET_ID -> "file:///android_asset/tokens/xor.svg"
    "0x0200050000000000000000000000000000000000000000000000000000000000" -> "file:///android_asset/tokens/pswap.svg"
    "0x0200040000000000000000000000000000000000000000000000000000000000" -> "file:///android_asset/tokens/val.png"
    "0x0200060000000000000000000000000000000000000000000000000000000000" -> "file:///android_asset/tokens/dai.svg"
    "0x0200070000000000000000000000000000000000000000000000000000000000" -> "file:///android_asset/tokens/eth.svg"
    "0x008bcfd2387d3fc453333557eecb0efe59fcba128769b2feefdd306e98e66440" -> "file:///android_asset/tokens/ceres.svg"
    "0x0200080000000000000000000000000000000000000000000000000000000000" -> "file:///android_asset/tokens/xstusd.svg"
    else -> null
}

fun tokenIconUri(assetId: String, uri: String?): String =
    uri?.takeUnless { it.isBlank() || it == DEFAULT_ICON_URI } ?: bundledTokenIcon(assetId) ?: DEFAULT_ICON_URI
