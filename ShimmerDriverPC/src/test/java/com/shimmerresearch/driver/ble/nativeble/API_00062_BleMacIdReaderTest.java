package com.shimmerresearch.driver.ble.nativeble;

import static org.junit.Assert.*;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.shimmerresearch.driver.shimmer2r3.ConfigByteLayoutShimmer3;

/**
 * Reading a scanned unit's MAC address over BLE (DEV-1853), against a fake radio: no native
 * library is loaded, so this runs on the Linux CI runner.
 */
public class API_00062_BleMacIdReaderTest {

	private static final String ID = "fb53131b-26bd-3b49-91e3-8d265533bbfd";
	private static final String NAME = "Shimmer3R-B26C-BLE";
	/** The fake radio's first connection */
	private static final long HANDLE = 1;
	/** What B26C answered on the bench, 2026-12-23: ACK, INFOMEM_RESPONSE, 6, then D7:26:AE:4C:B2:6C */
	private static final byte[] REPLY = { (byte) 0xFF, (byte) 0x8D, 0x06, (byte) 0xD7, 0x26, (byte) 0xAE, 0x4C, (byte) 0xB2, 0x6C };

	private FakeBleRadio mRadio;
	private BleCentral mCentral;

	@Before
	public void setUp() {
		mRadio = new FakeBleRadio();
		mCentral = new BleCentral(mRadio);
	}

	@After
	public void tearDown() {
		mCentral.shutdown();
	}

	private static BleScanResult device(String name) {
		return new BleScanResult(ID, name, "", NativeBleEvent.RSSI_UNKNOWN);
	}

	private static byte[] join(byte[]... parts) {
		int length = 0;
		for (byte[] part : parts) {
			length += part.length;
		}
		byte[] joined = new byte[length];
		int at = 0;
		for (byte[] part : parts) {
			System.arraycopy(part, 0, joined, at, part.length);
			at += part.length;
		}
		return joined;
	}

	@Test
	public void theCommandReadsSixBytesWhereTheConfigurationHoldsTheMacAddress() {
		assertArrayEquals(new byte[] { (byte) 0x8E, 0x06, (byte) 0xE0, 0x00 }, BleMacIdReader.command());
		assertEquals(new ConfigByteLayoutShimmer3().idxMacAddress, BleMacIdReader.MAC_ID_ADDRESS);
		assertEquals(new ConfigByteLayoutShimmer3().lengthMacIdBytes, BleMacIdReader.MAC_ID_LENGTH);
	}

	@Test
	public void theMacAddressIsReadFromTheReply() {
		assertEquals("D726AE4CB26C", BleMacIdReader.macIdIn(REPLY));
	}

	@Test
	public void bytesAroundTheReplyArePassedOver() {
		// a status the unit sent by itself first, and a link CRC byte after
		byte[] status = { (byte) 0xFF, (byte) 0x8A, 0x71, 0x04 };
		assertEquals("D726AE4CB26C", BleMacIdReader.macIdIn(join(status, REPLY, new byte[] { 0x5A })));
	}

	@Test
	public void aReplyThatHasNotAllArrivedGivesNothingYet() {
		assertNull(BleMacIdReader.macIdIn(new byte[0]));
		assertNull(BleMacIdReader.macIdIn(new byte[] { (byte) 0xFF }));
		byte[] allButTheLastByte = new byte[REPLY.length - 1];
		System.arraycopy(REPLY, 0, allButTheLastByte, 0, allButTheLastByte.length);
		assertNull(BleMacIdReader.macIdIn(allButTheLastByte));
	}

	@Test
	public void anUnsetAddressIsNotAMacAddress() {
		assertTrue(BleMacIdReader.isMacIdSet("D726AE4CB26C"));
		assertFalse(BleMacIdReader.isMacIdSet("FFFFFFFFFFFF"));
		assertFalse(BleMacIdReader.isMacIdSet("000000000000"));
	}

	@Test
	public void itConnectsReadsAndDisconnects() throws Exception {
		// the reply arrives in two notifications
		mRadio.duringConnect.add(NativeBleEvent.bytes(0, new byte[] { (byte) 0xFF, (byte) 0x8D, 0x06, (byte) 0xD7 }));
		mRadio.duringConnect.add(NativeBleEvent.bytes(0, new byte[] { 0x26, (byte) 0xAE, 0x4C, (byte) 0xB2, 0x6C }));

		assertEquals("D726AE4CB26C", BleMacIdReader.readMacId(mCentral, device(NAME), 1000, 2000));

		assertEquals("one command written", 1, mRadio.written.size());
		assertArrayEquals(BleMacIdReader.command(), mRadio.written.get(0));
		assertEquals("the link is closed afterwards", 1, mRadio.disconnected.size());
		assertEquals(Long.valueOf(HANDLE), mRadio.disconnected.get(0));
	}

	@Test
	public void aUnitThatGivesNoAnswerFailsAndIsDisconnected() {
		try {
			BleMacIdReader.readMacId(mCentral, device(NAME), 1000, 300);
			fail("expected a failure");
		} catch (NativeBleException expected) {
			assertTrue(expected.getMessage(), expected.getMessage().contains("did not give its MAC address"));
		}
		assertEquals(1, mRadio.disconnected.size());
	}

	@Test
	public void aLostLinkFailsWithoutWaitingOutTheTimeout() {
		mRadio.duringConnect.add(NativeBleEvent.disconnected(0, "peer left"));
		long started = System.currentTimeMillis();
		try {
			BleMacIdReader.readMacId(mCentral, device(NAME), 1000, 20000);
			fail("expected a failure");
		} catch (NativeBleException expected) {
			assertTrue(expected.getMessage(), expected.getMessage().contains("peer left"));
		}
		assertTrue("did not wait for the reply timeout", System.currentTimeMillis() - started < 10000);
	}

	@Test
	public void anAddressThatIsNotSetFails() {
		mRadio.duringConnect.add(NativeBleEvent.bytes(0, new byte[] { (byte) 0xFF, (byte) 0x8D, 0x06, -1, -1, -1, -1, -1, -1 }));
		try {
			BleMacIdReader.readMacId(mCentral, device(NAME), 1000, 2000);
			fail("expected a failure");
		} catch (NativeBleException expected) {
			assertTrue(expected.getMessage(), expected.getMessage().contains("holds no MAC address"));
		}
		assertEquals(1, mRadio.disconnected.size());
	}

	@Test
	public void aNameThatIsNotAShimmer3FamilyNameIsRefusedBeforeConnecting() {
		for (String name : new String[] { "Verisense-21082701B799", "Daikin", "" }) {
			try {
				BleMacIdReader.readMacId(mCentral, device(name), 1000, 300);
				fail("expected " + name + " to be refused");
			} catch (NativeBleException expected) {
			}
		}
		assertTrue("nothing was written", mRadio.written.isEmpty());
		assertTrue("nothing was connected", mRadio.disconnected.isEmpty());
	}
}
