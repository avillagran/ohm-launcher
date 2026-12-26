package cl.villagranquiroz.ohm_launcher

/** Reject unrelated/legacy QR data without logging or granting any authority. */
internal object LinkQrLivePayload {
    fun accepts(value: String): Boolean {
        if (value.length > 2048 || !LinkPairQr.hasSupportedPrefix(value)) return false
        return try {
            LinkPairQr.parse(value).use { true }
        } catch (_: Exception) { false }
    }
}
