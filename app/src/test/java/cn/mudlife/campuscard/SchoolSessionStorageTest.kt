package cn.mudlife.campuscard

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, manifest = Config.NONE, sdk = [36])
class SchoolSessionStorageTest {
    @Test fun unifiedPeriodKeepsLegacySelectionAndOtherAccountsIndependent() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("period_fixture", 0)
        prefs.edit().putString("selected_account", "card-a").putString("bill_period_card-a", "2026-09").apply()
        val session = SessionStore(app) { prefs }
        assertEquals("2026-09", session.billPeriod)
        session.saveUnifiedPeriod("card-a", "2026-10")
        session.saveUnifiedPeriod("card-b", "2026-11")
        val reopened = SessionStore(app) { prefs }
        assertEquals("2026-09", reopened.billPeriod)
        assertEquals("2026-10", reopened.unifiedPeriod("card-a"))
        assertEquals("2026-11", reopened.unifiedPeriod("card-b"))
    }

    @Test fun unreadableStorageDisablesSchoolSessionWithoutWritingOrDeletingData() {
        val app = RuntimeEnvironment.getApplication()
        val existing = app.getSharedPreferences("school_session", 0)
        assertTrue(existing.edit().putString("fixture", "keep").commit())

        val store = SessionStore(app) { throw java.security.GeneralSecurityException("fixture") }
        assertFalse(store.storageAvailable)
        assertFalse(store.hasSession)
        assertFalse(store.ownsPendingPayment)
        assertFalse(store.beginPayment("fixture", "card", 100))
        assertNull(store.timetableOwner)
        assertThrows(IllegalStateException::class.java) { store.save("fixture") }
        store.clear()
        assertEquals("keep", existing.getString("fixture", null))
    }
}
