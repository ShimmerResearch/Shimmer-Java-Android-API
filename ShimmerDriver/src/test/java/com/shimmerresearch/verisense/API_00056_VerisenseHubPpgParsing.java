package com.shimmerresearch.verisense;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;

import org.junit.Before;
import org.junit.Test;

import com.shimmerresearch.driver.Configuration.COMMUNICATION_TYPE;
import com.shimmerresearch.driver.Configuration.Verisense;
import com.shimmerresearch.driver.ObjectCluster;
import com.shimmerresearch.driverUtilities.ChannelDetails.CHANNEL_TYPE;
import com.shimmerresearch.driverUtilities.ExpansionBoardDetails;
import com.shimmerresearch.driverUtilities.ShimmerVerDetails.FW_ID;
import com.shimmerresearch.driverUtilities.ShimmerVerDetails.HW_ID;
import com.shimmerresearch.driverUtilities.ShimmerVerObject;
import com.shimmerresearch.sensors.AbstractSensor.SENSORS;
import com.shimmerresearch.verisense.communication.payloads.OperationalConfigPayload.OP_CONFIG_BYTE_INDEX;
import com.shimmerresearch.verisense.payloaddesign.AsmBinaryFileConstants.PAYLOAD_CONFIG_BYTE_INDEX;
import com.shimmerresearch.verisense.payloaddesign.DataBlockDetails;
import com.shimmerresearch.verisense.payloaddesign.DataSegmentDetails;
import com.shimmerresearch.verisense.payloaddesign.PayloadContentsDetailsV8orAbove;
import com.shimmerresearch.verisense.payloaddesign.UtilCsvSplitting;
import com.shimmerresearch.verisense.sensors.SensorMAX86176;

/**
 * Pulse+ hub PPG (sensor ID 4 on SR68-9/10, the MAX86176 behind the MAX32674C
 * hub), DEV-1593, on synthetic blocks. The rule under test
 * (verisense-firmware docs/VERISENSE_SENSOR_DATA_STORAGE_FORMAT.md section 4.4):
 * <ul>
 * <li>FW 2.02.000 and later: {@code [count:u8]}, then {@code count} samples of
 * the enabled channels of green, IR and red, each a SIGNED 24-bit
 * little-endian integer (DEV-1619), in that order. Enables: header byte 17 /
 * GEN_CFG_1, green 0x40, red 0x20, IR 0x10; blue (0x04) ignored.</li>
 * <li>Earlier: N samples x 9 bytes, no count, decoded unsigned as before, with
 * a warning that "IR" and "red" are not those LEDs (DEV-1619). N comes from a
 * stream frame's length; a stored payload cannot give it (DEV-1193).</li>
 * <li>Rate: 25 Hz, or 200 Hz from FW 2.02.000 when PPG_SR (header byte 21 /
 * op byte 60, bits 4..2) is 2 or more.</li>
 * </ul>
 * Before this the driver read these blocks as first-generation MAX86916 ones:
 * red/IR/green/blue order, big-endian, 17 samples a block, the MAX86916 rate
 * table.
 */
public class API_00056_VerisenseHubPpgParsing {

	private static final int GREEN = 0x40;
	private static final int RED = 0x20;
	private static final int IR = 0x10;
	private static final int BLUE = 0x04;

	private static final int[] FW_2_2_0 = {2, 2, 0};
	private static final int[] FW_2_1_5 = {2, 1, 5};

	private static final String PPG_GREEN = SensorMAX86176.ObjectClusterSensorName.PPG_GREEN;
	private static final String PPG_IR = SensorMAX86176.ObjectClusterSensorName.PPG_IR;
	private static final String PPG_RED = SensorMAX86176.ObjectClusterSensorName.PPG_RED;

	@Before
	public void clearSplittingState() {
		UtilCsvSplitting.clearMapOfSamplingRateLimitsPerSensor();
	}

	// ------------------------------------------------------------------------
	// Fixtures
	// ------------------------------------------------------------------------

	/**
	 * A device as a stored payload's 32-byte header leaves it.
	 *
	 * @param channelEnables header byte 17 (PAYLOAD_CONFIG2): GREEN | RED | IR | BLUE
	 * @param ppgSr PPG_SR, written into bits 4..2 of header byte 21
	 */
	private static VerisenseDevice setupStoredDevice(int[] fw, int hwMinor, int channelEnables, int ppgSr) {
		VerisenseDevice device = new VerisenseDevice(COMMUNICATION_TYPE.SD);
		byte[] configBytes = new byte[32];
		configBytes[PAYLOAD_CONFIG_BYTE_INDEX.PAYLOAD_CONFIG0] = (byte) 0x10; // extended-config flag
		configBytes[PAYLOAD_CONFIG_BYTE_INDEX.REV_FW_MAJOR] = (byte) fw[0];
		configBytes[PAYLOAD_CONFIG_BYTE_INDEX.REV_FW_MINOR] = (byte) fw[1];
		configBytes[PAYLOAD_CONFIG_BYTE_INDEX.REV_FW_INTERNAL_LSB] = (byte) fw[2];
		configBytes[PAYLOAD_CONFIG_BYTE_INDEX.RESET_REASON] = (byte) 0xFF;
		configBytes[PAYLOAD_CONFIG_BYTE_INDEX.REV_HW_MAJOR] = (byte) HW_ID.VERISENSE_PULSE_PLUS;
		configBytes[PAYLOAD_CONFIG_BYTE_INDEX.REV_HW_MINOR] = (byte) hwMinor;
		configBytes[PAYLOAD_CONFIG_BYTE_INDEX.PAYLOAD_CONFIG2] = (byte) channelEnables; // header byte 17
		configBytes[PAYLOAD_CONFIG_BYTE_INDEX.PAYLOAD_CONFIG6] = (byte) ((ppgSr & 0x07) << 2); // header byte 21
		configBytes[PAYLOAD_CONFIG_BYTE_INDEX.GEN_CFG_3] = (byte) 0x02; // LED mode
		device.configBytesParse(configBytes, COMMUNICATION_TYPE.SD);
		return device;
	}

	private static VerisenseDevice setupStoredDevice(int[] fw, int channelEnables, int ppgSr) {
		return setupStoredDevice(fw, 9, channelEnables, ppgSr);
	}

	/**
	 * A device as a live connection leaves it: production config (version,
	 * SR68-9), then the operational config.
	 *
	 * @param channelEnables GEN_CFG_1 (op byte 2): GREEN | RED | IR | BLUE
	 * @param ppgSr PPG_SR, written into bits 4..2 of op byte 60
	 */
	private static VerisenseDevice setupStreamingDevice(int[] fw, int channelEnables, int ppgSr) {
		VerisenseDevice device = new VerisenseDevice(COMMUNICATION_TYPE.BLUETOOTH);
		device.setShimmerVersionObject(new ShimmerVerObject(HW_ID.VERISENSE_PULSE_PLUS, FW_ID.UNKNOWN, fw[0], fw[1], fw[2]));
		device.setHardwareVersion(HW_ID.VERISENSE_PULSE_PLUS);
		device.setExpansionBoardDetails(new ExpansionBoardDetails(HW_ID.VERISENSE_PULSE_PLUS, 9, -1));
		device.sensorAndConfigMapsCreate();

		byte[] opConfig = new byte[128];
		opConfig[OP_CONFIG_BYTE_INDEX.GEN_CFG_1] = (byte) channelEnables;
		opConfig[OP_CONFIG_BYTE_INDEX.PPG_MODE_CONFIG2] = (byte) ((ppgSr & 0x07) << 2);
		device.configBytesParse(opConfig, COMMUNICATION_TYPE.BLUETOOTH);
		return device;
	}

	/** Each sample's channel values, given in green, IR, red order (null for a channel left out) */
	private static Integer[] sample(Integer green, Integer ir, Integer red) {
		return new Integer[] {green, ir, red};
	}

	private static void writeU24Le(ByteArrayOutputStream baos, int value) {
		baos.write(value & 0xFF);
		baos.write((value >> 8) & 0xFF);
		baos.write((value >> 16) & 0xFF);
	}

	/** The samples' channels in green, IR, red order, skipping the nulls */
	private static void writeSamples(ByteArrayOutputStream baos, Integer[]... samples) {
		for(Integer[] s:samples) {
			for(Integer value:s) {
				if(value!=null) {
					writeU24Le(baos, value);
				}
			}
		}
	}

	private static void writeHeader(ByteArrayOutputStream baos, long endTicks) {
		baos.write(4); // sensor ID: PPG
		baos.write((int) (endTicks & 0xFF));
		baos.write((int) ((endTicks >> 8) & 0xFF));
		baos.write((int) ((endTicks >> 16) & 0xFF));
	}

	/** FW 2.02.000 and later: [4][ticks][count][samples] */
	private static byte[] countedBlock(long endTicks, Integer[]... samples) {
		ByteArrayOutputStream baos = new ByteArrayOutputStream();
		writeHeader(baos, endTicks);
		baos.write(samples.length);
		writeSamples(baos, samples);
		return baos.toByteArray();
	}

	/** A stream frame: a block and a 2-byte CRC (never checked by the parser) */
	private static byte[] streamFrame(byte[] block) {
		byte[] frame = new byte[block.length + VerisenseDevice.STREAM_FRAME_CRC_BYTES];
		System.arraycopy(block, 0, frame, 0, block.length);
		frame[frame.length-2] = (byte) 0xA5;
		frame[frame.length-1] = (byte) 0x5A;
		return frame;
	}

	/** Earlier firmware: [4][ticks][N x (green, IR, red)], no count */
	private static byte[] uncountedBlock(long endTicks, Integer[]... samples) {
		ByteArrayOutputStream baos = new ByteArrayOutputStream();
		writeHeader(baos, endTicks);
		writeSamples(baos, samples);
		return baos.toByteArray();
	}

	private static DataBlockDetails parseStoredBlock(VerisenseDevice device, byte[] block) throws IOException {
		DataBlockDetails dataBlockDetails = device.parseDataBlockMetaData(block, 0, 0, 0, 0);
		device.parseDataBlockData(dataBlockDetails, block, 4, COMMUNICATION_TYPE.SD);
		return dataBlockDetails;
	}

	/** As VerisenseDevice's eventNewPacket handles a streamed frame */
	private static DataBlockDetails parseStreamFrame(VerisenseDevice device, byte[] frame) throws IOException {
		DataBlockDetails dataBlockDetails = device.parseDataBlockMetaData(frame, 0L);
		device.parseDataBlockData(dataBlockDetails, frame, 4, COMMUNICATION_TYPE.BLUETOOTH);
		return dataBlockDetails;
	}

	private static double uncal(ObjectCluster ojc, String channelName) {
		return ojc.getFormatClusterValue(channelName, CHANNEL_TYPE.UNCAL.toString());
	}

	private static double cal(ObjectCluster ojc, String channelName) {
		return ojc.getFormatClusterValue(channelName, CHANNEL_TYPE.CAL.toString());
	}

	/** Every channel a sample gives a value is in the OJC, raw and calibrated equal; the rest are absent */
	private static void assertSample(ObjectCluster ojc, Integer[] expected) {
		String[] names = {PPG_GREEN, PPG_IR, PPG_RED};
		for(int i=0;i<names.length;i++) {
			if(expected[i]==null) {
				assertTrue(names[i] + " should be absent", Double.isNaN(uncal(ojc, names[i])));
			} else {
				assertEquals(names[i] + " raw", expected[i].doubleValue(), uncal(ojc, names[i]), 0.0);
				assertEquals(names[i] + " calibrated", expected[i].doubleValue(), cal(ojc, names[i]), 0.0);
			}
		}
	}

	private static void assertSamples(DataBlockDetails dataBlockDetails, Integer[]... expected) {
		assertEquals(expected.length, dataBlockDetails.getSampleCount());
		assertEquals(expected.length, dataBlockDetails.getOjcArray().length);
		for(int i=0;i<expected.length;i++) {
			assertNotNull("sample " + i, dataBlockDetails.getOjcArray()[i]);
			assertSample(dataBlockDetails.getOjcArray()[i], expected[i]);
		}
	}

	private static void assertParseRefused(VerisenseDevice device, byte[] block, String expectedInMessage) {
		try {
			parseStoredBlock(device, block);
			fail("expected the block to be refused");
		} catch (IOException e) {
			assertTrue(e.getMessage(), e.getMessage().contains(expectedInMessage));
		}
	}

	// ------------------------------------------------------------------------
	// Sensor class selection
	// ------------------------------------------------------------------------

	/** SR68-9/10 get the hub class; an SR68 up to rev 8 keeps the MAX86916 */
	@Test
	public void test001_hubClassOnlyOnSecondGenerationPulsePlus() {
		for(int hwMinor:new int[] {9, 10}) {
			VerisenseDevice device = setupStoredDevice(FW_2_2_0, hwMinor, GREEN, 0);
			assertNotNull(device.getSensorMax86176());
			assertNull(device.getSensorMax86916());
			assertEquals(SENSORS.MAX86176, device.getPpgSensorClassKey());
			assertTrue(device.isHubPpgHardware());
		}

		// First-generation Pulse+ on first-generation firmware
		VerisenseDevice gen1 = setupStoredDevice(new int[] {1, 2, 88}, 8, GREEN, 0);
		assertNull(gen1.getSensorMax86176());
		assertNotNull(gen1.getSensorMax86916());
		assertEquals(SENSORS.MAX86916, gen1.getPpgSensorClassKey());
		assertFalse(gen1.isHubPpgHardware());
	}

	// ------------------------------------------------------------------------
	// FW 2.02.000: count byte, enabled channels only
	// ------------------------------------------------------------------------

	/** The spec's vector: green + red, count 2, 13 bytes of data */
	@Test
	public void test002_greenAndRed() throws IOException {
		VerisenseDevice device = setupStoredDevice(FW_2_2_0, GREEN | RED, 0);
		byte[] block = countedBlock(0x102030,
				sample(0x010203, null, -0x01ABCD),
				sample(0x07FFFF, null, 0x000001));
		assertEquals(4 + 13, block.length);

		DataBlockDetails dataBlockDetails = parseStoredBlock(device, block);
		assertEquals(13, dataBlockDetails.getQtySensorDataBytesInDatablockRaw());
		assertSamples(dataBlockDetails,
				sample(0x010203, null, -0x01ABCD),
				sample(0x07FFFF, null, 0x000001));
	}

	/** The spec's vector: IR only, count 3, 10 bytes of data */
	@Test
	public void test003_irOnly() throws IOException {
		VerisenseDevice device = setupStoredDevice(FW_2_2_0, IR, 0);
		byte[] block = countedBlock(0x000100,
				sample(null, 0x011111, null),
				sample(null, 0x022222, null),
				sample(null, 0x033333, null));
		assertEquals(4 + 10, block.length);

		DataBlockDetails dataBlockDetails = parseStoredBlock(device, block);
		assertEquals(10, dataBlockDetails.getQtySensorDataBytesInDatablockRaw());
		assertSamples(dataBlockDetails,
				sample(null, 0x011111, null),
				sample(null, 0x022222, null),
				sample(null, 0x033333, null));
	}

	/**
	 * The spec's vector: all three, count 1, 10 bytes of data. Under the
	 * first-generation reading these bytes were red, IR, green, big-endian.
	 */
	@Test
	public void test004_allThree() throws IOException {
		VerisenseDevice device = setupStoredDevice(FW_2_2_0, GREEN | IR | RED, 0);
		byte[] block = countedBlock(0x000100, sample(0x010203, 0x040506, -0x070809));
		assertEquals(4 + 10, block.length);

		DataBlockDetails dataBlockDetails = parseStoredBlock(device, block);
		assertEquals(10, dataBlockDetails.getQtySensorDataBytesInDatablockRaw());
		assertSamples(dataBlockDetails, sample(0x010203, 0x040506, -0x070809));
	}

	/** Every subset of the three channels lays out in green, IR, red order */
	@Test
	public void test005_everyChannelSubset() throws IOException {
		int[] channelBits = {GREEN, IR, RED};
		for(int subset=1;subset<8;subset++) {
			int enables = 0;
			for(int c=0;c<3;c++) {
				if((subset & (1<<c))!=0) {
					enables |= channelBits[c];
				}
			}
			Integer[][] samples = new Integer[4][];
			for(int s=0;s<samples.length;s++) {
				Integer[] values = new Integer[3];
				for(int c=0;c<3;c++) {
					values[c] = ((subset & (1<<c))!=0)? (0x10000*(c+1) + 0x101*s + subset):null;
				}
				samples[s] = values;
			}

			VerisenseDevice device = setupStoredDevice(FW_2_2_0, enables, 0);
			DataBlockDetails dataBlockDetails = parseStoredBlock(device, countedBlock(0x000200, samples));
			assertEquals("subset " + subset, 1 + samples.length * 3 * Integer.bitCount(subset), dataBlockDetails.getQtySensorDataBytesInDatablockRaw());
			assertSamples(dataBlockDetails, samples);
		}
	}

	/** There is no blue LED: blue's enable is ignored, and blue alone records nothing */
	@Test
	public void test006_blueIgnored() throws IOException {
		VerisenseDevice device = setupStoredDevice(FW_2_2_0, GREEN | BLUE, 0);
		assertEquals(3, device.getSensorMax86176().getBytesPerSampleInBlock());
		DataBlockDetails dataBlockDetails = parseStoredBlock(device, countedBlock(0x000100, sample(0x012345, null, null)));
		assertSamples(dataBlockDetails, sample(0x012345, null, null));

		// Blue alone, or nothing: there can be no hub PPG block from FW 2.02.000
		for(int enables:new int[] {BLUE, 0}) {
			VerisenseDevice blueOnly = setupStoredDevice(FW_2_2_0, enables, 0);
			assertParseRefused(blueOnly, countedBlock(0x000100, sample(0x012345, null, null)), "none of the green, IR and red");
		}
	}

	/** A count the block's rate cannot produce, or that runs off the buffer, is refused, not read */
	@Test
	public void test007_impossibleCountsRefused() throws IOException {
		Integer[][] samples32 = new Integer[32][];
		Integer[][] samples25 = new Integer[25][];
		for(int s=0;s<samples32.length;s++) {
			samples32[s] = sample(s, null, null);
		}
		for(int s=0;s<samples25.length;s++) {
			samples25[s] = sample(s, null, null);
		}

		// 25 Hz holds up to 32
		VerisenseDevice device25Hz = setupStoredDevice(FW_2_2_0, GREEN, 0);
		assertSamples(parseStoredBlock(device25Hz, countedBlock(0x000100, samples32)), samples32);
		byte[] block33 = countedBlock(0x000100, samples32);
		block33[4] = 33;
		assertParseRefused(device25Hz, block33, "more than the 32");

		// 200 Hz holds up to 24
		VerisenseDevice device200Hz = setupStoredDevice(FW_2_2_0, GREEN, 2);
		assertParseRefused(device200Hz, countedBlock(0x000100, samples25), "more than the 24");

		// A count larger than the bytes there are
		byte[] truncated = countedBlock(0x000100, sample(1, null, null), sample(2, null, null));
		truncated[4] = 3;
		assertParseRefused(device25Hz, truncated, "more than the buffer has left");
	}

	// ------------------------------------------------------------------------
	// Rate
	// ------------------------------------------------------------------------

	/** 25 Hz, or 200 Hz from FW 2.02.000 when PPG_SR >= 2 - not the MAX86916 table */
	@Test
	public void test008_rateFromPpgSr() throws IOException {
		double[] expectedHz = {25, 25, 200, 200, 200, 200, 200, 200};
		for(int ppgSr=0;ppgSr<8;ppgSr++) {
			VerisenseDevice stored = setupStoredDevice(FW_2_2_0, GREEN, ppgSr);
			assertEquals("stored, PPG_SR " + ppgSr, expectedHz[ppgSr], stored.getSamplingRateForSensor(SENSORS.MAX86176), 0.0);

			VerisenseDevice streaming = setupStreamingDevice(FW_2_2_0, GREEN, ppgSr);
			assertEquals("streaming, PPG_SR " + ppgSr, expectedHz[ppgSr], streaming.getSamplingRateForSensor(SENSORS.MAX86176), 0.0);
		}

		// Samples are timed back from the block's end tick at that rate
		VerisenseDevice device200Hz = setupStreamingDevice(FW_2_2_0, GREEN, 2);
		DataBlockDetails dataBlockDetails = parseStreamFrame(device200Hz, streamFrame(countedBlock(32768,
				sample(1, null, null), sample(2, null, null), sample(3, null, null))));
		assertEquals(200.0, dataBlockDetails.getSamplingRate(), 0.0);
		ObjectCluster[] ojcs = dataBlockDetails.getOjcArray();
		assertEquals(5.0, ojcs[1].getTimestampMilliSecs() - ojcs[0].getTimestampMilliSecs(), 1e-6);
		assertEquals(5.0, ojcs[2].getTimestampMilliSecs() - ojcs[1].getTimestampMilliSecs(), 1e-6);
		assertEquals(dataBlockDetails.getTimeDetailsUcClock().getEndTimeMs(), ojcs[2].getTimestampMilliSecs(), 1e-6);

		VerisenseDevice device25Hz = setupStreamingDevice(FW_2_2_0, GREEN, 1);
		dataBlockDetails = parseStreamFrame(device25Hz, streamFrame(countedBlock(32768,
				sample(1, null, null), sample(2, null, null))));
		assertEquals(25.0, dataBlockDetails.getSamplingRate(), 0.0);
		ojcs = dataBlockDetails.getOjcArray();
		assertEquals(40.0, ojcs[1].getTimestampMilliSecs() - ojcs[0].getTimestampMilliSecs(), 1e-6);
	}

	/** Earlier firmware ran the hub at 25 Hz whatever PPG_SR said */
	@Test
	public void test009_earlierFirmwareStays25Hz() {
		for(int ppgSr=0;ppgSr<8;ppgSr++) {
			assertEquals(25.0, setupStoredDevice(FW_2_1_5, GREEN, ppgSr).getSamplingRateForSensor(SENSORS.MAX86176), 0.0);
			assertEquals(25.0, setupStreamingDevice(FW_2_1_5, GREEN, ppgSr).getSamplingRateForSensor(SENSORS.MAX86176), 0.0);
		}
	}

	// ------------------------------------------------------------------------
	// Streams
	// ------------------------------------------------------------------------

	/** A FW 2.02.000 frame reads by its count: the CRC after it is not data */
	@Test
	public void test010_countedStreamFrame() throws IOException {
		VerisenseDevice device = setupStreamingDevice(FW_2_2_0, IR | RED, 0);
		DataBlockDetails dataBlockDetails = parseStreamFrame(device, streamFrame(countedBlock(0x000100,
				sample(null, 0x000102, 0x012345),
				sample(null, 0x000304, -0x000123))));
		assertSamples(dataBlockDetails,
				sample(null, 0x000102, 0x012345),
				sample(null, 0x000304, -0x000123));
		assertNull(device.getHubPpgColumnsWarning());
		assertFalse(device.hasWarnedHubPpgColumns());
	}

	/**
	 * Earlier firmware, in a stream: N from the frame's length, and all three
	 * channels, because the hub recorded all three whatever was enabled. The
	 * device's own enable bits are not touched.
	 */
	@Test
	public void test011_uncountedStreamFrame() throws IOException {
		VerisenseDevice device = setupStreamingDevice(FW_2_1_5, GREEN, 2);
		// Values as that firmware recorded them, decoded unsigned as before DEV-1619:
		// 0xB7FFFF is its overflow code, 0x16xxxx the IR-PD2 word with its FIFO tag
		DataBlockDetails dataBlockDetails = parseStreamFrame(device, streamFrame(uncountedBlock(0x000100,
				sample(0xB7FFFF, 0x000002, 0x16A5A5),
				sample(0x000004, 0xFFFFFF, 0x1A0006))));
		assertEquals(18, dataBlockDetails.getQtySensorDataBytesInDatablockRaw());
		assertEquals(25.0, dataBlockDetails.getSamplingRate(), 0.0);
		assertSamples(dataBlockDetails,
				sample(0xB7FFFF, 0x000002, 0x16A5A5),
				sample(0x000004, 0xFFFFFF, 0x1A0006));

		assertTrue(device.isSensorEnabled(Verisense.SENSOR_ID.MAX86XXX_PPG_RED));
		assertTrue(device.isSensorEnabled(Verisense.SENSOR_ID.MAX86XXX_PPG_IR));
		assertEquals(0, device.getEnabledSensors() & (Verisense.SensorBitmap.MAX86XXX_PPG_RED | Verisense.SensorBitmap.MAX86XXX_PPG_IR));

		// Blue alone also recorded all three before FW 2.02.000
		VerisenseDevice blueOnly = setupStreamingDevice(FW_2_1_5, BLUE, 0);
		assertSamples(parseStreamFrame(blueOnly, streamFrame(uncountedBlock(0x000100, sample(7, 8, 9)))), sample(7, 8, 9));

		// A frame that is not whole samples is refused
		byte[] frame = streamFrame(uncountedBlock(0x000100, sample(7, 8, 9)));
		byte[] oneByteShort = new byte[frame.length-1];
		System.arraycopy(frame, 0, oneByteShort, 0, oneByteShort.length);
		try {
			parseStreamFrame(device, oneByteShort);
			fail("expected the frame to be refused");
		} catch (IOException e) {
			assertTrue(e.getMessage(), e.getMessage().contains("not a whole number of 9-byte samples"));
		}
	}

	// ------------------------------------------------------------------------
	// Stored payloads
	// ------------------------------------------------------------------------

	/** Earlier firmware, in a stored payload: nothing says where the block ends, so it is refused */
	@Test
	public void test012_uncountedStoredBlockRefused() {
		VerisenseDevice device = setupStoredDevice(FW_2_1_5, GREEN | IR | RED, 0);
		assertParseRefused(device, uncountedBlock(0x000100, sample(1, 2, 3), sample(4, 5, 6)), "DEV-1193");
	}

	/**
	 * A whole stored payload: a hub PPG block that crosses midday is split in
	 * two, each half gets its own samples, and the next block is still read from
	 * the right place (the split halves must not lose the count byte).
	 */
	@Test
	public void test013_storedPayloadBlockSplitAtMidday() throws IOException {
		VerisenseDevice device = setupStoredDevice(FW_2_2_0, GREEN | RED, 0);

		// Block A: 32 samples at 25 Hz, ending 60.5 s after the uC clock's minute 0.
		// The real-world-clock offset is 719 minutes, so A runs from 11:59:59.26 to
		// 12:00:00.50 UTC and samples 0..18 fall before midday.
		Integer[][] samplesA = new Integer[32][];
		for(int s=0;s<samplesA.length;s++) {
			samplesA[s] = sample(0x010000 + s, null, -0x010000 - s);
		}
		long ticksA = 16384;	// 0.5 s into minute 1
		// Block B: 2 samples, the next two at 25 Hz
		Integer[][] samplesB = {sample(0x020001, null, -0x020001), sample(0x020002, null, -0x020002)};
		long ticksB = 16384 + 2*1311; // + ~80 ms

		ByteArrayOutputStream payload = new ByteArrayOutputStream();
		byte[] blockA = countedBlock(ticksA, samplesA);
		byte[] blockB = countedBlock(ticksB, samplesB);
		payload.write(blockA, 0, blockA.length);
		payload.write(blockB, 0, blockB.length);
		writeFooter(payload, 719, 0, 1, ticksB);

		PayloadContentsDetailsV8orAbove payloadContents = new PayloadContentsDetailsV8orAbove(device);
		assertTrue(payloadContents.parsePayloadContentsHeaderAndFooter(payload.toByteArray(), 0, 0));
		payloadContents.parsePayloadSensorData();

		List<DataBlockDetails> blocks = new ArrayList<DataBlockDetails>();
		for(DataSegmentDetails dataSegment:payloadContents.getMapOfDataSegmentsPerSensor().get(SENSORS.MAX86176)) {
			blocks.addAll(dataSegment.getListOfDataBlocks());
		}
		assertEquals(3, blocks.size());

		DataBlockDetails firstHalf = blocks.get(0);
		DataBlockDetails secondHalf = blocks.get(1);
		assertTrue(firstHalf.isFirstPartOfSplitDataBlock());
		assertTrue(secondHalf.isSecondPartOfSplitDataBlock());
		Integer[][] expectedFirst = new Integer[19][];
		Integer[][] expectedSecond = new Integer[13][];
		System.arraycopy(samplesA, 0, expectedFirst, 0, 19);
		System.arraycopy(samplesA, 19, expectedSecond, 0, 13);
		assertSamples(firstHalf, expectedFirst);
		assertSamples(secondHalf, expectedSecond);

		assertSamples(blocks.get(2), samplesB);
	}

	// ------------------------------------------------------------------------
	// Values (DEV-1619)
	// ------------------------------------------------------------------------

	/** From FW 2.02.000 each value is a signed 24-bit little-endian integer: the spec's three vectors */
	@Test
	public void test016_signedValuesFromFw2_2_0() throws IOException {
		byte[] block = {
				4, 0x00, 0x01, 0x00,		// sensor ID, end ticks
				1,							// count
				(byte) 0xFF, (byte) 0xFF, (byte) 0xFF,	// green: -1
				(byte) 0xFF, (byte) 0xFF, (byte) 0x07,	// IR: 524287, full scale
				(byte) 0x00, (byte) 0x00, (byte) 0xF8};	// red: -524288
		VerisenseDevice stored = setupStoredDevice(FW_2_2_0, GREEN | IR | RED, 0);
		assertSamples(parseStoredBlock(stored, block), sample(-1, 524287, -524288));

		VerisenseDevice streaming = setupStreamingDevice(FW_2_2_0, GREEN | IR | RED, 0);
		assertSamples(parseStreamFrame(streaming, streamFrame(block)), sample(-1, 524287, -524288));
	}

	/** Overflow from FW 2.02.000 reads full scale, 0x07FFFF, at either rate */
	@Test
	public void test017_overflowReadsFullScale() throws IOException {
		for(int ppgSr:new int[] {0, 2}) {
			VerisenseDevice device = setupStreamingDevice(FW_2_2_0, GREEN, ppgSr);
			DataBlockDetails dataBlockDetails = parseStreamFrame(device, streamFrame(countedBlock(0x000100,
					sample(0x07FFFF, null, null), sample(0x07FFFF, null, null), sample(0x000010, null, null))));
			assertSamples(dataBlockDetails,
					sample(524287, null, null), sample(524287, null, null), sample(16, null, null));
		}
	}

	/**
	 * Before FW 2.02.000 the values stay as they were (test011), but the columns
	 * are not what they say, so the device warns, once, when it first decodes
	 * one of those blocks.
	 */
	@Test
	public void test018_warnOnceBeforeFw2_2_0() throws IOException {
		VerisenseDevice device = setupStreamingDevice(FW_2_1_5, GREEN | IR | RED, 0);
		assertNotNull(device.getHubPpgColumnsWarning());
		assertTrue(device.getHubPpgColumnsWarning().contains("DEV-1619"));
		assertFalse("warns when a block is decoded, not before", device.hasWarnedHubPpgColumns());

		PrintStream originalOut = System.out;
		ByteArrayOutputStream captured = new ByteArrayOutputStream();
		System.setOut(new PrintStream(captured, true));
		try {
			parseStreamFrame(device, streamFrame(uncountedBlock(0x000100, sample(1, 2, 3))));
			parseStreamFrame(device, streamFrame(uncountedBlock(0x000200, sample(4, 5, 6))));
		} finally {
			System.setOut(originalOut);
		}
		assertTrue(device.hasWarnedHubPpgColumns());
		String output = captured.toString();
		int firstIndex = output.indexOf(SensorMAX86176.WARNING_COLUMNS_BEFORE_FW_2_02_000);
		assertTrue(output, firstIndex>=0);
		assertEquals("printed once per device", -1, output.indexOf(SensorMAX86176.WARNING_COLUMNS_BEFORE_FW_2_02_000, firstIndex+1));

		// A stored file of that firmware is refused (DEV-1193), so there is nothing to warn about
		VerisenseDevice stored = setupStoredDevice(FW_2_1_5, GREEN | IR | RED, 0);
		assertParseRefused(stored, uncountedBlock(0x000100, sample(1, 2, 3)), "DEV-1193");
		assertFalse(stored.hasWarnedHubPpgColumns());

		// From FW 2.02.000 the columns are true green, IR and red
		assertNull(setupStoredDevice(FW_2_2_0, GREEN, 0).getHubPpgColumnsWarning());
		// and a first-generation Pulse+ has no hub at all
		assertNull(setupStoredDevice(new int[] {1, 2, 88}, 8, GREEN, 0).getHubPpgColumnsWarning());
	}

	/** Footer for payload design v10+: RWC minutes/ticks, temperature, battery, uC minutes/ticks */
	private static void writeFooter(ByteArrayOutputStream baos, long rwcMinutes, long rwcTicks, long ucMinutes, long ucTicks) {
		writeU32Le(baos, rwcMinutes);
		writeU24Le(baos, (int) rwcTicks);
		baos.write(0); baos.write(0);	// temperature
		baos.write(0); baos.write(0);	// battery
		writeU32Le(baos, ucMinutes);
		writeU24Le(baos, (int) ucTicks);
	}

	private static void writeU32Le(ByteArrayOutputStream baos, long value) {
		for(int i=0;i<4;i++) {
			baos.write((int) ((value >> (8*i)) & 0xFF));
		}
	}

	// ------------------------------------------------------------------------
	// Configuration
	// ------------------------------------------------------------------------

	/** The CSV header names the hub's channels and rate rather than the MAX86916's settings */
	@Test
	public void test014_sensorConfigString() {
		VerisenseDevice device = setupStoredDevice(FW_2_2_0, GREEN | RED, 2);
		String configStr = device.generateSensorConfigStrSingleSensor(SENSORS.MAX86176, Double.NaN);
		assertTrue(configStr, configStr.contains("MAX86176"));
		assertTrue(configStr, configStr.contains("Configured = 200.0"));
		assertTrue(configStr, configStr.contains("Channels = Green, Red"));
		assertFalse(configStr, configStr.contains("Pulse Width"));
	}

	/** PPG_SR survives an operational config written back to a device, as it did with the MAX86916 class */
	@Test
	public void test015_ppgSrRoundTripsInOperationalConfig() {
		for(int ppgSr=0;ppgSr<8;ppgSr++) {
			VerisenseDevice device = setupStreamingDevice(FW_2_2_0, GREEN, ppgSr);
			byte[] opConfig = device.configBytesGenerate(false, COMMUNICATION_TYPE.BLUETOOTH);
			assertEquals("PPG_SR " + ppgSr, ppgSr, (opConfig[OP_CONFIG_BYTE_INDEX.PPG_MODE_CONFIG2] >> 2) & 0x07);
		}
	}

}
