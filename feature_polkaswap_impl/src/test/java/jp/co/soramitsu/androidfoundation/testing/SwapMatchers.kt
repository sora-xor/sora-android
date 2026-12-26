package jp.co.soramitsu.androidfoundation.testing

import org.mockito.kotlin.anyOrNull

inline fun <reified T : Any> anyNonNull(): T = anyOrNull()
