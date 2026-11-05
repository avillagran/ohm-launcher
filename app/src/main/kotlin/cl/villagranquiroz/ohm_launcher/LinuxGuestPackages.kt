package cl.villagranquiroz.ohm_launcher

import dev.omalauncher.widgets.lang.shQuote

/**
 * A widget's `requires { pacman: [...] }`: which packages are missing, and the install
 * command (a full sync, never a partial upgrade), as Omalauncher's linux/Shell.kt does (MIT).
 */
internal object LinuxGuestPackages {
    /** Package names end up in a shell command, so the pattern is strict (as upstream's Schema.MANAGERS). */
    private val NAME = Regex("[a-z0-9@_+][a-z0-9@._+-]*")
    const val CLEAN_CACHE = "rm -rf /var/cache/pacman/pkg/*"

    /** The pacman packages [requires] declares, validated again here; other managers are rejected. */
    fun pacmanPackages(requires: Map<String, List<String>>): List<String> {
        requires.keys.firstOrNull { it != "pacman" }?.let { throw IllegalArgumentException("unsupported package manager: $it") }
        val names = requires["pacman"].orEmpty().distinct()
        names.firstOrNull { !NAME.matches(it) || it.length > 128 }?.let { throw IllegalArgumentException("invalid package name: $it") }
        return names
    }

    fun installScript(packages: Collection<String>, refresh: Boolean = false): String {
        require(packages.isNotEmpty() && packages.all { NAME.matches(it) })
        return "pacman -Sy${if (refresh) "y" else ""}u --noconfirm --needed ${packages.joinToString(" ") { shQuote(it) }} && $CLEAN_CACHE"
    }

    /**
     * Installed names from the local database's directory names, `name-pkgver-pkgrel`, where
     * neither version part contains a dash.
     */
    fun installedNames(entries: Collection<String>): Set<String> = entries.mapNotNullTo(HashSet()) { entry ->
        val name = entry.substringBeforeLast('-', "").substringBeforeLast('-', "")
        name.takeIf { it.isNotEmpty() }
    }

    fun missing(requested: List<String>, installed: Set<String>): List<String> = requested.filter { it !in installed }
}
