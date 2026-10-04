package cl.villagranquiroz.ohm_launcher

import org.json.JSONObject

/** Admission after a bounded read. Expanded envelopes never enlarge other packet types. */
internal object FluxControlFrames {
    const val MAX_HERDR_BYTES = 2 * 1024 * 1024

    fun decode(line: String, dialect: FluxDialect, paired: Boolean, open: Boolean,
               current: Boolean, playStore: Boolean): JSONObject? = runCatching {
        val packet = FluxWire.incoming(line, dialect) ?: return null
        if (playStore && packet.optString("type") !in setOf(FluxWire.PAIR,FluxHerdr.TYPE)) return null
        val size = line.toByteArray(Charsets.UTF_8).size
        val limit = when (packet.optString("type")) {
            FluxHerdr.TYPE -> {
                if (!paired || !open || !current || dialect != FluxDialect.FLUX) return null
                MAX_HERDR_BYTES
            }
            FluxWire.CLIPBOARD -> if (paired) FluxBasicPacket.MAX_CONTROL_BYTES else FluxThemePacket.MAX_PACKET_BYTES
            else -> FluxThemePacket.MAX_PACKET_BYTES
        }
        packet.takeIf { size <= limit }
    }.getOrNull()
}
