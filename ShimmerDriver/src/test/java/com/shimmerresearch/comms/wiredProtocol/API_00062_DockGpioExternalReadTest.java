package com.shimmerresearch.comms.wiredProtocol;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;

import org.junit.Test;

import com.shimmerresearch.comms.serialPortInterface.ByteLevelDataCommListener;
import com.shimmerresearch.comms.serialPortInterface.InterfaceSerialPortHal;
import com.shimmerresearch.comms.serialPortInterface.SerialPortListener;
import com.shimmerresearch.driver.ShimmerShell;
import com.shimmerresearch.driverUtilities.ShimmerVerDetails.FW_ID;
import com.shimmerresearch.driverUtilities.ShimmerVerDetails.HW_ID;
import com.shimmerresearch.driverUtilities.ShimmerVerObject;
import com.shimmerresearch.exceptions.ShimmerException;

/** The dock connector's pin-10 read (GET SHIMMER/MAIN_PROCESSOR property 0x0A), against the bytes in
 * log-and-stream-common's SHIMMER3_DOCK_PROTOCOL.md section 4.4. */
public class API_00062_DockGpioExternalReadTest {

	private static final byte[] REQUEST = bytes(0x24, 0x03, 0x02, 0x01, 0x0A, 0x52, 0x66);
	private static final byte[] LOW = bytes(0x24, 0x02, 0x03, 0x01, 0x0A, 0x00, 0xB7, 0xBA);
	private static final byte[] HIGH = bytes(0x24, 0x02, 0x03, 0x01, 0x0A, 0x01, 0x96, 0xAA);
	private static final byte[] NOT_READ = bytes(0x24, 0x02, 0x03, 0x01, 0x0A, 0x02, 0xF5, 0x9A);
	private static final byte[] BAD_CMD = bytes(0x24, 0xFC, 0xBA, 0x82);

	@Test
	public void theRequestIsAGetOfProperty0x0A() {
		ScriptedPort port = new ScriptedPort(LOW);
		CommsProtocolWiredShimmerViaDock uart = new CommsProtocolWiredShimmerViaDock("COM_TEST", "SD.01.01", port);
		byte[] tx = uart.assembleTxPacket(UartPacketDetails.UART_PACKET_CMD.READ.toCmdByte(),
				UartPacketDetails.UART_COMPONENT_AND_PROPERTY.MAIN_PROCESSOR.GPIO_EXTERNAL, null);
		assertArrayEquals(REQUEST, tx);
	}

	@Test
	public void shimmer3ReportsPin10FromLogAndStreamV1_01_016() {
		assertFalse(supportsPin10(HW_ID.SHIMMER_3, FW_ID.LOGANDSTREAM, 1, 1, 15));
		assertTrue(supportsPin10(HW_ID.SHIMMER_3, FW_ID.LOGANDSTREAM, 1, 1, 16));
		assertTrue(supportsPin10(HW_ID.SHIMMER_3, FW_ID.LOGANDSTREAM, 1, 2, 0));
	}

	@Test
	public void shimmer3RReportsPin10FromLogAndStreamV1_01_032() {
		assertFalse(supportsPin10(HW_ID.SHIMMER_3R, FW_ID.LOGANDSTREAM, 1, 1, 31));
		assertTrue(supportsPin10(HW_ID.SHIMMER_3R, FW_ID.LOGANDSTREAM, 1, 1, 32));
		assertTrue(supportsPin10(HW_ID.SHIMMER_3R, FW_ID.LOGANDSTREAM, 2, 0, 0));
	}

	@Test
	public void eachHardwareHasItsOwnFirstVersion() {
		// The Shimmer3's first version is not the Shimmer3R's
		assertFalse(supportsPin10(HW_ID.SHIMMER_3R, FW_ID.LOGANDSTREAM, 1, 1, 16));
	}

	@Test
	public void otherFirmwareDoesNotReportPin10() {
		assertFalse(supportsPin10(HW_ID.SHIMMER_3, FW_ID.SDLOG, 1, 1, 16));
		assertFalse(supportsPin10(HW_ID.SHIMMER_3, FW_ID.BTSTREAM, 1, 1, 16));
	}

	private static boolean supportsPin10(int hardware, int firmware, int major, int minor, int internal) {
		ShimmerShell shimmer = new ShimmerShell();
		shimmer.setShimmerVersionObject(new ShimmerVerObject(hardware, firmware, major, minor, internal));
		return shimmer.isSupportedGpioExternalRead();
	}

	@Test
	public void readsLow() throws Exception {
		assertEquals(CommsProtocolWiredShimmerViaDock.GPIO_EXTERNAL_LOW, read(LOW));
	}

	@Test
	public void readsHigh() throws Exception {
		assertEquals(CommsProtocolWiredShimmerViaDock.GPIO_EXTERNAL_HIGH, read(HIGH));
	}

	@Test
	public void readsNotRead() throws Exception {
		assertEquals(CommsProtocolWiredShimmerViaDock.GPIO_EXTERNAL_NOT_READ, read(NOT_READ));
	}

	@Test
	public void sendsExactlyTheRequest() throws Exception {
		ScriptedPort port = new ScriptedPort(HIGH);
		new CommsProtocolWiredShimmerViaDock("COM_TEST", "SD.01.01", port).readGpioExternal();
		assertArrayEquals(REQUEST, port.sent());
	}

	@Test
	public void firmwareWithoutTheReadAnswersBadCmd() {
		try {
			read(BAD_CMD);
			fail("BAD_CMD must throw");
		} catch (DockException de) {
			assertEquals(ErrorCodesWiredProtocol.SHIMMERUART_COMM_ERR_RESPONSE_BAD_CMD, de.mErrorCodeLowLevel);
			assertEquals(ErrorCodesWiredProtocol.SHIMMERUART_CMD_ERR_GPIO_EXTERNAL_GET, de.mErrorCode);
		}
	}

	private static int read(byte[] reply) throws DockException {
		return new CommsProtocolWiredShimmerViaDock("COM_TEST", "SD.01.01", new ScriptedPort(reply)).readGpioExternal();
	}

	private static byte[] bytes(int... values) {
		byte[] b = new byte[values.length];
		for(int i=0; i<values.length; i++) {
			b[i] = (byte) values[i];
		}
		return b;
	}

	/** A serial port that answers each write with one scripted reply, as the dock UART does. */
	private static class ScriptedPort implements InterfaceSerialPortHal {
		private final byte[] mReply;
		private final Deque<Byte> mRx = new ArrayDeque<Byte>();
		private final ByteArrayOutputStream mTx = new ByteArrayOutputStream();
		private SerialPortListener mListener;
		private boolean mConnected = false;

		ScriptedPort(byte[] reply) {
			mReply = reply;
		}

		synchronized byte[] sent() {
			return mTx.toByteArray();
		}

		@Override
		public void txBytes(byte[] buf) throws ShimmerException {
			synchronized (this) {
				mTx.write(buf, 0, buf.length);
				for(byte b:mReply) {
					mRx.add(b);
				}
			}
			final SerialPortListener listener = mListener;
			new Thread(new Runnable() {
				@Override
				public void run() {
					listener.serialPortRxEvent(mReply.length);
				}
			}, "ScriptedPort-rx").start();
		}

		@Override
		public synchronized byte[] rxBytes(int numBytes) throws ShimmerException {
			int n = Math.min(numBytes, mRx.size());
			byte[] b = new byte[n];
			for(int i=0; i<n; i++) {
				b[i] = mRx.poll();
			}
			return b;
		}

		@Override
		public void registerSerialPortRxEventCallback(SerialPortListener listener) {
			mListener = listener;
		}

		@Override
		public void connect() {
			mConnected = true;
		}

		@Override
		public void disconnect() {
			mConnected = false;
		}

		@Override
		public void closeSafely() {
			mConnected = false;
		}

		@Override
		public synchronized void clearSerialPortRxBuffer() {
			mRx.clear();
		}

		@Override
		public boolean isSerialPortReaderStarted() {
			return true;
		}

		@Override
		public void setVerboseMode(boolean verboseMode, boolean isDebugMode) {
		}

		@Override
		public synchronized boolean bytesAvailableToBeRead() {
			return !mRx.isEmpty();
		}

		@Override
		public synchronized int availableBytes() {
			return mRx.size();
		}

		@Override
		public boolean isConnected() {
			return mConnected;
		}

		@Override
		public boolean isDisonnected() {
			return !mConnected;
		}

		@Override
		public void eventDeviceConnected() {
		}

		@Override
		public void eventDeviceDisconnected() {
		}

		@Override
		public void addByteLevelDataCommListener(ByteLevelDataCommListener spl) {
		}

		@Override
		public void clearByteLevelDataCommListener() {
		}

		@Override
		public void setTimeout(int timeout) {
		}

		@Override
		public String toString() {
			return "ScriptedPort " + Arrays.toString(mReply);
		}
	}
}
