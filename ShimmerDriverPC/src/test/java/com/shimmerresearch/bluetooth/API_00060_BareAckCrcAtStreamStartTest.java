package com.shimmerresearch.bluetooth;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import org.junit.After;
import org.junit.Test;

import com.shimmerresearch.bluetooth.ShimmerBluetooth.BT_CRC_MODE;
import com.shimmerresearch.bluetooth.ShimmerBluetooth.BT_STATE;
import com.shimmerresearch.comms.wiredProtocol.ShimmerCrc;
import com.shimmerresearch.driver.ShimmerObject;
import com.shimmerresearch.driverUtilities.ShimmerVerDetails.FW_ID;
import com.shimmerresearch.driverUtilities.ShimmerVerDetails.HW_ID;
import com.shimmerresearch.driverUtilities.ShimmerVerObject;
import com.shimmerresearch.driverUtilities.UtilShimmer;
import com.shimmerresearch.pcDriver.ShimmerPC;

import jssc.SerialPortTimeoutException;

/**
 * DEV-1697: with a Bluetooth link CRC on, the firmware appends it to every reply, a bare ACK
 * included (ShimBt_sendRsp), so START_STREAMING_COMMAND is answered FF F4 65, or FF F4 with a
 * 1-byte CRC. While not streaming, the IOThread read the ACK and never its CRC. The CRC went only
 * because processBytesAvailableAndInstreamSupported() read one byte if one was there, then cleared
 * the port. START_STREAMING's ACK starts the stream, so a CRC byte that had not arrived by then
 * reached the stream parser, at the start of its buffer: "Packet syncing problem" on Android
 * (Shimmer3 B8B6 over Classic from a phone, 7 Dec 2026), "Unexpected packet header bytes" here.
 * And when stream data had already arrived with the ACK, that clear threw it away, part of a
 * packet included.
 * <p>
 * No hardware: the IOThread runs as connect() starts it, over an in-memory radio. The test sends
 * the start of the reply, waits until the IOThread is blocked on the port for more, then sends the
 * rest, so the reply is split across reads exactly where the test says. It lives in this package
 * because mIOThread and the parser's packet queue are ShimmerBluetooth's.
 */
public class API_00060_BareAckCrcAtStreamStartTest {

	/** Bytes after the DATA_PACKET byte: a 3-byte timestamp and three 2-byte channels */
	private static final int PACKET_SIZE = 9;

	private static final byte ACK = ShimmerObject.ACK_COMMAND_PROCESSED;

	/** Answers what the driver writes, as Shimmer3 LogAndStream firmware does */
	private static class AnsweringRadio extends WaitingTestRadio {
		/** The link CRC the firmware appends to every reply: 0, 1 or 2 bytes */
		volatile int crcBytes;
		/** What START_STREAMING_COMMAND gets at once. The rest is the test's to send. */
		volatile byte[] startReply = new byte[0];
		final CountDownLatch startSent = new CountDownLatch(1);
		/** A read is waiting for bytes that have not arrived */
		volatile boolean readWaiting;

		byte[] withCrc(byte... frame) {
			return API_00060_BareAckCrcAtStreamStartTest.withCrc(frame, crcBytes);
		}

		@Override
		byte[] answer(byte[] command) {
			byte op = command[0];
			if(op==ShimmerObject.START_STREAMING_COMMAND) {
				startSent.countDown();
				return startReply;
			}
			if(op==ShimmerObject.GET_RWC_COMMAND) {
				// startStreaming() reads the clock first: [ACK][RWC_RESPONSE][8 bytes of ticks]
				byte[] rwc = new byte[10];
				rwc[0] = ACK;
				rwc[1] = ShimmerObject.RWC_RESPONSE;
				return withCrc(rwc);
			}
			if(op==ShimmerObject.SET_CRC_COMMAND) {
				// The firmware switches to the new mode before it replies, so the ACK is in it
				crcBytes = BT_CRC_MODE.values()[command[1]].getNumCrcBytes();
			}
			// Every other command here is a SET, which the firmware acknowledges
			return withCrc(ACK);
		}

		boolean wrote(byte command) {
			synchronized(written) {
				for(byte[] w:written) {
					if(w[0]==command) {
						return true;
					}
				}
			}
			return false;
		}

		@Override
		public byte[] readBytes(int byteCount, int timeout) throws SerialPortTimeoutException {
			boolean isShort = getInputBufferBytesCount()<byteCount;
			if(isShort) {
				readWaiting = true;
			}
			try {
				return super.readBytes(byteCount, timeout);
			} finally {
				if(isShort) {
					readWaiting = false;
				}
			}
		}
	}

	private ShimmerPC mDevice;
	private AnsweringRadio mRadio;
	/** How often the stream parser threw bytes away to find the next packet */
	private final AtomicInteger mResyncs = new AtomicInteger();

	@After
	public void tearDown() {
		if(mDevice!=null){
			mDevice.stopTimerCheckForAckOrResp();
			mDevice.stopTimerReadStatus();
			mDevice.disconnectNoException();
		}
	}

	/** An initialised, idle Shimmer3 on LogAndStream v1.01.014 (B8B6), its IOThread running as connect() starts it */
	private void idleShimmer3(BT_CRC_MODE crcMode) {
		mRadio = new AnsweringRadio();
		mRadio.crcBytes = crcMode.getNumCrcBytes();
		mDevice = new ShimmerPC("COM99") {
			@Override
			protected void discardBufferBytesToNextPacket() {
				mResyncs.incrementAndGet();
				super.discardBufferBytesToNextPacket();
			}
		};
		mDevice.setTestRadio(mRadio);
		mDevice.setShimmerVersionObjectAndCreateSensorMap(new ShimmerVerObject(HW_ID.SHIMMER_3, FW_ID.LOGANDSTREAM, 1, 1, 14));
		mDevice.setCurrentBtCommsCrcMode(crcMode);
		mDevice.setIsInitialised(true);
		mDevice.setBluetoothRadioState(BT_STATE.CONNECTED);
		// Queue each parsed packet rather than build an ObjectCluster from it
		mDevice.mUseProcessingThread = true;
		mDevice.mIOThread = mDevice.new IOThread();
		mDevice.mIOThread.start();
	}

	private static boolean waitFor(long timeoutMs, BooleanSupplier done) throws InterruptedException {
		long end = System.currentTimeMillis()+timeoutMs;
		while(!done.getAsBoolean() && System.currentTimeMillis()<end){
			Thread.sleep(2);
		}
		return done.getAsBoolean();
	}

	/**
	 * Starts streaming and answers START_STREAMING_COMMAND with firstRead. Once the IOThread is
	 * blocked on the port for more, sends secondRead.
	 */
	private void startStreaming(byte[] firstRead, byte[] secondRead) throws Exception {
		mRadio.startReply = firstRead;
		mDevice.startStreaming();
		mDevice.setPacketSize(PACKET_SIZE);
		assertTrue("START_STREAMING was sent", mRadio.startSent.await(5, TimeUnit.SECONDS));
		if(secondRead.length>0){
			assertTrue("the IOThread took the first read and waits for more", waitFor(3000, () -> mRadio.readWaiting));
			mRadio.queue(secondRead);
		}
	}

	/** Has a 0x00 and a 0xFF in it, which a resync would take for the start of a frame */
	private static byte[] payload(int i) {
		return new byte[] {(byte) (0x10*i), 0x00, 0x01, (byte) 0xFF, 0x07, 0x3C, 0x08, 0x3F, 0x09};
	}

	private static byte[] dataPacket(byte[] payload, int crcBytes) {
		byte[] frame = new byte[1+payload.length];
		frame[0] = ShimmerObject.DATA_PACKET;
		System.arraycopy(payload, 0, frame, 1, payload.length);
		return withCrc(frame, crcBytes);
	}

	/** Three data packets, then the start of the fourth, which the parser needs to take the third */
	private static byte[] threePackets(int crcBytes) {
		return WaitingTestRadio.concat(dataPacket(payload(1), crcBytes), dataPacket(payload(2), crcBytes),
				dataPacket(payload(3), crcBytes), new byte[] {ShimmerObject.DATA_PACKET});
	}

	/** The frame followed by the link CRC over all of it, low byte first */
	private static byte[] withCrc(byte[] frame, int crcBytes) {
		byte[] crc = ShimmerCrc.shimmerUartCrcCalc(frame, frame.length);
		byte[] framed = Arrays.copyOf(frame, frame.length+crcBytes);
		System.arraycopy(crc, 0, framed, frame.length, crcBytes);
		return framed;
	}

	/** The reply to START_STREAMING_COMMAND: a bare ACK and its CRC */
	private static byte[] bareAck(int crcBytes) {
		return withCrc(new byte[] {ACK}, crcBytes);
	}

	private List<String> parsedPackets() {
		List<String> parsed = new ArrayList<String>();
		// Package-private, so ShimmerPC does not inherit it
		ShimmerBluetooth device = mDevice;
		for(RawBytePacketWithPCTimeStamp packet:device.mABQPacketByeArray){
			parsed.add(UtilShimmer.bytesToHexStringWithSpacesFormatted(packet.mDataArray));
		}
		return parsed;
	}

	/** Every packet parsed, once and in order, with no byte thrown away on the way */
	private void assertCleanStreamStart() throws InterruptedException {
		List<String> expected = Arrays.asList(UtilShimmer.bytesToHexStringWithSpacesFormatted(payload(1)),
				UtilShimmer.bytesToHexStringWithSpacesFormatted(payload(2)),
				UtilShimmer.bytesToHexStringWithSpacesFormatted(payload(3)));
		waitFor(3000, () -> parsedPackets().size()>=expected.size());
		assertTrue("streaming", mDevice.isStreaming());
		assertEquals("every data packet is parsed, once and in order", expected, parsedPackets());
		assertEquals("the stream parser never had to resync: no CRC byte reached it", 0, mResyncs.get());
	}

	/** As on B8B6: FF F4 arrive together, and 65 comes in the next read with the first packets */
	@Test
	public void aTwoByteCrcSplitAfterItsFirstByteStaysOutOfTheStream() throws Exception {
		idleShimmer3(BT_CRC_MODE.TWO_BYTE_CRC);
		byte[] ack = bareAck(2);
		startStreaming(Arrays.copyOf(ack, 2), WaitingTestRadio.concat(new byte[] {ack[2]}, threePackets(2)));
		assertCleanStreamStart();
	}

	@Test
	public void aTwoByteCrcInTheReadAfterItsAckStaysOutOfTheStream() throws Exception {
		idleShimmer3(BT_CRC_MODE.TWO_BYTE_CRC);
		byte[] ack = bareAck(2);
		startStreaming(new byte[] {ACK}, WaitingTestRadio.concat(Arrays.copyOfRange(ack, 1, 3), threePackets(2)));
		assertCleanStreamStart();
	}

	@Test
	public void aOneByteCrcInTheReadAfterItsAckStaysOutOfTheStream() throws Exception {
		idleShimmer3(BT_CRC_MODE.ONE_BYTE_CRC);
		byte[] ack = bareAck(1);
		startStreaming(new byte[] {ACK}, WaitingTestRadio.concat(new byte[] {ack[1]}, threePackets(1)));
		assertCleanStreamStart();
	}

	/** The ACK, its CRC and the first packets in one read: none of the packets is cleared away */
	@Test
	public void packetsThatArriveWithTheAckAreKept() throws Exception {
		idleShimmer3(BT_CRC_MODE.TWO_BYTE_CRC);
		startStreaming(WaitingTestRadio.concat(bareAck(2), threePackets(2)), new byte[0]);
		assertCleanStreamStart();
	}

	/** Unchanged with no link CRC: the ACK is all there is */
	@Test
	public void withNoCrcTheFirstPacketsAfterTheAckAreParsed() throws Exception {
		idleShimmer3(BT_CRC_MODE.OFF);
		startStreaming(new byte[] {ACK}, threePackets(0));
		assertCleanStreamStart();
	}

	/**
	 * The ACK to SET_CRC_COMMAND is in the mode it sets: turning a 2-byte CRC off is answered by a
	 * bare FF. Reading a CRC after it would wait for bytes that never come (for ever on Android,
	 * whose reads block), then take the next reply's for it.
	 */
	@Test
	public void theAckThatTurnsTheCrcOffCarriesNoCrc() throws Exception {
		idleShimmer3(BT_CRC_MODE.TWO_BYTE_CRC);
		long sentAt = System.currentTimeMillis();
		assertTrue(mDevice.writeBtCommsCrcMode(BT_CRC_MODE.OFF));
		mDevice.writeAccelRange(1);
		assertTrue("both commands acknowledged", waitFor(3000,
				() -> mRadio.wrote(ShimmerObject.SET_ACCEL_SENSITIVITY_COMMAND) && mDevice.getListofInstructions().isEmpty()));
		long took = System.currentTimeMillis()-sentAt;
		assertTrue("at once, with no wait for a CRC (" + took + " ms)", took<1500);
		assertEquals(BT_CRC_MODE.OFF, mDevice.getCurrentBtCommsCrcMode());
		assertNotEquals(BT_STATE.CONNECTION_LOST, mDevice.getBluetoothRadioState());
	}

	/** Turning a CRC on, as the connect sequence does: the ACK carries the new CRC, which is read with it */
	@Test
	public void theAckThatTurnsTheCrcOnCarriesTheNewCrc() throws Exception {
		idleShimmer3(BT_CRC_MODE.OFF);
		assertTrue(mDevice.writeBtCommsCrcMode(BT_CRC_MODE.TWO_BYTE_CRC));
		assertTrue("SET_CRC acknowledged", waitFor(3000,
				() -> mRadio.wrote(ShimmerObject.SET_CRC_COMMAND) && mDevice.getListofInstructions().isEmpty()));
		assertEquals(BT_CRC_MODE.TWO_BYTE_CRC, mDevice.getCurrentBtCommsCrcMode());
		assertEquals("the ACK's CRC is read with it, not left on the port", 0, mRadio.getInputBufferBytesCount());

		byte[] ack = bareAck(2);
		startStreaming(Arrays.copyOf(ack, 2), WaitingTestRadio.concat(new byte[] {ack[2]}, threePackets(2)));
		assertCleanStreamStart();
	}
}
