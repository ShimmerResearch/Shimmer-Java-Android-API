package com.shimmerresearch.pcDriver;

import static org.junit.Assert.*;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import com.shimmerresearch.driver.ble.nativeble.BleScanResult;
import com.shimmerresearch.driver.ble.nativeble.ByteCommunicationNativeBle;
import com.shimmerresearch.shimmer3.communication.ByteCommunication;
import com.shimmerresearch.shimmer3.communication.ByteCommunicationJSSC;
import com.shimmerresearch.verisense.communication.ByteCommunicationListener;

/** Which transport ShimmerPC opens: its COM port, or native BLE once a BLE device is set (DEV-1504) */
public class API_00054_ShimmerPCTransportTest {

	private static final BleScanResult DEVICE = new BleScanResult("E7:47:AA:7D:2F:31", "Shimmer3R-2F31-BLE", "E7:47:AA:7D:2F:31", -50);

	@Test
	public void theComPortByDefault() {
		ShimmerPC shimmer = new ShimmerPC("COM32");
		assertNull(shimmer.getNativeBleDevice());
		assertTrue(shimmer.createByteCommunication("COM32") instanceof ByteCommunicationJSSC);
	}

	@Test
	public void nativeBleOnceABleDeviceIsSet() {
		ShimmerPC shimmer = new ShimmerPC("COM32");
		shimmer.setNativeBleDevice(DEVICE);
		assertSame(DEVICE, shimmer.getNativeBleDevice());
		ByteCommunicationNativeBle transport = (ByteCommunicationNativeBle) shimmer.createByteCommunication("COM32");
		assertEquals("Shimmer3R-2F31-BLE", transport.getDeviceName());
	}

	@Test
	public void theComPortAgainOnceTheBleDeviceIsCleared() {
		ShimmerPC shimmer = new ShimmerPC("COM32");
		shimmer.setNativeBleDevice(DEVICE);
		shimmer.setNativeBleDevice(null);
		assertTrue(shimmer.createByteCommunication("COM32") instanceof ByteCommunicationJSSC);
	}

	@Test
	public void theComPortStaysTheDevicesIdentityOverBle() {
		ShimmerPC shimmer = new ShimmerPC("COM32");
		shimmer.setNativeBleDevice(DEVICE);
		assertEquals("COM32", shimmer.getComPort());
	}

	/** A transport whose port does not open */
	private static class TransportThatDoesNotOpen implements ByteCommunication {
		@Override public boolean openPort() { return false; }
		@Override public int getInputBufferBytesCount() { return 0; }
		@Override public boolean isOpened() { return false; }
		@Override public boolean closePort() { return true; }
		@Override public byte[] readBytes(int byteCount, int timeout) { return new byte[0]; }
		@Override public boolean writeBytes(byte[] buffer) { return true; }
		@Override public boolean setParams(int i, int j, int k, int l) { return true; }
		@Override public boolean purgePort(int i) { return true; }
		@Override public void setByteCommunicationListener(ByteCommunicationListener byteCommListener) { }
		@Override public void removeRadioListenerList() { }
	}

	private static void waitUntilNoConnectIsUnderWay(ShimmerPC shimmer) throws InterruptedException {
		long deadline = System.currentTimeMillis() + 5000;
		while (shimmer.isConnectUnderWay() && System.currentTimeMillis() < deadline) {
			Thread.sleep(10);
		}
		assertFalse(shimmer.isConnectUnderWay());
	}

	/**
	 * DEV-1853: Consensys made two connect calls for one Live Data row at once. Over BLE both opened
	 * a link, where a COM port refuses the second open, and the device was left with two IOThreads
	 * reading one transport, so neither connection initialised.
	 */
	@Test
	public void aSecondConnectWhileTheFirstIsUnderWayOpensNoSecondTransport() throws Exception {
		final AtomicInteger transportsMade = new AtomicInteger();
		final CountDownLatch firstConnectReachedItsTransport = new CountDownLatch(1);
		final CountDownLatch letTheConnectsGoOn = new CountDownLatch(1);
		ShimmerPC shimmer = new ShimmerPC("COM32") {
			@Override
			protected ByteCommunication createByteCommunication(String address) {
				transportsMade.incrementAndGet();
				firstConnectReachedItsTransport.countDown();
				// held here, the device has no transport yet, as when two calls arrive together
				try {
					letTheConnectsGoOn.await(10, TimeUnit.SECONDS);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				return new TransportThatDoesNotOpen();
			}
		};
		assertFalse(shimmer.isConnectUnderWay());

		shimmer.connect("COM32", "");
		assertTrue(shimmer.isConnectUnderWay());
		assertTrue(firstConnectReachedItsTransport.await(5, TimeUnit.SECONDS));
		shimmer.connect("COM32", "");
		// time for a second connect thread, had one been started, to ask for a transport of its own
		Thread.sleep(300);
		assertEquals(1, transportsMade.get());
		assertTrue(shimmer.isConnectUnderWay());

		letTheConnectsGoOn.countDown();
		waitUntilNoConnectIsUnderWay(shimmer);
		assertEquals(1, transportsMade.get());
	}

	/** The guard must not outlive the attempt: once a connect has failed, the next one is made */
	@Test
	public void aConnectIsMadeAgainOnceTheOneBeforeItHasFailed() throws Exception {
		final AtomicInteger connectsStarted = new AtomicInteger();
		ShimmerPC shimmer = new ShimmerPC("COM32") {
			@Override
			protected ByteCommunication createByteCommunication(String address) {
				connectsStarted.incrementAndGet();
				throw new IllegalStateException("no transport in this test");
			}
		};
		shimmer.connect("COM32", "");
		waitUntilNoConnectIsUnderWay(shimmer);
		shimmer.connect("COM32", "");
		waitUntilNoConnectIsUnderWay(shimmer);
		assertEquals(2, connectsStarted.get());
	}

}
