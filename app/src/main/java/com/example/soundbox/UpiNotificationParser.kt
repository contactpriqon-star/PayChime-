package com.example.soundbox

import com.example.data.model.ParsedUpiEvent
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToLong

object UpiNotificationParser {

    val KNOWN_UPI_PACKAGES: Map<String, String> = mapOf(
        "com.google.android.apps.nbu.paisa.user" to "Google Pay",
        "com.google.android.apps.nbu.paisa.merchant" to "GPay Business",
        "com.phonepe.app" to "PhonePe",
        "com.phonepe.app.business" to "PhonePe Business",
        "net.one97.paytm" to "Paytm",
        "com.paytm.business" to "Paytm Business",
        "in.org.npci.upiapp" to "BHIM UPI",
        "com.bharatpe.app" to "BharatPe",
        "in.amazon.mShop.android.shopping" to "Amazon Pay",
        "com.whatsapp" to "WhatsApp Pay",
        "com.dreamplug.androidapp" to "CRED UPI",
        "com.mobikwik_new" to "MobiKwik",
        "com.freecharge.android" to "Freecharge",
        "com.csam.icici.bank.imobile" to "iMobile UPI",
        "com.snapwork.hdfc" to "HDFC UPI",
        "com.sbi.lotusintouch" to "YONO UPI",
        "com.axis.mobile" to "Axis UPI",
    )

    private val CREDIT_KEYWORDS = listOf(
        "received", "credited", "paid you", "sent you", "payment of",
        "has paid", "deposited", "settled", "collected", "upi credit",
        "प्राप्त", "जमा",
    )

    private val DEBIT_OR_NOISE_KEYWORDS = listOf(
        "debited", "sent to", "paid to", "requested", "collect request",
        "failed", "declined", "expired", "otp", "one time password",
        "bill due", "cashback offer", "scratch card", "autopay mandate",
    )

    private val AMOUNT_REGEX = Regex(
        """(?:₹|rs\.?|inr)\s*([0-9]{1,3}(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})?|[0-9]+(?:\.[0-9]{1,2})?)""",
        RegexOption.IGNORE_CASE
    )

    private val PAYER_FROM_REGEX = Regex(
        """(?:from|by)\s+([A-Za-z][A-Za-z0-9 .'\-]{1,42})(?:\s+(?:via|on|using|to|upi|ref|utr|at|\(|$)|[.,!]|$)""",
        RegexOption.IGNORE_CASE
    )

    private val PAYER_PAID_YOU_REGEX = Regex(
        """^([A-Za-z][A-Za-z0-9 .'\-]{1,42})\s+(?:paid you|has paid|sent you)""",
        RegexOption.IGNORE_CASE
    )

    private val VPA_REGEX = Regex("""([a-zA-Z0-9.\-_]{2,40}@[a-zA-Z]{2,20})""")

    private val UTR_REGEX = Regex(
        """(?:utr|ref(?:erence)?(?:\s*no\.?|\s*id)?|txn(?:\s*id)?|rrn)\s*[:#\-]?\s*([A-Za-z0-9]{8,24})""",
        RegexOption.IGNORE_CASE
    )

    // Sliding window deduplication cache: signature -> timestampMs
    private val recentSignatures = ConcurrentHashMap<String, Long>()
    private const val DEDUP_WINDOW_MS = 45_000L

    fun parseNotification(
        packageName: String,
        title: String,
        body: String,
        allowGenericText: Boolean = false,
    ): ParsedUpiEvent? {
        val combined = listOf(title.trim(), body.trim()).filter { it.isNotBlank() }.joinToString(" — ")
        if (combined.isBlank()) return null

        val lower = combined.lowercase(Locale.ROOT)
        val knownApp = KNOWN_UPI_PACKAGES[packageName]

        // Must either be from a known UPI package or explicitly mention UPI/VPA/credit keywords
        val mentionsUpi = lower.contains("upi") || VPA_REGEX.containsMatchIn(combined)
        if (knownApp == null && !mentionsUpi && !allowGenericText) return null

        // Filter out debits, payment requests, OTPs, promotional messages
        if (DEBIT_OR_NOISE_KEYWORDS.any { lower.contains(it) }) return null
        if (!CREDIT_KEYWORDS.any { lower.contains(it) }) return null

        val amountMatch = AMOUNT_REGEX.find(combined) ?: return null
        val rawNumber = amountMatch.groupValues[1].replace(",", "")
        val rupees = rawNumber.toDoubleOrNull() ?: return null
        val amountPaise = (rupees * 100.0).roundToLong()
        if (amountPaise <= 0L || amountPaise > 10_000_000_000L) return null

        val vpa = VPA_REGEX.find(combined)?.groupValues?.getOrNull(1)
        val extractedPayer = PAYER_PAID_YOU_REGEX.find(combined)?.groupValues?.getOrNull(1)?.trim()
            ?: PAYER_FROM_REGEX.find(combined)?.groupValues?.getOrNull(1)?.trim()
            ?: vpa?.substringBefore("@")?.replace('.', ' ')
                ?.split(' ')
                ?.filter { it.isNotBlank() }
                ?.joinToString(" ") { it.replaceFirstChar { ch -> ch.titlecase(Locale.ROOT) } }
            ?: "UPI Customer"

        val extractedUtr = UTR_REGEX.find(combined)?.groupValues?.getOrNull(1)
        val now = System.currentTimeMillis()
        val utr = extractedUtr ?: "UPI${now.toString().takeLast(10)}"

        val upiApp = knownApp ?: inferAppFromText(lower)

        val stableRef = extractedUtr?.takeLast(8) ?: "${upiApp.lowercase(Locale.ROOT)}|${combined.hashCode()}"
        val dedupKey = "${amountPaise}|${extractedPayer.lowercase(Locale.ROOT)}|$stableRef"
        val previous = recentSignatures[dedupKey]
        if (!allowGenericText && previous != null && (now - previous) < DEDUP_WINDOW_MS) {
            return null
        }
        recentSignatures[dedupKey] = now
        if (recentSignatures.size > 100) {
            recentSignatures.entries.removeIf { (_, ts) -> now - ts > DEDUP_WINDOW_MS * 2 }
        }

        return ParsedUpiEvent(
            amountPaise = amountPaise,
            payerName = extractedPayer.take(100),
            payerVpa = vpa?.take(100),
            upiApp = upiApp.take(40),
            utrNumber = utr.take(64),
            rawSnippet = combined.take(280),
            timestampMs = now,
        )
    }

    private fun inferAppFromText(lower: String): String = when {
        lower.contains("gpay") || lower.contains("google pay") -> "Google Pay"
        lower.contains("phonepe") -> "PhonePe"
        lower.contains("paytm") -> "Paytm"
        lower.contains("bhim") -> "BHIM UPI"
        lower.contains("bharatpe") -> "BharatPe"
        lower.contains("amazon") -> "Amazon Pay"
        lower.contains("whatsapp") -> "WhatsApp Pay"
        lower.contains("cred") -> "CRED UPI"
        else -> "UPI App"
    }
}
