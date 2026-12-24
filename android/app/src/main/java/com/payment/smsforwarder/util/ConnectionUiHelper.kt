package com.payment.smsforwarder.util

import android.text.format.DateUtils
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.payment.smsforwarder.R
import com.payment.smsforwarder.data.model.ConnectionPhase
import com.payment.smsforwarder.data.model.EndpointConnectionState

object ConnectionUiHelper {

    fun bindPill(pill: TextView, state: EndpointConnectionState, connectedPrefix: String = "Connected") {
        val ctx = pill.context
        when (state.phase) {
            ConnectionPhase.CONNECTED -> {
                val liveTag = if (state.isLiveStream) " · LIVE" else ""
                pill.text = "● $connectedPrefix$liveTag"
                pill.setTextColor(ContextCompat.getColor(ctx, R.color.accent_green))
                pill.setBackgroundResource(R.drawable.bg_pill_connected)
            }
            ConnectionPhase.CONNECTING -> {
                pill.text = "● Connecting..."
                pill.setTextColor(ContextCompat.getColor(ctx, R.color.accent_amber))
                pill.setBackgroundResource(R.drawable.bg_pill_pending)
            }
            ConnectionPhase.UNVERIFIED -> {
                pill.text = "● Unverified"
                pill.setTextColor(ContextCompat.getColor(ctx, R.color.accent_amber))
                pill.setBackgroundResource(R.drawable.bg_pill_pending)
            }
            ConnectionPhase.ERROR -> {
                pill.text = "● Connection Error"
                pill.setTextColor(ContextCompat.getColor(ctx, R.color.accent_red))
                pill.setBackgroundResource(R.drawable.bg_pill_error)
            }
            ConnectionPhase.PAUSED -> {
                pill.text = "● Paused"
                pill.setTextColor(ContextCompat.getColor(ctx, R.color.neutral_gray))
                pill.setBackgroundResource(R.drawable.bg_pill_neutral)
            }
            ConnectionPhase.NOT_CONFIGURED -> {
                pill.text = "● Not Connected"
                pill.setTextColor(ContextCompat.getColor(ctx, R.color.neutral_gray))
                pill.setBackgroundResource(R.drawable.bg_pill_neutral)
            }
        }
    }

    fun formatSubtitle(state: EndpointConnectionState): String {
        val timePart = state.verifiedAtMs?.takeIf { it > 0L }?.let { ms ->
            val rel = DateUtils.getRelativeTimeSpanString(
                ms,
                System.currentTimeMillis(),
                DateUtils.MINUTE_IN_MILLIS
            )
            " · Verified $rel"
        } ?: ""

        return when (state.phase) {
            ConnectionPhase.CONNECTED -> "${state.targetLabel}$timePart"
            ConnectionPhase.ERROR -> "${state.targetLabel} — ${state.detail}"
            ConnectionPhase.NOT_CONFIGURED -> state.detail
            else -> "${state.targetLabel} · ${state.detail}"
        }
    }
}
