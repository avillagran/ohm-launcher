package cl.villagranquiroz.ohm_launcher

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** TEMPORARY local probe: copy as OwlProbe<X>Test.kt, set OUT, delete before finishing. */
class OwlProbeCTest {
    private val OUT = "/var/tmp/owl-probe-C.txt"
    @Test fun probe() {
        val dir = File("/var/tmp/omalauncher-upstream/store")
        assumeTrue(dir.isDirectory)
        val reasons = HashMap<String, Int>(); val ok = mutableListOf<String>()
        dir.listFiles()!!.sortedBy { it.name }.forEach { f ->
            val reason = try {
                val w = OwlWidgetProgram.compile(f.readText())
                w.evaluate(OwlWidgetProgram.Snapshot(1.7e9)) { 0 }
                ok += f.name; "OK"
            } catch (e: OwlWidgetCapabilityException) { e.capability }
            catch (e: Throwable) { "error: " + (e.message ?: e.javaClass.simpleName).take(80) }
            reasons[reason] = (reasons[reason] ?: 0) + 1
        }
        File(OUT).writeText(reasons.entries.sortedByDescending { it.value }.joinToString("\n") { "${it.value}\t${it.key}" } +
            "\nOK:\n" + ok.joinToString("\n"))
    }
}
