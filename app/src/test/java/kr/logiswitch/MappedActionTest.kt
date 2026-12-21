package kr.logiswitch

import kr.logiswitch.data.MappedAction
import org.junit.Assert.assertEquals
import org.junit.Test

class MappedActionTest {
    @Test
    fun mappedActionRoundTripAndFallback() {
        for (action in MappedAction.entries) {
            assertEquals(action, MappedAction.fromKey(action.key))
        }
        assertEquals(MappedAction.NONE, MappedAction.fromKey("unknown_key"))
        assertEquals(MappedAction.NONE, MappedAction.fromKey(null))
    }
}
