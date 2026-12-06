package com.infiguard.app.profile

import android.accounts.AccountManager
import android.content.Intent

object GoogleAccountHelper {
    fun createGoogleSignInIntent(): Intent {
        return AccountManager.newChooseAccountIntent(
            null,
            null,
            arrayOf("com.google"),
            null,
            null,
            null,
            null
        )
    }

    fun extractGoogleEmail(data: Intent?): String? {
        return data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)?.takeIf { it.contains("@") }
    }
}
