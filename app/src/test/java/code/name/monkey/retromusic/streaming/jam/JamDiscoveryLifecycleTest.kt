package code.name.monkey.retromusic.streaming.jam

import android.app.Application
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowNsdManager
import java.net.InetAddress

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 33], application = Application::class,
    shadows = [JamDiscoveryLifecycleTest.RecordingNsdManager::class])
@LooperMode(LooperMode.Mode.PAUSED)
class JamDiscoveryLifecycleTest {
    @Test fun reopeningWaitsForOldNativeResolveWithoutPublishingItsStaleResult() = reopen(oldFails = false)

    @Test fun anOldResolveFailureAlsoReleasesTheSlotForTheReopenedPicker() = reopen(oldFails = true)

    private fun reopen(oldFails: Boolean) {
        val context = RuntimeEnvironment.getApplication()
        val shadow = Shadow.extract<RecordingNsdManager>(context.getSystemService(NsdManager::class.java))
        val model = JamDiscoveryViewModel(context)
        val old = service("Old session", 'a')
        val fresh = service("Current session", 'b')
        try {
            queue(model, old)
            resolve(model)
            assertEquals(1, shadow.calls.size)
            val oldListener = shadow.calls.single().second

            model.stop()
            queue(model, fresh)
            resolve(model)
            // API <34 has no cancel-resolution operation. Starting another native resolve
            // now would fail with ALREADY_ACTIVE and silently lose the new nearby session.
            assertEquals(1, shadow.calls.size)

            if (oldFails) oldListener.onResolveFailed(old, NsdManager.FAILURE_INTERNAL_ERROR)
            else oldListener.onServiceResolved(old)
            shadowOf(Looper.getMainLooper()).idle()

            assertTrue(model.state.value.sessions.isEmpty())
            assertEquals(2, shadow.calls.size)
            assertEquals(fresh.serviceName, shadow.calls.last().first.serviceName)

            shadow.calls.last().second.onServiceResolved(fresh)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf("b".repeat(64)), model.state.value.sessions.map { it.id })
            assertEquals("Current session", model.state.value.sessions.single().name)
        } finally {
            model.stop()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun queue(model: JamDiscoveryViewModel, info: NsdServiceInfo) {
        field("active").setBoolean(model, true)
        (field("found").get(model) as MutableSet<String>).add(info.serviceName)
        (field("pending").get(model) as ArrayDeque<NsdServiceInfo>).addLast(info)
    }

    private fun resolve(model: JamDiscoveryViewModel) {
        JamDiscoveryViewModel::class.java.getDeclaredMethod("resolveNext", Long::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(model, field("generation").getLong(model))
    }

    private fun field(name: String) = JamDiscoveryViewModel::class.java.getDeclaredField(name)
        .apply { isAccessible = true }

    @Suppress("DEPRECATION")
    private fun service(name: String, identity: Char) = NsdServiceInfo().apply {
        serviceName = name
        serviceType = "_retroyt-jam._tcp."
        host = InetAddress.getByName("192.168.1.23")
        port = 4567
        setAttribute("v", JamProtocol.VERSION)
        setAttribute("sid", identity.toString().repeat(64))
        setAttribute("name", name)
    }

    @Implements(NsdManager::class)
    class RecordingNsdManager : ShadowNsdManager() {
        val calls = mutableListOf<Pair<NsdServiceInfo, NsdManager.ResolveListener>>()

        @Implementation
        public override fun resolveService(info: NsdServiceInfo, listener: NsdManager.ResolveListener) {
            calls += info to listener
        }
    }
}
