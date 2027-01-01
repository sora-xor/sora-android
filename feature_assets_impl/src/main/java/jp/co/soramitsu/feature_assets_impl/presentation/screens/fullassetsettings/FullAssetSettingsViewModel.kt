/*
This file is part of the SORA network and Polkaswap app.

Copyright (c) 2020, 2021, Polka Biome Ltd. All rights reserved.
SPDX-License-Identifier: Apache-2.0

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    https://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

package jp.co.soramitsu.feature_assets_impl.presentation.screens.fullassetsettings

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.domain.AssetHolder
import jp.co.soramitsu.common.domain.fiatSymbol
import jp.co.soramitsu.common.domain.formatFiatAmount
import jp.co.soramitsu.common.domain.isMatchFilter
import jp.co.soramitsu.common.presentation.viewmodel.BaseViewModel
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.feature_assets_api.domain.AssetsInteractor
import jp.co.soramitsu.feature_assets_api.presentation.AssetsRouter
import jp.co.soramitsu.feature_assets_impl.presentation.states.AssetSettingsState
import jp.co.soramitsu.ui_core.R
import jp.co.soramitsu.ui_core.component.toolbar.BasicToolbarState
import jp.co.soramitsu.ui_core.component.toolbar.SoramitsuToolbarState
import jp.co.soramitsu.ui_core.component.toolbar.SoramitsuToolbarType
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@HiltViewModel
class FullAssetSettingsViewModel @Inject constructor(
    private val assetsInteractor: AssetsInteractor,
    private val assetsRouter: AssetsRouter,
    private val numbersFormatter: NumbersFormatter,
) : BaseViewModel() {

    private enum class SaveOrder { DRAG, CLOSE }

    private companion object {
        const val BALANCE_WAIT_MILLIS = 2_000L
    }

    private val _settingsState = MutableLiveData<List<AssetSettingsState>>()
    val settingsState: LiveData<List<AssetSettingsState>> = _settingsState

    private val _dragList = MutableLiveData<Boolean>()
    val dragList: LiveData<Boolean> = _dragList

    private val curAssetList = mutableListOf<AssetSettingsState>()
    private var loadedAccount: SoraAccount? = null
    private val orderRequests = Channel<SaveOrder>(Channel.CONFLATED)
    private val pendingEdits = mutableListOf<Deferred<Boolean>>()
    private var closing = false
    private var curFilter: String = ""
    private val tokensToMove = mutableListOf<Pair<String, Boolean>>()
    private var symbol: String = ""

    private val _fiatSum = MutableStateFlow("")
    val fiatSum = _fiatSum.asStateFlow()

    private val _settingsStateEmpty = MutableStateFlow(true)
    val settingsStateEmpty = _settingsStateEmpty.asStateFlow()

    init {
        _toolbarState.value = SoramitsuToolbarState(
            basic = BasicToolbarState(
                title = "",
                navIcon = R.drawable.ic_cross_24,
                actionLabel = jp.co.soramitsu.common.R.string.common_done,
                searchValue = "",
                searchEnabled = true,
                searchPlaceholder = jp.co.soramitsu.common.R.string.search_token_placeholder,
            ),
            type = SoramitsuToolbarType.Small(),
        )

        viewModelScope.launch {
            guarded {
                val account = assetsInteractor.getCurSoraAccount()
                val assets = assetsInteractor.getWhitelistAssets(account)
                if (closing) return@guarded
                symbol = assets.fiatSymbol()
                assets.mapTo(curAssetList) { asset ->
                    AssetSettingsState(
                        token = asset.token,
                        symbol = asset.token.symbol,
                        assetAmount = asset.token.printBalance(
                            asset.balance.transferable,
                            numbersFormatter,
                            AssetHolder.ROUNDING
                        ),
                        favorite = asset.favorite,
                        visible = asset.visibility,
                        fiat = asset.fiat,
                    )
                }
                loadedAccount = account
                filterAndUpdateAssetsList()
                saveOrders(account)
            }
        }
    }

    override fun onToolbarSearch(value: String) {
        _toolbarState.value = toolbarState.value?.copy(
            basic = toolbarState.value!!.basic.copy(
                searchValue = value
            )
        )

        _dragList.value = value.isBlank()
        curFilter = value
        if (loadedAccount != null) filterAndUpdateAssetsList()
    }

    override fun onAction() {
        onCloseClick()
    }

    override fun onNavIcon() {
        onCloseClick()
    }

    private fun filterAndUpdateAssetsList() {
        val filter = curFilter.lowercase()
        val list = if (filter.isBlank()) {
            curAssetList
        } else {
            buildList {
                addAll(
                    curAssetList.filter {
                        it.token.isMatchFilter(filter)
                    }
                )
            }
        }
        _settingsState.value = list
        _settingsStateEmpty.value = list.isEmpty()
        _fiatSum.value = if (list.isNotEmpty())
            list.map { it.fiat ?: 0.0 }.reduce { acc, d -> acc + d }.let {
                formatFiatAmount(it, symbol, numbersFormatter)
            } else ""
    }

    fun onFavoriteClick(asset: AssetSettingsState) {
        if (closing) return
        val account = loadedAccount ?: return
        val position = curAssetList.indexOfFirst { it.token.id == asset.token.id }
        if (position < 0) return
        val checked = curAssetList[position].favorite.not()
        setFavorite(position, checked)
        saveEdit(onFailure = {
            val current = curAssetList.indexOfFirst { it.token.id == asset.token.id }
            if (current >= 0 && curAssetList[current].favorite == checked) setFavorite(current, !checked)
        }) {
            if (checked) {
                assetsInteractor.tokenFavoriteOn(listOf(asset.token.id), account)
            } else {
                assetsInteractor.tokenFavoriteOff(listOf(asset.token.id), account)
            }
        }
    }

    private fun setFavorite(position: Int, checked: Boolean) {
        val id = curAssetList[position].token.id
        curAssetList[position] = curAssetList[position].copy(favorite = checked)
        filterAndUpdateAssetsList()
        val index = tokensToMove.indexOfFirst { it.first == id }
        if (index >= 0) {
            tokensToMove.removeAt(index)
        } else if (!AssetHolder.isKnownAsset(id)) {
            tokensToMove.add(id to checked)
        }
    }

    fun assetPositionChanged(from: Int, to: Int): Boolean {
        if (closing || loadedAccount == null || curFilter.isNotBlank() || from !in curAssetList.indices ||
            to !in curAssetList.indices || from == to
        ) return false
        if (!curAssetList[from].token.isHidable ||
            !curAssetList[to].token.isHidable ||
            AssetHolder.isKnownAsset(curAssetList[from].token.id) ||
            AssetHolder.isKnownAsset(curAssetList[to].token.id)
        ) return false
        val index = tokensToMove.indexOfFirst { it.first == curAssetList[from].token.id }
        if (index >= 0) {
            tokensToMove.removeAt(index)
        }
        curAssetList.add(to, curAssetList.removeAt(from))
        orderRequests.trySend(SaveOrder.DRAG)
        // Only the unfiltered list can move. Its size and fiat total are unchanged.
        _settingsState.value = curAssetList
        return true
    }

    fun onVisibilityClick(asset: AssetSettingsState) {
        if (closing) return
        val account = loadedAccount ?: return
        val position = curAssetList.indexOfFirst { it.token.id == asset.token.id }
        if (position < 0) return
        val visibility = curAssetList[position].visible.not()
        saveEdit {
            assetsInteractor.toggleVisibilityOfToken(asset.token.id, visibility, account)
            val currentPosition = curAssetList.indexOfFirst { it.token.id == asset.token.id }
            if (currentPosition < 0) return@saveEdit
            curAssetList[currentPosition] = curAssetList[currentPosition].copy(visible = visibility)
            filterAndUpdateAssetsList()
        }
    }

    private fun saveEdit(onFailure: () -> Unit = {}, write: suspend () -> Unit) {
        pendingEdits.removeAll { it.isCompleted }
        pendingEdits += viewModelScope.async {
            try {
                write()
                true
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                onFailure()
                onError(error)
                false
            }
        }
    }

    private fun onCloseClick() {
        if (closing) return
        closing = true
        if (loadedAccount == null) {
            closeWhenInFront()
            return
        }
        pendingEdits.removeAll { it.isCompleted }
        orderRequests.trySend(SaveOrder.CLOSE)
    }

    private fun applyFavoriteOrder() {
        val unknownVisibleCount =
            curAssetList.count { it.favorite && !AssetHolder.isKnownAsset(it.token.id) }
        val position = curAssetList.count { AssetHolder.isKnownAsset(it.token.id) } + unknownVisibleCount
        val lastUnknownVisibleIndex =
            curAssetList.indexOfLast { it.favorite && !AssetHolder.isKnownAsset(it.token.id) }
        val offTokensId = tokensToMove.filter { !it.second }.map { pair ->
            curAssetList.indexOfFirst { it.token.id == pair.first }
        }.filter { it in 0 until lastUnknownVisibleIndex }
        moveTokens(offTokensId.sortedDescending(), position)
        val firstUnknownInvisibleIndex =
            curAssetList.indexOfFirst { !it.favorite && !AssetHolder.isKnownAsset(it.token.id) }
        if (firstUnknownInvisibleIndex >= 0) {
            val onTokensId = tokensToMove.filter { it.second }.map { pair ->
                curAssetList.indexOfFirst { it.token.id == pair.first }
            }.filter { it >= 0 && it > firstUnknownInvisibleIndex }
            moveTokens(onTokensId.sortedDescending(), firstUnknownInvisibleIndex)
        }
        tokensToMove.clear()
    }

    private fun moveTokens(from: List<Int>, to: Int) {
        if (from.isEmpty()) return
        val removingTokens = mutableListOf<AssetSettingsState>()
        from.forEach {
            val itemToken = curAssetList.removeAt(it)
            removingTokens.add(itemToken)
        }
        curAssetList.addAll(to, removingTokens.reversed())
    }

    // Each save writes every position. While one is running, keep only the latest
    // request and take its snapshot from the full list when storage is ready.
    private suspend fun saveOrders(account: SoraAccount) {
        var saved: Map<String, Int>? = null
        for (request in orderRequests) {
            try {
                if (request == SaveOrder.CLOSE) {
                    // Popping clears the view model and would cancel edits still in storage.
                    val editsSaved = pendingEdits.awaitAll().all { it }
                    pendingEdits.clear()
                    if (!editsSaved) {
                        closing = false
                        continue
                    }
                    applyFavoriteOrder()
                }
                val order = buildMap(curAssetList.size) {
                    curAssetList.forEachIndexed { index, asset -> put(asset.token.id, index) }
                }
                if (order.isNotEmpty() && order != saved) {
                    assetsInteractor.updateAssetPositions(order, account)
                    currentCoroutineContext().ensureActive()
                    saved = order
                }
                if (request == SaveOrder.CLOSE) {
                    refreshBalances(account)
                    currentCoroutineContext().ensureActive()
                    closeWhenInFront()
                    return
                }
            } catch (error: Exception) {
                // A cancelled screen must stop. A single cancelled request can be retried.
                currentCoroutineContext().ensureActive()
                // Storage might have committed before it reported the failure.
                saved = null
                if (request == SaveOrder.CLOSE) {
                    closing = false
                    filterAndUpdateAssetsList()
                }
                onError(error)
            }
        }
    }

    /** The edits are saved. A node that fails or does not answer must not keep the screen open. */
    private suspend fun refreshBalances(account: SoraAccount) {
        try {
            withTimeoutOrNull(BALANCE_WAIT_MILLIS) { assetsInteractor.updateBalanceVisibleAssets(account) }
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
        }
    }

    private fun closeWhenInFront() {
        showWhenInFront {
            assetsRouter.popBackStackFragment()
            true
        }
    }
}
