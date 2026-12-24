package code.name.monkey.retromusic.streaming.account

import org.junit.Assert.*
import org.junit.Test

class AccountConsentPolicyTest {
    private val provider = "app.revanced.android.gms"

    @Test fun onlyExactPlatformCredentialGrantMayLeaveTheProvider() {
        assertEquals(AccountConsentTarget.ANDROID_PERMISSION, accountConsentTarget(
            "android", "android.accounts.GrantCredentialsPermissionActivity", provider))
        for ((packageName, className) in listOf(
            "other.app" to "android.accounts.GrantCredentialsPermissionActivity",
            "android" to "other.Activity",
            null to "android.accounts.GrantCredentialsPermissionActivity",
            provider to null
        )) {
            try {
                accountConsentTarget(packageName, className, provider)
                fail("An unrelated or implicit recovery destination must be rejected")
            } catch (e: AccountAccessException) {
                assertEquals(AccountFailure.PROVIDER, e.failure)
            }
        }
    }

    @Test fun legacyCallerCorrectionIsLimitedToTheProviderPermissionScreen() {
        assertEquals(AccountConsentTarget.PROVIDER_PERMISSION, accountConsentTarget(
            provider, "org.microg.gms.auth.AskPermissionActivity", provider))
        assertEquals(AccountConsentTarget.PROVIDER_RECOVERY, accountConsentTarget(
            provider, "org.microg.gms.auth.login.LoginActivity", provider))
    }

    @Test fun consentMustMatchTheSelectedAccountAndRequestedScope() {
        val expected = AccountConsentIdentity("selected@example.com", "app.revanced", "oauth2:youtube")
        requireAccountConsentIdentity(expected.copy(), expected)
        for (actual in listOf(expected.copy(name = null), expected.copy(name = "other@example.com"),
            expected.copy(type = "com.google"), expected.copy(scope = "oauth2:other"))) {
            try {
                requireAccountConsentIdentity(actual, expected)
                fail("A mismatched account or scope must never be rewritten")
            } catch (e: AccountAccessException) {
                assertEquals(AccountFailure.PROVIDER, e.failure)
                assertEquals("Account request failed", e.message)
                assertNull(e.cause)
            }
        }
    }
}
