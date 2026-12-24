package code.name.monkey.retromusic.streaming.account

internal enum class AccountConsentTarget { ANDROID_PERMISSION, PROVIDER_PERMISSION, PROVIDER_RECOVERY }

/** Only the platform credential grant may leave the selected provider's package. */
internal fun accountConsentTarget(
    packageName: String?, className: String?, providerPackage: String
): AccountConsentTarget {
    if (packageName == "android" && className == "android.accounts.GrantCredentialsPermissionActivity") {
        return AccountConsentTarget.ANDROID_PERMISSION
    }
    if (packageName != providerPackage || className.isNullOrBlank()) {
        throw AccountAccessException(AccountFailure.PROVIDER)
    }
    return if (className == "org.microg.gms.auth.AskPermissionActivity") AccountConsentTarget.PROVIDER_PERMISSION
    else AccountConsentTarget.PROVIDER_RECOVERY
}

internal data class AccountConsentIdentity(val name: String?, val type: String?, val scope: String?)

internal fun requireAccountConsentIdentity(actual: AccountConsentIdentity, expected: AccountConsentIdentity) {
    if (actual != expected) throw AccountAccessException(AccountFailure.PROVIDER)
}
