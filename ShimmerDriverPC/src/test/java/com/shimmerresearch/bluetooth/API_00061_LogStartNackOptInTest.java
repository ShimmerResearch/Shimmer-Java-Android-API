package com.shimmerresearch.bluetooth;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;

import org.junit.After;
import org.junit.Test;

import com.shimmerresearch.bluetooth.ShimmerBluetooth.SHIMMER_FEATURE;
import com.shimmerresearch.comms.wiredProtocol.ShimmerCrc;
import com.shimmerresearch.driver.ShimmerObject;
import com.shimmerresearch.driverUtilities.ShimmerVerDetails.FW_ID;
import com.shimmerresearch.driverUtilities.ShimmerVerDetails.HW_ID;
import com.shimmerresearch.driverUtilities.ShimmerVerObject;
import com.shimmerresearch.pcDriver.ShimmerPC;
import com.shimmerresearch.shimmer3.communication.ByteCommunication;
import com.shimmerresearch.shimmer3.communication.ByteCommunicationSimulatorS3R;
import com.shimmerresearch.shimmer3.communication.ByteCommunicationTestUtils;
import com.shimmerresearch.verisense.communication.ByteCommunicationListener;

import jssc.SerialPortException;
import jssc.SerialPortTimeoutException;

/**
 * DEV-1701: the firmware NACKs a log start it cannot carry out (DEV-1431) only
 * for a host that opts in, with SET_FEATURE (0xB7) and FEATURE_LOG_START_NACK
 * (4), and the opt-in lasts for the connection. So the connect sequence sends
 * {@code [0xB7][4][1]} to firmware that has SET_FEATURE. Firmware with
 * SET_FEATURE but not the feature NACKs it, which is an answer, not a refusal:
 * the connection carries on and the application is not told. Firmware older
 * than SET_FEATURE takes the bytes after 0xB7 as commands, so it is not sent.
 * <p>
 * No hardware: the IOThread runs over an in-memory radio that answers as the
 * firmware does, and one test runs the whole connect sequence against the
 * Shimmer3R simulator.
 *
 * @author Mark Nolan
 */
public class API_00061_LogStartNackOptInTest {

	private static final byte FEATURE_LOG_START_NACK = (byte) SHIMMER_FEATURE.LOG_START_NACK.ordinal();

	private static class AnsweringRadio implements ByteCommunication {
		final ConcurrentLinkedDeque<Byte> rx = new ConcurrentLinkedDeque<Byte>();
		final List<byte[]> written = Collections.synchronizedList(new ArrayList<byte[]>());
		/** How the firmware answers FEATURE_LOG_START_NACK */
		final byte logStartNackAnswer;

		AnsweringRadio(byte logStartNackAnswer) {
			this.logStartNackAnswer = logStartNackAnswer;
		}

		int countWritten(byte command) {
			int count = 0;
			synchronized(written){
				for(byte[] w:written){
					if(w[0]==command){
						count++;
					}
				}
			}
			return count;
		}

		@Override
		public boolean writeBytes(byte[] buffer) {
			written.add(buffer.clone());
			if(buffer[0]==ShimmerObject.SET_FEATURE && buffer[1]==FEATURE_LOG_START_NACK){
				rx.add(logStartNackAnswer);
			}
			else {
				// Every other command here is a SET, which the firmware acknowledges
				rx.add(ShimmerObject.ACK_COMMAND_PROCESSED);
			}
			return true;
		}

		@Override
		public byte[] readBytes(int byteCount, int timeout) throws SerialPortTimeoutException {
			if(rx.size()<byteCount){
				throw new SerialPortTimeoutException("TEST", "readBytes", timeout);
			}
			byte[] out = new byte[byteCount];
			for(int i=0;i<byteCount;i++){
				out[i] = rx.poll();
			}
			return out;
		}

		@Override public int getInputBufferBytesCount() { return rx.size(); }
		@Override public boolean isOpened() { return true; }
		@Override public boolean closePort() { return true; }
		@Override public boolean openPort() { return true; }
		@Override public boolean setParams(int i, int j, int k, int l) { return true; }
		@Override public boolean purgePort(int i) { return true; }
		@Override public void setByteCommunicationListener(ByteCommunicationListener byteCommListener) { }
		@Override public void removeRadioListenerList() { }
	}

	/** Records what the application would be told */
	private static class WatchedShimmer extends ShimmerPC {
		private static final long serialVersionUID = 1L;
		final List<Byte> commandsRefused = Collections.synchronizedList(new ArrayList<Byte>());
		volatile boolean connectionLost = false;

		WatchedShimmer() {
			super("COM99");
		}

		@Override
		public void startTimerReadStatus() {
			// As ByteCommunicationTestUtils.newShimmerPCWithoutStatusTimer, for the connect test (DEV-1198)
		}

		@Override
		protected void eventCommandRefused(byte command) {
			commandsRefused.add(command);
			super.eventCommandRefused(command);
		}

		@Override
		protected void connectionLost() {
			connectionLost = true;
			super.connectionLost();
		}
	}

	private WatchedShimmer mDevice;

	@After
	public void tearDown() {
		if(mDevice!=null){
			mDevice.stopTimerCheckForAckOrResp();
			mDevice.disconnectNoException();
		}
	}

	/** A connected Shimmer, not streaming, with its IOThread running as connect() starts it */
	private AnsweringRadio connectedShimmer(ShimmerVerObject svo, byte logStartNackAnswer) {
		AnsweringRadio radio = new AnsweringRadio(logStartNackAnswer);
		mDevice = new WatchedShimmer();
		mDevice.setTestRadio(radio);
		mDevice.setShimmerVersionObjectAndCreateSensorMap(svo);
		mDevice.setIsInitialised(true);
		mDevice.mIOThread = mDevice.new IOThread();
		mDevice.mIOThread.start();
		return radio;
	}

	/** Waits for the instruction list to empty, well inside the 5 s ACK timer that drops the connection */
	private void waitForInstructionsDone(long timeoutMs) throws InterruptedException {
		long end = System.currentTimeMillis()+timeoutMs;
		while((!mDevice.getListofInstructions().isEmpty() || mDevice.isInstructionStackLock()) && System.currentTimeMillis()<end){
			Thread.sleep(10);
		}
		assertTrue("every instruction answered", mDevice.getListofInstructions().isEmpty());
	}

	private static final ShimmerVerObject S3R_V1_1_25 = new ShimmerVerObject(HW_ID.SHIMMER_3R, FW_ID.LOGANDSTREAM, 1, 1, 25);

	@Test
	public void featureIdIsFour() {
		assertEquals("FEATURE_LOG_START_NACK in log-and-stream-common", 4, SHIMMER_FEATURE.LOG_START_NACK.ordinal());
	}

	@Test
	public void anAckMeansTheFirmwareNacksRefusedStarts() throws Exception {
		AnsweringRadio radio = connectedShimmer(S3R_V1_1_25, ShimmerObject.ACK_COMMAND_PROCESSED);
		assertNull("unknown until answered", mDevice.isLogStartNackEnabled());
		assertTrue(mDevice.writeLogStartNack(true));
		waitForInstructionsDone(2000);
		assertEquals(Boolean.TRUE, mDevice.isLogStartNackEnabled());
		assertArrayEquals(new byte[] {ShimmerObject.SET_FEATURE, FEATURE_LOG_START_NACK, 1}, radio.written.get(0));
		assertTrue(mDevice.commandsRefused.isEmpty());
	}

	@Test
	public void anAckedOptOutTurnsItOff() throws Exception {
		AnsweringRadio radio = connectedShimmer(S3R_V1_1_25, ShimmerObject.ACK_COMMAND_PROCESSED);
		mDevice.writeLogStartNack(true);
		mDevice.writeLogStartNack(false);
		waitForInstructionsDone(2000);
		assertEquals(Boolean.FALSE, mDevice.isLogStartNackEnabled());
		assertArrayEquals(new byte[] {ShimmerObject.SET_FEATURE, FEATURE_LOG_START_NACK, 0}, radio.written.get(1));
	}

	@Test
	public void aNackMeansNoFeatureAndTheConnectionCarriesOn() throws Exception {
		AnsweringRadio radio = connectedShimmer(S3R_V1_1_25, ShimmerObject.NACK_COMMAND_PROCESSED);
		mDevice.writeLogStartNack(true);
		// Queued behind the opt-in, as the connect sequence queues the rest
		mDevice.writeSetFeatureCommand(SHIMMER_FEATURE.NONE.ordinal(), 0);
		waitForInstructionsDone(2000);
		assertEquals(Boolean.FALSE, mDevice.isLogStartNackEnabled());
		assertEquals("the command behind it was sent", 2, radio.countWritten(ShimmerObject.SET_FEATURE));
		assertTrue("the application is not told a command was refused", mDevice.commandsRefused.isEmpty());
		assertFalse(mDevice.connectionLost);
	}

	@Test
	public void firmwareOlderThanSetFeatureIsNotSentIt() {
		ShimmerVerObject[] older = {
				new ShimmerVerObject(HW_ID.SHIMMER_3R, FW_ID.LOGANDSTREAM, 1, 0, 51),
				new ShimmerVerObject(HW_ID.SHIMMER_3, FW_ID.LOGANDSTREAM, 1, 0, 16),
				new ShimmerVerObject(HW_ID.SHIMMER_3, FW_ID.BTSTREAM, 0, 8, 1),
		};
		for(ShimmerVerObject svo:older){
			WatchedShimmer shimmer = new WatchedShimmer();
			shimmer.setShimmerVersionObjectAndCreateSensorMap(svo);
			assertFalse(svo.getFirmwareVersionParsed(), shimmer.writeLogStartNack(true));
			assertEquals(svo.getFirmwareVersionParsed(), Boolean.FALSE, shimmer.isLogStartNackEnabled());
			assertTrue(svo.getFirmwareVersionParsed(), shimmer.getListofInstructions().isEmpty());
		}

		ShimmerVerObject[] first = {
				new ShimmerVerObject(HW_ID.SHIMMER_3R, FW_ID.LOGANDSTREAM, 1, 0, 52),
				new ShimmerVerObject(HW_ID.SHIMMER_3, FW_ID.LOGANDSTREAM, 1, 0, 17),
		};
		for(ShimmerVerObject svo:first){
			WatchedShimmer shimmer = new WatchedShimmer();
			shimmer.setShimmerVersionObjectAndCreateSensorMap(svo);
			assertTrue(svo.getFirmwareVersionParsed(), shimmer.writeLogStartNack(true));
			assertEquals(svo.getFirmwareVersionParsed(), 1, shimmer.getListofInstructions().size());
		}
	}

	/** The Shimmer3R simulator, reporting LogAndStream v1.0.52 and answering SET_FEATURE */
	private static class SimulatorS3RWithSetFeature extends ByteCommunicationSimulatorS3R {
		final List<byte[]> setFeatures = Collections.synchronizedList(new ArrayList<byte[]>());
		/** Every command, in order */
		final List<byte[]> written = Collections.synchronizedList(new ArrayList<byte[]>());
		final byte logStartNackAnswer;
		/** Whether the driver has turned the link CRC on, after which a bare ACK or NACK carries its CRC */
		volatile boolean crcOn = false;

		SimulatorS3RWithSetFeature(byte logStartNackAnswer) {
			super("COM99");
			this.logStartNackAnswer = logStartNackAnswer;
		}

		@Override
		protected void txFirmwareVersion() {
			mBufferAdd((byte) 0xff, (byte) 0x2f, (byte) 0x03, (byte) 0x00, (byte) 0x01, (byte) 0x00, (byte) 0x00, (byte) 52);
		}

		@Override
		public boolean writeBytes(byte[] buffer) throws SerialPortException {
			written.add(buffer.clone());
			if(buffer[0]==ShimmerObject.SET_CRC_COMMAND){
				crcOn = buffer.length>1 && buffer[1]!=0;
			}
			if(buffer[0]==ShimmerObject.SET_FEATURE){
				setFeatures.add(buffer.clone());
				// No event channel in this build; feature 4 as the test asks
				byte answer = buffer[1]==FEATURE_LOG_START_NACK ? logStartNackAnswer : ShimmerObject.NACK_COMMAND_PROCESSED;
				mBufferAdd(answer);
				if(crcOn){
					mBufferAdd(ShimmerCrc.shimmerUartCrcCalc(new byte[] {answer}, 1));
				}
				return true;
			}
			return super.writeBytes(buffer);
		}

		private void mBufferAdd(byte... bytes) {
			for(byte b:bytes){
				addToBuffer(b);
			}
		}
	}

	/** Index of the opt-in among the commands written, or -1 */
	private static int indexOfOptIn(SimulatorS3RWithSetFeature radio) {
		synchronized(radio.written){
			for(int i=0;i<radio.written.size();i++){
				byte[] w = radio.written.get(i);
				if(w[0]==ShimmerObject.SET_FEATURE && w.length>1 && w[1]==FEATURE_LOG_START_NACK){
					return i;
				}
			}
		}
		return -1;
	}

	/**
	 * Runs the connect sequence until the command after the opt-in has gone out.
	 * The simulator's canned replies carry no real link CRC, which v1.0.52 turns
	 * on, so the sequence is not followed to its end: what matters here is that
	 * the opt-in is sent, answered, and does not hold up what follows it.
	 */
	private void theConnectSequenceOptsIn(byte answer, Boolean expected) throws InterruptedException {
		SimulatorS3RWithSetFeature radio = new SimulatorS3RWithSetFeature(answer);
		mDevice = new WatchedShimmer();
		mDevice.setTestRadio(radio);
		mDevice.connect("", "");
		long deadline = System.currentTimeMillis() + ByteCommunicationTestUtils.CONNECT_TIMEOUT_MS;
		int optIn = -1;
		while(System.currentTimeMillis()<deadline){
			optIn = indexOfOptIn(radio);
			if(optIn>=0 && radio.written.size()>optIn+1){
				break;
			}
			Thread.sleep(10);
		}

		assertTrue("the connect sequence sent the opt-in", optIn>=0);
		assertArrayEquals(new byte[] {ShimmerObject.SET_FEATURE, FEATURE_LOG_START_NACK, 1}, radio.written.get(optIn));
		assertTrue("the connect sequence went on after its answer", radio.written.size()>optIn+1);
		assertEquals(expected, mDevice.isLogStartNackEnabled());
		assertTrue("the application is not told of either NACK", mDevice.commandsRefused.isEmpty());
		assertFalse(mDevice.connectionLost);
	}

	@Test
	public void theConnectSequenceOptsIn() throws InterruptedException {
		theConnectSequenceOptsIn(ShimmerObject.ACK_COMMAND_PROCESSED, Boolean.TRUE);
	}

	@Test
	public void theConnectSequenceCarriesOnWhenTheFeatureIsNacked() throws InterruptedException {
		theConnectSequenceOptsIn(ShimmerObject.NACK_COMMAND_PROCESSED, Boolean.FALSE);
	}
}
