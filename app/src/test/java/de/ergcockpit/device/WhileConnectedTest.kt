package de.ergcockpit.device

import de.ergcockpit.core.engine.LinkState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Die Sensorseite zeigt Messwerte nur, solange das Gerät verbunden ist. */
@OptIn(ExperimentalCoroutinesApi::class)
class WhileConnectedTest {

    @Test
    fun `nach dem Trennen bleibt kein alter Wert stehen`() = runTest(UnconfinedTestDispatcher()) {
        val state = MutableStateFlow(LinkState.DISCONNECTED)
        val data = MutableSharedFlow<Int>()
        val last = data.whileConnected(state).stateIn(backgroundScope, SharingStarted.Eagerly, null)
        assertNull(last.value)

        state.value = LinkState.CONNECTED
        assertNull("verbunden, aber noch kein Paket", last.value)
        data.emit(112)
        data.emit(113)
        assertEquals(113, last.value)

        state.value = LinkState.RECONNECTING
        assertNull("Verbindung weg", last.value)
        data.emit(114)
        assertNull("Pakete ohne stehende Verbindung zählen nicht", last.value)

        state.value = LinkState.CONNECTED
        assertNull("der alte Wert kommt nicht zurück", last.value)
        data.emit(95)
        assertEquals(95, last.value)
    }
}
