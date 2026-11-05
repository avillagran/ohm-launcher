package cl.villagranquiroz.ohm_launcher

import dev.omalauncher.widgets.lang.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class OwlCoreAnimationTest {
    private class Platform(var now: Long = 1_700_000_000_000L, var time: Double = 0.0) : OwlRuntimePlatform {
        val stops = mutableListOf<String>()
        override fun nowMillis() = now
        override fun theme(name: String): Int? = 0xFF112233.toInt()
        override fun post(task: () -> Unit) = task()
        override fun postDelayed(delayMillis: Long, task: () -> Unit): Any = Unit
        override fun cancel(token: Any) = Unit
        override fun background(task: () -> Unit) = Unit
        override fun http(url: String, headers: Map<String, String>, timeoutMillis: Int) = OwlHttpResult(-1, "", "offline")
        override fun perform(name: String, args: List<Value>, fromTrigger: Boolean) = false
        override fun invalidate() = Unit
        override fun animationTime() = time
    }

    @Test fun tweenAndSpringSpecsParseWithUpstreamDefaults() {
        val r = OwlWidgetRuntime(OwlWidgetProgram.compile("""
            widget "a" {
              state on = false
              Column {
                Text { text: "x"; opacity: on ? 1 : 0; animate opacity: tween(250ms, "out") }
                Ring { value: 0.4; animate value: spring() }
                Box { animate scale: spring(0.3, 900); scale: 2 }
                Text { text: "y"; animate color: tween() }
              }
            }
        """.trimIndent()).program, Platform())
        val nodes = r.render().single().children
        val tween = OwlAnimSpec.parse(nodes[0].animations.getValue("opacity"))
        assertEquals(OwlAnimSpec.Tween(250, "out"), tween)
        assertEquals(OwlAnimSpec.Spring(0.6, 300.0), OwlAnimSpec.parse(nodes[1].animations.getValue("value")))
        assertEquals(OwlAnimSpec.Spring(0.3, 900.0), OwlAnimSpec.parse(nodes[2].animations.getValue("scale")))
        assertEquals(OwlAnimSpec.Tween(300, "ease"), OwlAnimSpec.parse(nodes[3].animations.getValue("color")))
        // Not an object (an error evaluated to null): a default spring, as upstream.
        assertEquals(OwlAnimSpec.Spring(0.6, 300.0), OwlAnimSpec.parse(Null))
        assertEquals(OwlAnimSpec.Spring(0.6, 300.0), OwlAnimSpec.parse(Obj(mapOf("type" to Str("spring"), "damping" to Num(-1.0), "stiffness" to Num(0.0)))))
    }

    @Test fun tweensStartAtZeroEndAtOneAndEaseAsNamed() {
        for (easing in listOf("linear", "in", "out", "ease")) {
            val t = OwlAnimSpec.Tween(300, easing)
            assertEquals(0f, t.at(0f), 1e-4f)
            assertEquals(1f, t.at(1f), 1e-4f)
        }
        assertEquals(0.5f, OwlAnimSpec.Tween(300, "linear").at(0.5f), 1e-4f)
        assertTrue("in starts slow", OwlAnimSpec.Tween(300, "in").at(0.25f) < 0.25f)
        assertTrue("out starts fast", OwlAnimSpec.Tween(300, "out").at(0.25f) > 0.25f)
        // Monotone.
        var last = 0f
        for (i in 0..100) { val v = OwlAnimSpec.Tween(300, "ease").at(i / 100f); assertTrue(v >= last - 1e-5f); last = v }
    }

    @Test fun springsOvershootWhenUnderdampedAndSettleAtOne() {
        val bouncy = OwlAnimSpec.Spring(0.3, 300.0)
        val samples = (0..200).map { bouncy.at(it / 200f) }
        assertTrue("an underdamped spring overshoots", samples.max() > 1.05f)
        assertEquals(1f, bouncy.at(1f), 0f)
        assertTrue(abs(bouncy.at(0.98f) - 1f) < 0.01f)
        val critical = OwlAnimSpec.Spring(1.0, 300.0)
        assertTrue((0..200).all { critical.at(it / 200f) <= 1.0001f })
        val over = OwlAnimSpec.Spring(2.0, 300.0)
        assertTrue((0..200).all { over.at(it / 200f) <= 1.0001f })
        assertTrue(OwlAnimSpec.Spring(0.0, 300.0).durationMillis <= 3_000L)
        assertTrue(OwlAnimSpec.Spring(0.6, 300.0).durationMillis in 300L..1_500L)
    }

    @Test fun colorsInterpolatePerChannelAndClampOvershoot() {
        assertEquals(0xFF808080.toInt(), OwlAnimSpec.lerpColor(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 128f / 255f))
        assertEquals(0xFFFFFFFF.toInt(), OwlAnimSpec.lerpColor(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 1.3f))
        assertEquals(0x00000000, OwlAnimSpec.lerpColor(0x00000000, 0xFFFFFFFF.toInt(), -0.2f))
    }

    @Test fun timeReadsAreTrackedForTheFrameClock() {
        val platform = Platform(time = 2.5)
        val r = OwlWidgetRuntime(OwlWidgetProgram.compile("widget { Text { text: \"t=${'$'}{time}\" } }").program, platform)
        assertTrue(r.program.animated)
        assertFalse(r.timeRead)
        assertEquals("t=2.5", r.render().single().props.getValue("text").text())
        assertTrue(r.timeRead)
    }

    @Test fun animatableNamesMatchUpstream() {
        assertEquals(setOf("opacity", "rotation", "scale", "offset", "value", "color", "background"), OwlAnimSpec.ANIMATABLE)
        OwlWidgetProgram.compile("widget { meta { owl: 13 }; Box { offset: [1, 2]; animate offset: spring(); background: \"#ff0000\"; animate background: tween(200ms) } }")
    }
}
