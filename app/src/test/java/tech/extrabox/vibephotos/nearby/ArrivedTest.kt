package tech.extrabox.vibephotos.nearby

import java.net.InetAddress
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.extrabox.vibephotos.localsend.Peer

class ArrivedTest {
    private val done = SendState.Done(sent = 1, skipped = 0)

    private fun sends(vararg states: Pair<String, SendState>) = states.associate { (name, state) ->
        val peer = Peer(name, name, InetAddress.getLoopbackAddress(), 1, true, null, null, 0)
        name to Sending(peer, Payload.Text("hello"), state)
    }

    @Test
    fun everyDeviceHasToBeDone() {
        assertTrue(sends("laptop" to done).arrivedAt(setOf("laptop")))
        assertTrue(sends("laptop" to done, "phone" to done).arrivedAt(setOf("laptop", "phone")))
        assertFalse(sends("laptop" to done, "phone" to SendState.Waiting).arrivedAt(setOf("laptop", "phone")))
    }

    @Test
    fun whatWentWrongStaysOnScreen() {
        listOf(SendState.Failed("No answer"), SendState.NeedsPin(wrong = true), SendState.Done(sent = 1, skipped = 1)).forEach {
            assertFalse(sends("laptop" to done, "phone" to it).arrivedAt(setOf("laptop", "phone")))
        }
    }

    @Test
    fun transfersFromBeforeDoNotCount() {
        assertFalse(sends("laptop" to done).arrivedAt(emptySet()))
        assertFalse(sends("laptop" to done).arrivedAt(setOf("phone")))
        assertTrue(sends("laptop" to done, "phone" to SendState.Preparing).arrivedAt(setOf("laptop")))
    }

    @Test
    fun aStoppedTransferDoesNotHoldUpTheOthers() {
        // A stopped transfer is gone from the list.
        assertFalse(sends().arrivedAt(setOf("laptop")))
        assertTrue(sends("laptop" to done).arrivedAt(setOf("laptop", "phone")))
    }
}
