package io.github.benidrissa.lectio.ui.zoom

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReflowZoomStateTest {
    @Test
    fun `it starts at rest at the size it is given, inside the limits`() {
        assertEquals(1f, ReflowZoomState().committed, 0f)
        assertEquals(2f, ReflowZoomState(2f).committed, 0f)
        assertEquals(4f, ReflowZoomState(9f).committed, 0f)
        assertEquals(1f, ReflowZoomState(Float.NaN).committed, 0f)
        val state = ReflowZoomState()
        assertFalse(state.active)
        assertEquals(1f, state.factor, 0f)
    }

    @Test
    fun `a pinch scales the preview and follows the centre of the fingers`() {
        val state = ReflowZoomState()
        state.begin(Offset(100f, 200f))
        assertTrue(state.active)
        state.update(1.25f, Offset(110f, 220f))
        state.update(1.2f, Offset(120f, 240f))
        assertEquals(1.5f, state.factor, 1e-5f)
        assertEquals(Offset(20f, 40f), state.translation)
        assertEquals(Offset(100f, 200f), state.pivot)
        assertEquals(1.5f, state.target, 1e-5f)
        assertEquals(1f, state.committed, 0f)
    }

    @Test
    fun `the preview never goes past the limits of the setting`() {
        val state = ReflowZoomState(1f)
        state.begin(Offset.Zero)
        state.update(100f, Offset.Zero)
        assertEquals(4f, state.factor, 1e-5f)
        assertEquals(4f, state.target, 1e-5f)
        state.update(0.0001f, Offset.Zero)
        assertEquals(0.8f, state.factor, 1e-5f)
        assertEquals(0.8f, state.target, 1e-5f)
        val big = ReflowZoomState(3f)
        big.begin(Offset.Zero)
        big.update(10f, Offset.Zero)
        assertEquals(4f / 3f, big.factor, 1e-5f)
    }

    @Test
    fun `it drifts only when the preview is far from the layout`() {
        val state = ReflowZoomState()
        state.begin(Offset.Zero)
        state.update(1.4f, Offset.Zero)
        assertFalse(state.drifted())
        state.update(1.1f, Offset.Zero) // 1.54
        assertTrue(state.drifted())
    }

    @Test
    fun `a shrinking pinch drifts below 0,7`() {
        val state = ReflowZoomState(2f)
        state.begin(Offset.Zero)
        state.update(0.75f, Offset.Zero)
        assertFalse(state.drifted())
        state.update(0.9f, Offset.Zero) // 0.675
        assertTrue(state.drifted())
    }

    @Test
    fun `commit drops the preview and goes on from the fingers' new place`() {
        val state = ReflowZoomState()
        state.begin(Offset(100f, 200f))
        state.update(1.6f, Offset(130f, 210f))
        state.commit(1.6f, newCentroid = Offset(130f, 210f))
        assertEquals(1.6f, state.committed, 0f)
        assertEquals(1f, state.factor, 0f)
        assertEquals(Offset.Zero, state.translation)
        assertEquals(Offset(130f, 210f), state.pivot)
        assertTrue(state.active)
        // The pinch continues from the new reference.
        state.update(1.2f, Offset(140f, 215f))
        assertEquals(Offset(10f, 5f), state.translation)
        assertEquals(1.92f, state.target, 1e-4f)
    }

    @Test
    fun `end ends the gesture and keeps the committed size`() {
        val state = ReflowZoomState()
        state.begin(Offset.Zero)
        state.update(1.5f, Offset(5f, 5f))
        state.commit(1.5f)
        state.end()
        assertFalse(state.active)
        assertEquals(1.5f, state.committed, 0f)
        assertEquals(1f, state.factor, 0f)
        assertEquals(Offset.Zero, state.translation)
    }

    @Test
    fun `set replaces the size without a preview and clamps`() {
        val state = ReflowZoomState()
        state.set(2.5f)
        assertEquals(2.5f, state.committed, 0f)
        state.set(50f)
        assertEquals(4f, state.committed, 0f)
        state.set(Float.NaN)
        assertEquals(1f, state.committed, 0f)
        assertEquals(1f, state.factor, 0f)
    }
}
