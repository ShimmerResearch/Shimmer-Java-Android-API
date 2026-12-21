package com.shimmerresearch.driver.ble.nativeble;

import static org.junit.Assert.*;

import java.util.concurrent.atomic.AtomicReference;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import jssc.SerialPortException;
import jssc.SerialPortTimeoutException;

/**
 * The native BLE transport that ShimmerPC talks through in place of its COM port (DEV-1504),
 * against a fake radio: no native library is loaded, so this runs on the Linux CI runner.
 */
public class API_00053_ByteCommunicationNativeBleTest {

	private static final String ID = "E7:47:AA:7D:2F:31";
	private static final String NAME = "Shimmer3R-2F31-BLE";
	/** The fake radio's first connection */
	private static final long HANDLE = 1;
	private static final long WAIT_MS = 3000;

	private FakeBleRadio mRadio;
	private BleCentral mCentral;
	private ByteCommunicationNativeBle mTransport;

	@Before
	public void setUp() {
		mRadio = new FakeBleRadio();
		mCentral = new BleCentral(mRadio);
		mTransport = new ByteCommunicationNativeBle(ID, NAME, mCentral);
	}

	@After
	public void tearDown() {
		mCentral.shutdown();
	}

	private interface Condition {
		boolean met() throws Exception;
	}

	private static void waitFor(String what, Condition condition) throws Exception {
		long deadline = System.currentTimeMillis() + WAIT_MS;
		while (!condition.met()) {
			if (System.currentTimeMillis() > deadline) {
				throw new AssertionError("timed out waiting for " + what);
			}
			Thread.sleep(10);
		}
	}

	private void receive(final int count, byte... data) throws Exception {
		mRadio.push(NativeBleEvent.bytes(HANDLE, data));
		waitFor(count + " bytes buffered", new Condition() {
			public boolean met() throws Exception {
				return mTransport.getInputBufferBytesCount() == count;
			}
		});
	}

	@Test
	public void receivedBytesAreReadInOrder() throws Exception {
		assertTrue(mTransport.openPort());
		assertTrue(mTransport.isOpened());

		receive(3, (byte) 0x01, (byte) 0x02, (byte) 0x03);
		receive(5, (byte) 0x04, (byte) 0x05);

		assertArrayEquals(new byte[] { 0x01, 0x02 }, mTransport.readBytes(2, 1000));
		assertArrayEquals(new byte[] { 0x03, 0x04, 0x05 }, mTransport.readBytes(3, 1000));
		assertEquals(0, mTransport.getInputBufferBytesCount());
	}

	@Test
	public void writesGoToTheRadio() throws Exception {
		mTransport.openPort();
		assertTrue(mTransport.writeBytes(new byte[] { 0x01 }));
		assertEquals(1, mRadio.written.size());
		assertArrayEquals(new byte[] { 0x01 }, mRadio.written.get(0));
	}

	@Test
	public void aReadTimesOutWithoutTakingWhatHasArrived() throws Exception {
		mTransport.openPort();
		receive(2, (byte) 0x0A, (byte) 0x0B);
		try {
			mTransport.readBytes(3, 200);
			fail("expected a timeout");
		} catch (SerialPortTimeoutException expected) {
		}
		assertEquals(2, mTransport.getInputBufferBytesCount());
		assertArrayEquals(new byte[] { 0x0A, 0x0B }, mTransport.readBytes(2, 1000));
	}

	@Test
	public void aLostLinkFailsByteCountsReadsAndWrites() throws Exception {
		mTransport.openPort();
		mRadio.push(NativeBleEvent.disconnected(HANDLE, "timeout"));
		waitFor("the byte count to fail", new Condition() {
			public boolean met() {
				try {
					mTransport.getInputBufferBytesCount();
					return false;
				} catch (SerialPortException e) {
					return true;
				}
			}
		});
		assertTrue("still open until ShimmerPC closes it, so it purges and closes as for a COM port", mTransport.isOpened());
		try {
			mTransport.writeBytes(new byte[] { 0x01 });
			fail("expected the write to fail");
		} catch (SerialPortException expected) {
		}
		try {
			mTransport.readBytes(1, 200);
			fail("expected the read to fail");
		} catch (SerialPortException expected) {
		}
	}

	@Test
	public void aWaitingReadEndsWhenTheLinkDrops() throws Exception {
		mTransport.openPort();
		final AtomicReference<Exception> thrown = new AtomicReference<Exception>();
		Thread reader = new Thread(new Runnable() {
			public void run() {
				try {
					mTransport.readBytes(5, 10000);
				} catch (Exception e) {
					thrown.set(e);
				}
			}
		});
		reader.start();
		Thread.sleep(100);
		long start = System.currentTimeMillis();
		mRadio.push(NativeBleEvent.disconnected(HANDLE, "timeout"));
		reader.join(WAIT_MS);
		assertFalse("the read is still waiting", reader.isAlive());
		assertTrue("ended in " + (System.currentTimeMillis() - start) + " ms", System.currentTimeMillis() - start < 2000);
		assertTrue(String.valueOf(thrown.get()), thrown.get() instanceof SerialPortException);
	}

	@Test
	public void closingDisconnectsAndDropsWhatIsBuffered() throws Exception {
		mTransport.openPort();
		receive(1, (byte) 0x01);
		assertTrue(mTransport.closePort());
		assertFalse(mTransport.isOpened());
		assertEquals(1, mRadio.disconnected.size());
		assertEquals(Long.valueOf(HANDLE), mRadio.disconnected.get(0));
		assertEquals(0, mTransport.getInputBufferBytesCount());
	}

	@Test
	public void purgingDropsWhatIsBuffered() throws Exception {
		mTransport.openPort();
		receive(2, (byte) 0x01, (byte) 0x02);
		assertTrue(mTransport.purgePort(1));
		assertEquals(0, mTransport.getInputBufferBytesCount());
	}

	@Test
	public void theBufferGrowsForALargeBurst() throws Exception {
		mTransport.openPort();
		byte[] burst = new byte[20000];
		for (int i = 0; i < burst.length; i++) {
			burst[i] = (byte) i;
		}
		receive(burst.length, burst);
		assertArrayEquals(burst, mTransport.readBytes(burst.length, 1000));
	}

	/** A link left open by an earlier session that crashed: the device is still streaming into it */
	@Test
	public void aStreamLeftRunningIsStoppedBeforeTheHandshake() throws Exception {
		mRadio.duringConnect.add(NativeBleEvent.bytes(0, new byte[] { 0x00, 0x11, 0x22 }));
		mTransport.openPort();

		assertEquals("stop streaming, then checksums off", 2, mRadio.written.size());
		assertArrayEquals(new byte[] { 0x20 }, mRadio.written.get(0));
		assertArrayEquals(new byte[] { (byte) 0x8B, 0x00 }, mRadio.written.get(1));
		assertEquals("the stream's tail is dropped", 0, mTransport.getInputBufferBytesCount());
	}

	@Test
	public void aDeviceNotStreamingGetsNoCommands() throws Exception {
		mTransport.openPort();
		assertTrue(mRadio.written.isEmpty());
	}

	/*
	 * The macOS wait (DEV-1622), shortened so the tests run quickly. The tests are named after
	 * shimmer-host-core's cases for the same rule, so the two can be read side by side:
	 *   the wait is off by default         -> theWaitIsOffWithNoSettleTime (here it is on by OS)
	 *   a Shimmer3R's first stream waits   -> aShimmer3rsFirstStreamWaitsForTheQuietSpell
	 *   a start after the quiet spell      -> aStartAfterTheQuietSpellIsNotHeld
	 *   a link's second stream             -> aLinksSecondStreamIsNotHeld
	 *   a Shimmer3 is not held             -> aShimmer3IsNotHeld
	 *   a link lost while a start is held  -> aLinkLostWhileAStartIsHeldWritesNothing
	 *   a first logging start waits too    -> aShimmer3rsFirstLoggingStartWaitsToo
	 *   a first battery read waits         -> aFirstBatteryReadIsNotHeldButRestartsTheQuietCount
	 *                                         (the deliberate difference: see ByteCommunicationNativeBle)
	 *   a first data-rate test, SD listing -> none: this driver sends neither over BLE
	 */
	private static final int SETTLE_MS = 400;
	private static final byte START_STREAMING = 0x07;
	private static final byte START_SDBT = 0x70;
	private static final byte START_LOGGING_ONLY = (byte) 0x92;
	private static final byte GET_BATTERY = (byte) 0x95;

	private long timedWrite(byte... data) throws Exception {
		long start = System.nanoTime();
		mTransport.writeBytes(data);
		return (System.nanoTime() - start) / 1000000L;
	}

	@Test
	public void aShimmer3rsFirstStreamWaitsForTheQuietSpell() throws Exception {
		mTransport.setStreamStartSettleMs(SETTLE_MS);
		mTransport.openPort();
		timedWrite((byte) 0x01);
		long held = timedWrite(START_STREAMING);
		assertTrue("held " + held + " ms", held >= SETTLE_MS - 50 && held < SETTLE_MS + 500);
		assertArrayEquals(new byte[] { START_STREAMING }, mRadio.written.get(1));
	}

	@Test
	public void aLogAndStreamStartIsHeldToo() throws Exception {
		mTransport.setStreamStartSettleMs(SETTLE_MS);
		mTransport.openPort();
		timedWrite((byte) 0x01);
		long held = timedWrite(START_SDBT);
		assertTrue("held " + held + " ms", held >= SETTLE_MS - 50);
	}

	/** A logging start is held as a stream start is: one was once seen to hang the link the same way */
	@Test
	public void aShimmer3rsFirstLoggingStartWaitsToo() throws Exception {
		mTransport.setStreamStartSettleMs(SETTLE_MS);
		mTransport.openPort();
		timedWrite((byte) 0x01);
		long held = timedWrite(START_LOGGING_ONLY);
		assertTrue("held " + held + " ms", held >= SETTLE_MS - 50);
		assertArrayEquals(new byte[] { START_LOGGING_ONLY }, mRadio.written.get(1));
	}

	@Test
	public void aStartAfterTheQuietSpellIsNotHeld() throws Exception {
		mTransport.setStreamStartSettleMs(SETTLE_MS);
		mTransport.openPort();
		timedWrite((byte) 0x01);
		Thread.sleep(SETTLE_MS + 100);
		long held = timedWrite(START_STREAMING);
		assertTrue("held " + held + " ms", held < 100);
	}

	@Test
	public void aLinksSecondStreamIsNotHeld() throws Exception {
		mTransport.setStreamStartSettleMs(SETTLE_MS);
		mTransport.openPort();
		Thread.sleep(SETTLE_MS + 100);
		timedWrite(START_STREAMING);
		timedWrite((byte) 0x20);
		long held = timedWrite(START_STREAMING);
		assertTrue("held " + held + " ms", held < 100);
	}

	@Test
	public void otherCommandsAreNeverHeld() throws Exception {
		mTransport.setStreamStartSettleMs(SETTLE_MS);
		mTransport.openPort();
		long held = timedWrite((byte) 0x01) + timedWrite((byte) 0x03) + timedWrite((byte) 0x20);
		assertTrue("held " + held + " ms", held < 100);
	}

	@Test
	public void theWaitIsOffWithNoSettleTime() throws Exception {
		mTransport.setStreamStartSettleMs(0);
		mTransport.openPort();
		timedWrite((byte) 0x01);
		long held = timedWrite(START_STREAMING);
		assertTrue("held " + held + " ms", held < 100);
	}

	/** A command that does not make the device busy goes at once, and a start after it waits from it */
	@Test
	public void aFirstBatteryReadIsNotHeldButRestartsTheQuietCount() throws Exception {
		mTransport.setStreamStartSettleMs(SETTLE_MS);
		mTransport.openPort(); // about 300 ms of the settle time pass in here, listening for a stream left running
		long battery = timedWrite(GET_BATTERY);
		assertTrue("battery read held " + battery + " ms", battery < 100);
		long held = timedWrite(START_STREAMING);
		assertTrue("start held " + held + " ms: counted from the battery read, not from the open", held >= SETTLE_MS - 50);
	}

	/** A Shimmer3's module answers macOS's read while streaming, so its start is never held */
	@Test
	public void aShimmer3IsNotHeld() throws Exception {
		ByteCommunicationNativeBle shimmer3 = new ByteCommunicationNativeBle(ID, "Shimmer3-BE69", mCentral);
		shimmer3.setStreamStartSettleMs(SETTLE_MS);
		shimmer3.openPort();
		long start = System.nanoTime();
		shimmer3.writeBytes(new byte[] { (byte) 0x01 });
		shimmer3.writeBytes(new byte[] { START_STREAMING });
		long held = (System.nanoTime() - start) / 1000000L;
		assertTrue("held " + held + " ms", held < 100);
	}

	/** A start held when the link drops is never written: it fails as any write on a lost link does */
	@Test
	public void aLinkLostWhileAStartIsHeldWritesNothing() throws Exception {
		mTransport.setStreamStartSettleMs(SETTLE_MS);
		mTransport.openPort();
		timedWrite((byte) 0x01);
		Thread drop = new Thread(new Runnable() {
			public void run() {
				try {
					Thread.sleep(SETTLE_MS / 4);
				} catch (InterruptedException e) {
					return;
				}
				mRadio.push(NativeBleEvent.disconnected(HANDLE, "timeout"));
			}
		});
		drop.start();
		try {
			mTransport.writeBytes(new byte[] { START_STREAMING });
			fail("expected the held start to fail");
		} catch (SerialPortException expected) {
		}
		drop.join();
		assertEquals("only the command before the start was written", 1, mRadio.written.size());
	}

	@Test
	public void aNameThatIsNotAShimmerIsRefused() throws Exception {
		ByteCommunicationNativeBle verisense = new ByteCommunicationNativeBle(ID, "Verisense-190226016F14", mCentral);
		try {
			verisense.openPort();
			fail("expected a refusal");
		} catch (SerialPortException expected) {
		}
		assertFalse(verisense.isOpened());
	}

}
