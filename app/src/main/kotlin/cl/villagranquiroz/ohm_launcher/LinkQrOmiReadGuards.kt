package cl.villagranquiroz.ohm_launcher

import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException

/** Shared predicates for the active foreground-only Omi reader; these never grant access. */
internal object LinkQrOmiReadGuards {
    const val CATALOG_TTL_MILLIS = 12_000L

    fun catalogFresh(
        foreground: Boolean,
        sameSession: Boolean,
        leaseCurrent: Boolean,
        catalogAt: Long,
        now: Long,
    ): Boolean = foreground && sameSession && leaseCurrent && catalogAt > 0 &&
        now >= catalogAt && now - catalogAt in 0..CATALOG_TTL_MILLIS

    fun sameTarget(first: LinkQrHerdrAgent?, second: LinkQrHerdrAgent): Boolean =
        first != null && first.key == second.key && first.instance == second.instance &&
            first.session == second.session && first.owner == second.owner

    fun currentAgent(catalog: List<LinkQrHerdrInstance>, target: LinkQrHerdrAgent): LinkQrHerdrAgent? =
        catalog.firstOrNull { it.id == target.instance && it.session == target.session &&
            it.online && !it.dirty && !it.gap }?.agents?.singleOrNull { sameTarget(it, target) }

    fun isTransientReadFailure(error: Throwable): Boolean {
        val chain = mutableListOf<Throwable>()
        var current: Throwable? = error
        while (current != null) {
            if (chain.size == 16 || chain.any { it === current }) return false
            chain.add(current)
            current = current.cause
        }
        if (chain.any { it is CertificateException || it is SSLException ||
                it is IllegalArgumentException || it is SecurityException }) return false
        return chain.any { it is SocketTimeoutException || it is ConnectException ||
            it is NoRouteToHostException || it is SocketException || it is UnknownHostException }
    }
}
