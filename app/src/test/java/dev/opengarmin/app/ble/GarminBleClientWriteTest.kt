package dev.opengarmin.app.ble

import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattService
import android.os.Build
import android.os.Looper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.UUID

/**
 * Android 13 changed the result of writeCharacteristic from a Boolean to a
 * status code. Reading `true` as an error resent the first packet forever.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GarminBleClientWriteTest {
    private val realSdk = Build.VERSION.SDK_INT

    @After
    fun restoreSdk() = setSdk(realSdk)

    @Test
    fun `sends each packet once before android 13`() {
        setSdk(30)
        assertEquals(listOf("TX(true) 01", "TX(true) 02"), sendTwoPackets())
    }

    @Test
    fun `sends each packet once since android 13`() {
        assertEquals(listOf("TX(0) 01", "TX(0) 02"), sendTwoPackets())
    }

    private fun sendTwoPackets(): List<String> {
        val logs = ArrayList<String>()
        val client = GarminBleClient(
            context = RuntimeEnvironment.getApplication(),
            onLog = { logs += it },
            onDeviceFound = { _, _ -> },
            onStateChanged = {},
        )
        @Suppress("DEPRECATION")
        val device = BluetoothAdapter.getDefaultAdapter().getRemoteDevice("00:11:22:33:44:55")
        client.connect(device)
        val gatt = ReflectionHelpers.getField<BluetoothGatt>(client, "gatt")
        val characteristic = BluetoothGattCharacteristic(
            UUID.randomUUID(),
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE,
        )
        BluetoothGattService(UUID.randomUUID(), BluetoothGattService.SERVICE_TYPE_PRIMARY)
            .addCharacteristic(characteristic)
        shadowOf(gatt).notifyConnection(device.address)
        ReflectionHelpers.setField(client, "writeChar", characteristic)
        logs.clear()

        val sink = ReflectionHelpers.getField<(ByteArray) -> Unit>(client.session, "sink")
        sink(byteArrayOf(1))
        sink(byteArrayOf(2))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        return logs.filter { it.startsWith("TX(") }
    }

    private fun setSdk(value: Int) =
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", value)
}
