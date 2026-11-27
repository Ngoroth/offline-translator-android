package io.github.ngoroth.offlinetranslator.runtime

import android.net.ConnectivityManager
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test

class OfflineNetworkSnapshotTest {
    @Test fun matchesExplicitDeviceState() {
        val expected = InstrumentationRegistry.getArguments().getString("expectedOfflineSnapshot")
        assumeTrue("Set expectedOfflineSnapshot to run this probe", expected != null)
        require(expected == "connected" || expected == "disconnected") {
            "expectedOfflineSnapshot must be connected or disconnected, got: $expected"
        }

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val connectivity = instrumentation.targetContext.getSystemService(ConnectivityManager::class.java)
        val evidence = if (expected == "connected") {
            val sentinel = AssertionError("Connected-state snapshot rejection")
            try {
                connectivity.requireNoNetworks { sentinel }
                throw AssertionError("Expected the all-network assertion to reject connected state")
            } catch (failure: AssertionError) {
                if (failure !== sentinel) throw failure
            }
            "all-network assertion rejected connected state"
        } else {
            connectivity.requireNoNetworks { AssertionError("Expected an empty disconnected network snapshot") }
            "all-network assertion accepted disconnected state"
        }
        instrumentation.sendStatus(2, Bundle().apply {
            putString("offline_network_snapshot", evidence)
        })
    }
}
