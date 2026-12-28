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

package jp.co.soramitsu.feature_account_impl.di

import android.app.KeyguardManager
import android.content.Context
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneScreenLockProviderTest {
    private val context = mockk<Context>()
    private val lock = AccountFeatureModule().providePhoneScreenLock(context)

    @Test
    fun `a missing Keyguard service interrupts the query and the same lock can retry`() {
        every { context.getSystemService(KeyguardManager::class.java) } returns null
        assertThrows(IllegalStateException::class.java) { lock.isSet() }

        val keyguard = mockk<KeyguardManager>()
        every { context.getSystemService(KeyguardManager::class.java) } returns keyguard
        every { keyguard.isDeviceSecure } returns true andThen false
        assertTrue(lock.isSet())
        assertFalse(lock.isSet())
    }

    @Test
    fun `an exception while reading the screen lock reaches the caller`() {
        val failure = IllegalStateException("Keyguard unavailable")
        val keyguard = mockk<KeyguardManager>()
        every { context.getSystemService(KeyguardManager::class.java) } returns keyguard
        every { keyguard.isDeviceSecure } throws failure

        assertSame(failure, assertThrows(IllegalStateException::class.java) { lock.isSet() })
    }
}
