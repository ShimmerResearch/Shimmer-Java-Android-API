package com.shimmerresearch.hil;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.shimmerresearch.bluetooth.ShimmerBluetooth.BT_STATE;
import com.shimmerresearch.driver.ble.nativeble.BleCentral;
import com.shimmerresearch.driver.ble.nativeble.BleRadio;
import com.shimmerresearch.driver.ble.nativeble.BleScanResult;
import com.shimmerresearch.driver.ble.nativeble.BleUartProfile;
import com.shimmerresearch.driver.ble.nativeble.NativeBleEvent;
import com.shimmerresearch.driver.ble.nativeble.NativeBleException;

/**
 * How the HIL finds a unit for a connect over native BLE (hil.transport=ble), against a radio
 * that only advertises: no native library and no Bluetooth, so this runs in CI.
 */
public class HilBleScanTest {

	private static final String MAC = "E7:47:AA:7D:2F:31";
	private static final String MAC_ID = "E747AA7D2F31";
	private static final String NAME = "Shimmer3R-2F31-BLE";

	/**
	 * A radio whose units advertise over and over while it scans, as real ones do: a scan that
	 * starts late still sees them.
	 */
	private static class AdvertisingRadio implements BleRadio {
		final List<NativeBleEvent> advertising = new CopyOnWriteArrayList<NativeBleEvent>();
		private int mNext;
		volatile boolean scanning;
		volatile int connects;
		volatile String scanFailure;

		@Override
		public void startScan() throws NativeBleException {
			if (scanFailure != null) {
				throw new NativeBleException(scanFailure);
			}
			scanning = true;
		}

		@Override
		public void stopScan() {
			scanning = false;
		}

		@Override
		public int retrieveConnected(String[] serviceUuids) {
			return 0;
		}

		@Override
		public long connect(String deviceId, BleUartProfile profile, int timeoutMs) {
			connects++;
			return 1;
		}

		@Override
		public void write(long handle, byte[] data) {
		}

		@Override
		public int mtu(long handle) {
			return 247;
		}

		@Override
		public void disconnect(long handle) {
		}

		@Override
		public NativeBleEvent nextEvent(int timeoutMs) {
			try {
				Thread.sleep(20);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return null;
			}
			if (!scanning || advertising.isEmpty()) {
				return null;
			}
			return advertising.get(mNext++ % advertising.size());
		}
	}

	private AdvertisingRadio mRadio;
	private BleCentral mCentral;

	@Before
	public void setUp() {
		mRadio = new AdvertisingRadio();
		mCentral = new BleCentral(mRadio);
	}

	@After
	public void tearDown() {
		mCentral.shutdown();
	}

	@Test
	public void aMacIsReadInAnyForm() {
		assertEquals(MAC_ID, HilBleScan.macId(MAC));
		assertEquals(MAC_ID, HilBleScan.macId("e7-47-aa-7d-2f-31"));
		assertEquals(MAC_ID, HilBleScan.macId("e747aa7d2f31"));
		assertEquals("", HilBleScan.macId("E8:EB:1B:XX:XX:XX"));
		assertEquals("", HilBleScan.macId(null));
	}

	@Test
	public void aShimmer3RsBleNameFollowsFromItsMac() {
		assertEquals(NAME, HilBleScan.defaultBleName("Shimmer3R", MAC));
		assertEquals("", HilBleScan.defaultBleName("Shimmer3", "00:06:66:11:22:33"));
		assertEquals("", HilBleScan.defaultBleName("Shimmer3R", ""));
	}

	@Test
	public void whereTheScanGivesAMacTheMacDecides() {
		BleScanResult ours = new BleScanResult(MAC, NAME, MAC, -50);
		BleScanResult another = new BleScanResult("E7:47:AA:7D:86:F8", NAME, "E7:47:AA:7D:86:F8", -50);
		assertTrue(HilBleScan.matches(ours, MAC_ID, ""));
		assertFalse("same name, another MAC", HilBleScan.matches(another, MAC_ID, NAME));
		assertFalse("no MAC to go by", HilBleScan.matches(ours, "", NAME));
	}

	@Test
	public void whereThePlatformHidesTheMacTheNameDecides() {
		BleScanResult ours = new BleScanResult("3F2A-UUID", NAME, "", -50);
		assertTrue(HilBleScan.matches(ours, MAC_ID, NAME));
		assertFalse(HilBleScan.matches(ours, MAC_ID, "Shimmer3R-86F8-BLE"));
		assertFalse("no name to go by", HilBleScan.matches(ours, MAC_ID, ""));
	}

	@Test
	public void aResultWithoutANameIsNeverTheUnit() {
		// The name picks the BLE profile, and an advertisement can arrive without one.
		assertFalse(HilBleScan.matches(new BleScanResult(MAC, "", MAC, -50), MAC_ID, NAME));
	}

	@Test
	public void findReturnsTheUnitAmongOthersAndStopsTheScan() throws Exception {
		mRadio.advertising.add(NativeBleEvent.deviceFound("AA:BB:CC:DD:EE:FF", "Some headphones", "AA:BB:CC:DD:EE:FF", -70));
		mRadio.advertising.add(NativeBleEvent.deviceFound("E7:47:AA:7D:86:F8", "Shimmer3R-86F8-BLE", "E7:47:AA:7D:86:F8", -60));
		mRadio.advertising.add(NativeBleEvent.deviceFound(MAC, NAME, MAC, -55));

		BleScanResult found = HilBleScan.find(mCentral, MAC_ID, NAME, 3000);

		assertNotNull(found);
		assertEquals(MAC, found.getId());
		assertFalse("the scan must be stopped", mRadio.scanning);
	}

	@Test
	public void findReturnsNullWhenTheUnitIsNotSeenAndStopsTheScan() throws Exception {
		mRadio.advertising.add(NativeBleEvent.deviceFound("E7:47:AA:7D:86:F8", "Shimmer3R-86F8-BLE", "E7:47:AA:7D:86:F8", -60));

		assertNull(HilBleScan.find(mCentral, MAC_ID, NAME, 400));
		assertFalse("the scan must be stopped", mRadio.scanning);
	}

	/** A unit that is not advertising fails the connect with the reason, and no link is attempted. */
	@Test
	public void aSessionOverBleDoesNotConnectToAUnitItCannotSee() throws Exception {
		HilSession session = new HilSession("BLE-test", MAC, "Shimmer3R", true, "", mCentral);
		session.bleScanTimeoutMs = 400;
		try {
			assertFalse(session.connect(2000));
			assertTrue(session.connectFailure, session.connectFailure.contains("was not seen advertising over BLE"));
			assertTrue(session.connectFailure, session.connectFailure.contains(MAC_ID + " / " + NAME));
			assertEquals(0, mRadio.connects);
			assertNull(session.device.getNativeBleDevice());
			assertTrue("the driver was never asked to connect", session.state() == null || session.state() == BT_STATE.DISCONNECTED);
		} finally {
			session.close();
		}
	}

	/** A scan that cannot start, as with no Bluetooth adapter, is reported as BLE not being available. */
	@Test
	public void aSessionOverBleSaysWhenBleIsNotAvailable() throws Exception {
		mRadio.scanFailure = "no Bluetooth adapter found";
		HilSession session = new HilSession("BLE-test", MAC, "Shimmer3R", true, "", mCentral);
		try {
			assertFalse(session.connect(2000));
			assertEquals("native BLE is not available on this computer: no Bluetooth adapter found", session.connectFailure);
		} finally {
			session.close();
		}
	}

	/**
	 * Once the unit is seen, the device is given that scan result to connect through. Only the scan
	 * step runs here: the connect itself would open a real link through the native library.
	 */
	@Test
	public void aSessionOverBleHandsTheDeviceWhatTheScanFound() throws Exception {
		mRadio.advertising.add(NativeBleEvent.deviceFound(MAC, NAME, MAC, -55));
		HilSession session = new HilSession("BLE-test", MAC, "Shimmer3R", true, "", mCentral);
		try {
			assertTrue(session.connectFailure, session.findOverBle());
			assertNotNull(session.device.getNativeBleDevice());
			assertEquals(NAME, session.device.getNativeBleDevice().getName());
			assertEquals(0, mRadio.connects);
			assertFalse("the scan must be stopped", mRadio.scanning);
		} finally {
			session.close();
		}
	}
}
