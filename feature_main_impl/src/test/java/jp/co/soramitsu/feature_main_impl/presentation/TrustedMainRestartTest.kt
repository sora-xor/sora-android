package jp.co.soramitsu.feature_main_impl.presentation

import jp.co.soramitsu.common.presentation.compose.neon.safemode.WalletSessionState
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TrustedMainRestartTest {
    @Before
    fun openWallet() {
        TrustedMainRestart.consume(null)
        WalletSessionState.markUnlocked()
    }

    @After
    fun lockWallet() = WalletSessionState.markLocked()

    @Test
    fun `a restart skips the PIN once and the same action from the task asks for it`() {
        TrustedMainRestart.grant(LANGUAGE)

        assertTrue(TrustedMainRestart.consume(LANGUAGE))
        assertFalse(TrustedMainRestart.consume(LANGUAGE))
    }

    @Test
    fun `an action delivered after process death has nothing granted and asks for the PIN`() {
        assertFalse(TrustedMainRestart.consume(LANGUAGE))
        assertFalse(TrustedMainRestart.consume(ACCOUNT_ADDED))
    }

    @Test
    fun `another start does not use a restart granted for a different action`() {
        TrustedMainRestart.grant(LANGUAGE)

        assertFalse(TrustedMainRestart.consume(ACCOUNT_ADDED))
        assertFalse(TrustedMainRestart.consume(LANGUAGE))
    }

    @Test
    fun `a normal start clears a restart that never arrived`() {
        TrustedMainRestart.grant(ACCOUNT_ADDED)

        assertFalse(TrustedMainRestart.consume(null))
        assertFalse(TrustedMainRestart.consume(ACCOUNT_ADDED))
    }

    @Test
    fun `a locked wallet asks for the PIN whatever was granted before`() {
        TrustedMainRestart.grant(THEME)
        WalletSessionState.markLocked()

        assertFalse(TrustedMainRestart.consume(THEME))
    }

    @Test
    fun `a restart used up while the wallet was locked does not count after the PIN`() {
        TrustedMainRestart.grant(THEME)
        WalletSessionState.markLocked()
        TrustedMainRestart.consume(THEME)
        WalletSessionState.markUnlocked()

        assertFalse(TrustedMainRestart.consume(THEME))
    }

    private companion object {
        const val THEME = "theme"
        const val LANGUAGE = "language"
        const val ACCOUNT_ADDED = "account added"
    }
}
