package cn.mudlife.app.widget

import android.app.Application
import android.app.Service
import android.content.pm.ServiceInfo
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, manifest = Config.NONE, sdk = [36])
class WaterWidgetServiceTimeoutTest {
    @Test fun shortServiceTimeoutStopsService() {
        checkTimeout { it.onTimeout(1) }
    }

    @Test fun typedTimeoutStopsService() {
        checkTimeout { it.onTimeout(1, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE) }
    }

    private fun checkTimeout(timeout: (WaterWidgetControlService) -> Unit) {
        val controller = Robolectric.buildService(WaterWidgetControlService::class.java).create()
        try {
            val service = controller.get()
            timeout(service)
            val shadow = shadowOf(service)
            assertTrue(shadow.isForegroundStopped)
            assertTrue(shadow.isStoppedBySelf)
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(null, 0, 2))
            assertEquals(2, shadow.stopSelfResultId)
        } finally {
            controller.destroy()
        }
    }
}
