package com.zentro.duoturbo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Telephony

/** Static receiver: runs even when the app is killed and mobile data / Wi-Fi are OFF (SMS only needs the cell radio). */
class SmsRingReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        if (!Prefs.bool(c, "offline", false)) return
        val msgs = Telephony.Sms.Intents.getMessagesFromIntent(i) ?: return
        val body = msgs.joinToString("") { it.messageBody ?: "" }
        val from = msgs.firstOrNull()?.originatingAddress ?: ""
        val code = Prefs.str(c, "code", Prefs.CODE_DEFAULT).ifBlank { Prefs.CODE_DEFAULT }
        if (!body.contains(code, ignoreCase = true)) return
        val partner = Prefs.str(c, "partner")
        fun t(s: String) = s.filter { it.isDigit() }.takeLast(10)
        val trusted = partner.isNotBlank() && t(from).isNotEmpty() && t(from) == t(partner)
        if (!trusted && !Prefs.bool(c, "any", false)) return
        Trigger.ring(c)
    }
}
