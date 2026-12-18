package boardgame.launcher

import javax.jmdns.JmDNS
import javax.jmdns.ServiceInfo

/**
 * Publishes the launcher on the local network via mDNS/DNS-SD on multicast-capable LAN interfaces.
 * JmDNS announces both the `boardgames.local` hostname (A record) and the HTTP service.
 */
class MdnsAdvertiser(
    private val port: Int,
    hostname: String,
    private val txt: Map<String, String> = emptyMap(),
    private val log: (String) -> Unit
) : AutoCloseable {
    private val hostname = normalizeHostname(hostname)
    private val registrations = mutableListOf<Registration>()
    private val lock = Any()

    @Volatile
    var url: String? = null
        private set

    /** Starts advertising. Returns true when at least one LAN interface was registered. */
    fun start(): Boolean {
        val addresses = lanAddresses().filter { it.multicast }
        if (addresses.isEmpty()) {
            log("mDNS: no multicast-capable LAN IPv4 interfaces found")
            return false
        }

        var registered = 0
        val expectedHost = "$hostname.local"
        addresses.forEach { lan ->
            try {
                val jmdns = JmDNS.create(lan.address, hostname)
                val service = ServiceInfo.create(SERVICE_TYPE, SERVICE_INSTANCE, port, 0, 0, txt)
                jmdns.registerService(service)
                synchronized(lock) { registrations += Registration(jmdns, service) }

                val advertisedHost = advertisedHost(jmdns, hostname)
                val advertisedUrl = "http://$advertisedHost:$port"
                if (url == null || advertisedHost.equals(expectedHost, ignoreCase = true)) {
                    url = advertisedUrl
                }
                if (!advertisedHost.equals(expectedHost, ignoreCase = true)) {
                    log("mDNS: hostname $expectedHost is already in use, advertising $advertisedHost on ${lan.interfaceName}")
                }
                log("mDNS: $advertisedUrl (${lan.interfaceName}, ${lan.address.hostAddress})")
                registered++
            } catch (error: Exception) {
                log("mDNS: failed on ${lan.interfaceName} (${lan.address.hostAddress}): ${error.message}")
            }
        }

        if (registered == 0) {
            log("mDNS: service is not advertised")
            return false
        }
        return true
    }

    override fun close() {
        val toClose = synchronized(lock) {
            val copy = registrations.toList()
            registrations.clear()
            copy
        }
        url = null
        toClose.forEach { registration ->
            runCatching { registration.jmdns.unregisterService(registration.service) }
            runCatching { registration.jmdns.close() }
        }
    }

    private fun advertisedHost(jmdns: JmDNS, requested: String): String {
        val name = runCatching { jmdns.name }
            .getOrNull()
            ?.trim()
            ?.trimEnd('.')
            ?.takeIf { it.isNotEmpty() }
            ?: "$requested.local"
        return if (name.endsWith(".local", ignoreCase = true)) name else "$name.local"
    }

    private data class Registration(val jmdns: JmDNS, val service: ServiceInfo)

    companion object {
        const val SERVICE_TYPE = "_boardgames._tcp.local."
        const val SERVICE_INSTANCE = "Boardgames"
        const val DEFAULT_HOSTNAME = "boardgames"

        /** Accepts `boardgames`, `boardgames.` and `boardgames.local` and returns the mDNS label. */
        internal fun normalizeHostname(raw: String): String {
            val trimmed = raw.trim()
                .removeSuffix(".")
                .let { if (it.endsWith(".local", ignoreCase = true)) it.dropLast(".local".length) else it }
                .trim()
                .lowercase()
            return trimmed.ifEmpty { DEFAULT_HOSTNAME }
        }
    }
}
