package com.infiguard.app.overlay

import com.infiguard.app.consensus.CallVerdict

enum class AfterCallAction {
    BLOCK_LOCALLY, REPORT_SPAM_POW, SUGGEST_COMMUNITY_NAME, SAVE_TO_CONTACTS, MARK_SAFE_ALLOWLIST, OPEN_WHATSAPP
}

data class PostCallUiModel(
    val e164: String,
    val titleName: String,
    val subtitle: String,
    val suggestedActions: List<AfterCallAction>
)

object PostCallSuggestionEngine {
    fun buildSuggestions(
        e164: String,
        resolvedName: String?,
        verdict: CallVerdict,
        callDurationSec: Long,
        wasAnswered: Boolean
    ): PostCallUiModel {
        val actions = mutableListOf<AfterCallAction>()
        when {
            verdict == CallVerdict.WARN || (wasAnswered && callDurationSec in 1..15) -> {
                actions += AfterCallAction.REPORT_SPAM_POW
                actions += AfterCallAction.BLOCK_LOCALLY
                actions += AfterCallAction.SUGGEST_COMMUNITY_NAME
            }
            wasAnswered && callDurationSec > 20 -> {
                actions += AfterCallAction.SAVE_TO_CONTACTS
                if (resolvedName == null) actions += AfterCallAction.SUGGEST_COMMUNITY_NAME
                actions += AfterCallAction.MARK_SAFE_ALLOWLIST
                actions += AfterCallAction.OPEN_WHATSAPP
            }
            else -> {
                actions += AfterCallAction.BLOCK_LOCALLY
                actions += AfterCallAction.REPORT_SPAM_POW
                actions += AfterCallAction.SAVE_TO_CONTACTS
            }
        }
        val subtitle = when {
            !wasAnswered -> "Missed call • Unknown number"
            callDurationSec > 0 -> "Call ended • ${callDurationSec}s"
            else -> "Call ended"
        }
        return PostCallUiModel(e164, resolvedName ?: e164, subtitle, actions)
    }
}
