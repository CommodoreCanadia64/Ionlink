package app.ioniq5.bluelink

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CarTest {
    private val car = Vehicle("1", "car", "Test", 2025, null)
    private fun act(state: String, at: Long) = JSONObject().put("action", "lock").put("state", state).put("at", at)

    @Test fun lockedIsSaidOnlyWhenTheCarSaidSo() {
        assertEquals("Locked", Model.outcome("done", "Locked", "Lock", ""))
        for (s in listOf("running", "unknown", "sent", "failed", "")) assertNotEquals("Locked", Model.outcome(s, "Locked", "Lock", ""))
    }

    @Test fun aLongCommandStaysBusyAndAFrozenOneEnds() {
        assertTrue(Model.busy(act("running", 1000), 1000 + 200))      // photos: over three minutes
        assertFalse(Model.busy(act("running", 1000), 1000 + 700))
        assertFalse(Model.busy(act("done", 1000), 1001))
        assertFalse(Model.busy(null, 1))
    }

    /** a failed check only marks the last report, and the next light one keeps what it doesn't ask for */
    @Test fun aFailedCheckKeepsTheDetails() {
        val old = JSONObject().put("ok", false).put("error", "no connection").put("model", "Test").put("lat", 10.0).put("lon", 20.0).put("limitAC", 80).put("limitDC", 90)
            .put("odometer", 12000).put("service", JSONObject().put("nextOdo", 16000)).put("trips", JSONArray().put(JSONObject().put("km", 5))).put("report", JSONObject().put("id", 7))
        val s = CarParse.build(JSONObject().put("doorLock", true), null, null, null, car, old, report = old.optJSONObject("report"))
        assertTrue(s.getBoolean("ok")); assertFalse(s.has("error")); assertTrue(s.getBoolean("locked"))
        assertEquals(10.0, s.getDouble("lat"), 0.0); assertEquals(16000, s.getJSONObject("service").getInt("nextOdo")); assertEquals(7, s.getJSONObject("report").getInt("id"))
        assertEquals(1, s.getJSONArray("trips").length()); assertEquals(80, s.getInt("limitAC")); assertEquals(90, s.getInt("limitDC"))
    }

    @Test fun aFastChargeEndsAtItsOwnLimit() {
        assertEquals("Charged to 80%" to "Charging finished at your 80% fast-charge limit.", Notifier.chargeEnd(80, true, 100, 80, true))
        assertEquals("Charging stopped at 80%", Notifier.chargeEnd(80, false, 100, 80, true).first)
        assertEquals("Still plugged in.", Notifier.chargeEnd(80, false, null, null, true).second)
    }
}
