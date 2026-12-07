package com.familyguard.child.service

import android.os.Build
import android.telecom.Call
import android.telecom.CallScreeningService
import android.telephony.PhoneNumberUtils
import com.familyguard.child.data.Store

class CallFilter : FamilyGuardCallScreeningService()

open class FamilyGuardCallScreeningService : CallScreeningService() {
    override fun onScreenCall(details: Call.Details) {
        val number = details.handle?.schemeSpecificPart.orEmpty()
        val block =
            runCatching {
                    if (
                        !ControlForegroundService.running ||
                            !Store.sec(this).getBoolean("enabled", false) ||
                            number.isBlank() ||
                            PhoneNumberUtils.isEmergencyNumber(number) ||
                            (Build.VERSION.SDK_INT >= 29 &&
                                details.callDirection != Call.Details.DIRECTION_INCOMING)
                    )
                        return@runCatching false
                    val rule =
                        Store.rules(this).find {
                            PhoneNumberUtils.normalizeNumber(it.phone_number) ==
                                PhoneNumberUtils.normalizeNumber(number)
                        }
                    when (Store.sec(this).getString("mode", "off")) {
                        "block_list" -> rule?.rule_type == "block"
                        "allow_only" -> rule?.rule_type != "allow"
                        else -> false
                    }
                }
                .getOrDefault(false)
        respondToCall(
            details,
            CallResponse.Builder().setDisallowCall(block).setRejectCall(block).build(),
        )
        if (block && Store.sec(this).getBoolean("callReportConsent", false)) {
            val normalized = PhoneNumberUtils.normalizeNumber(number)
            if (normalized.matches(Regex("""\+?[0-9]{1,32}"""))) {
                com.familyguard.child.data.Journal.report(this, "blocked_call", normalized)
            }
        }
    }
}
