package com.shimmerresearch.verisense;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;

import org.junit.Before;
import org.junit.Test;

import com.shimmerresearch.driver.Configuration;
import com.shimmerresearch.driver.Configuration.COMMUNICATION_TYPE;
import com.shimmerresearch.driver.ObjectCluster;
import com.shimmerresearch.driverUtilities.ChannelDetails;
import com.shimmerresearch.driverUtilities.ChannelDetails.CHANNEL_TYPE;
import com.shimmerresearch.driverUtilities.ExpansionBoardDetails;
import com.shimmerresearch.driverUtilities.SensorDetails;
import com.shimmerresearch.driverUtilities.ShimmerVerDetails.FW_ID;
import com.shimmerresearch.driverUtilities.ShimmerVerDetails.HW_ID;
import com.shimmerresearch.driverUtilities.ShimmerVerObject;
import com.shimmerresearch.sensors.AbstractSensor.SENSORS;
import com.shimmerresearch.verisense.communication.payloads.OperationalConfigPayload.OP_CONFIG_BIT_MASK;
import com.shimmerresearch.verisense.communication.payloads.OperationalConfigPayload.OP_CONFIG_BYTE_INDEX;
import com.shimmerresearch.verisense.payloaddesign.AsmBinaryFileConstants.PAYLOAD_CONFIG_BYTE_INDEX;
import com.shimmerresearch.verisense.payloaddesign.DataBlockDetails;
import com.shimmerresearch.verisense.payloaddesign.UtilCsvSplitting;
import com.shimmerresearch.verisense.sensors.SensorMAX86176;

/**
 * Both photodiodes of each Pulse+ hub PPG colour, DEV-1629 (verisense-firmware
 * docs/VERISENSE_OPERATIONAL_CONFIGURATION.md section 3.4 byte 4 bit 6,
 * docs/VERISENSE_SENSOR_DATA_STORAGE_FORMAT.md header row 29 and section 4.4,
 * docs/VERISENSE_SENSOR_HUB_ALGORITHMS.md section 4.3). The rule under test:
 * <ul>
 * <li><b>The bit:</b> operational config byte 4 (GEN_CFG_3) bit 6,
 * PPG_BOTH_PDS, from FW 2.02.000, on a second-generation Pulse+. Streams take
 * it from the op config; stored data from header byte 29 bit 6, a copy of op
 * byte 4. The block carries no flag. Earlier firmware ignores the bit.</li>
 * <li><b>Layout with it:</b> [count], then per sample, for every enabled
 * colour of green, IR and red in that order, two i24 LE: the colour's first
 * photodiode (green PD1, IR PD2, red PD2), then its second (green PD3, IR PD1,
 * red PD1).</li>
 * <li><b>Channels:</b> the first photodiode keeps PPG_Green, PPG_IR and
 * PPG_Red; the second is PPG_Green_PD3, PPG_IR_PD1 and PPG_Red_PD1, present
 * only with the bit.</li>
 * <li><b>Block caps:</b> 32, 24 or 16 samples at 25 Hz and 24, 16 or 8 at
 * 200 Hz, for one, two or three colours.</li>
 * </ul>
 * The test vectors V1..V6 are the ones every host API uses.
 */
public class API_00058_VerisensePulsePlusHubPpgBothPds {

	private static final int GREEN = 0x40;
	private static final int RED = 0x20;
	private static final int IR = 0x10;
	private static final int GREEN_RED_IR = GREEN | RED | IR; // 0x70

	private static final int[] FW_2_2_0 = {2, 2, 0};
	private static final int[] FW_2_1_5 = {2, 1, 5};

	/** GEN_CFG_3: LED mode 2 */
	private static final int LED_MODE_2 = 0x02;
	/** GEN_CFG_3: PPG_BOTH_PDS, LED mode 2 */
	private static final int BOTH_PDS_LED_MODE_2 = 0x42;
	/** GEN_CFG_3, the spec's header byte 29: PPG_BOTH_PDS and ALGO_HUB_EN */
	private static final int BOTH_PDS_AND_ALGO = 0x60;
	/** GEN_CFG_3: PPG_FW_CONTROL and PPG_BOTH_PDS, LED mode 2 */
	private static final int FW_CONTROL_AND_BOTH_PDS_LED_MODE_2 = 0xC2;

	private static final String PPG_GREEN = SensorMAX86176.ObjectClusterSensorName.PPG_GREEN;
	private static final String PPG_IR = SensorMAX86176.ObjectClusterSensorName.PPG_IR;
	private static final String PPG_RED = SensorMAX86176.ObjectClusterSensorName.PPG_RED;
	private static final String PPG_GREEN_PD3 = SensorMAX86176.ObjectClusterSensorName.PPG_GREEN_PD3;
	private static final String PPG_IR_PD1 = SensorMAX86176.ObjectClusterSensorName.PPG_IR_PD1;
	private static final String PPG_RED_PD1 = SensorMAX86176.ObjectClusterSensorName.PPG_RED_PD1;

	/** Every hub PPG channel, in the order a sample with all three colours and both photodiodes holds them */
	private static final String[] ALL_CHANNELS_IN_BLOCK_ORDER = {PPG_GREEN, PPG_GREEN_PD3, PPG_IR, PPG_IR_PD1, PPG_RED, PPG_RED_PD1};

	// The spec's vectors: the block data after the sensor ID and end ticks
	/** V1: FW 2.2.0, bit set, all three, count 1 (19 bytes) */
	private static final byte[] V1 = hex("01 | B0 2A 02 | A0 55 02 | 10 6E 06 | C8 F1 06 | 40 3A 06 | F0 D2 06");
	private static final Integer[] V1_VALUES = {142000, 152992, 421392, 455112, 408128, 447216};
	/** V2: FW 2.2.0, bit set, IR + red, count 2 (25 bytes) */
	private static final byte[] V2 = hex("02 | 10 6E 06 | FF FF 07 | 40 3A 06 | FF FF 07 | 11 6E 06 | FF FF 07 | 41 3A 06 | FF FF 07");
	/** V3: FW 2.2.0, bit set, green only, count 1 (7 bytes) */
	private static final byte[] V3 = hex("01 | D8 FF FF | 00 00 F8");
	/** V4: FW 2.2.0, bit clear, all three, count 1 (10 bytes) */
	private static final byte[] V4 = hex("01 | B0 2A 02 | 10 6E 06 | 40 3A 06");
	/** V6: FW 2.2.0, bit set, all three, count 2 but 19 bytes */
	private static final byte[] V6 = hex("02 | B0 2A 02 | A0 55 02 | 10 6E 06 | C8 F1 06 | 40 3A 06 | F0 D2 06");

	@Before
	public void clearSplittingState() {
		UtilCsvSplitting.clearMapOfSamplingRateLimitsPerSensor();
	}

	// ------------------------------------------------------------------------
	// Fixtures
	// ------------------------------------------------------------------------

	/** "01 | B0 2A 02" to bytes: hex pairs, with spaces and bars ignored */
	private static byte[] hex(String text) {
		String digits = text.replace("|", "").replace(" ", "");
		byte[] bytes = new byte[digits.length() / 2];
		for(int i=0;i<bytes.length;i++) {
			bytes[i] = (byte) Integer.parseInt(digits.substring(i*2, i*2 + 2), 16);
		}
		return bytes;
	}

	/**
	 * A device as a stored payload's 32-byte header leaves it.
	 *
	 * @param hwMinor 9 or 10 for the hub PPG, 8 for the first-generation Pulse+
	 * @param channelEnables header byte 17
	 * @param ppgSr PPG_SR, written into bits 4..2 of header byte 21
	 * @param genCfg3 header byte 29
	 */
	private static VerisenseDevice setupStoredDevice(int[] fw, int hwMinor, int channelEnables, int ppgSr, int genCfg3) {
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
		configBytes[PAYLOAD_CONFIG_BYTE_INDEX.GEN_CFG_3] = (byte) genCfg3; // header byte 29
		device.configBytesParse(configBytes, COMMUNICATION_TYPE.SD);
		return device;
	}

	private static VerisenseDevice setupStoredDevice(int[] fw, int channelEnables, int ppgSr, int genCfg3) {
		return setupStoredDevice(fw, 9, channelEnables, ppgSr, genCfg3);
	}

	/**
	 * A device as a live connection leaves it: production config (version,
	 * SR68-9), then the operational config.
	 *
	 * @param channelEnables GEN_CFG_1 (op byte 2)
	 * @param ppgSr PPG_SR, written into bits 4..2 of op byte 60
	 * @param genCfg3 op byte 4
	 */
	private static VerisenseDevice setupStreamingDevice(int[] fw, int channelEnables, int ppgSr, int genCfg3) {
		VerisenseDevice device = new VerisenseDevice(COMMUNICATION_TYPE.BLUETOOTH);
		device.setShimmerVersionObject(new ShimmerVerObject(HW_ID.VERISENSE_PULSE_PLUS, FW_ID.UNKNOWN, fw[0], fw[1], fw[2]));
		device.setHardwareVersion(HW_ID.VERISENSE_PULSE_PLUS);
		device.setExpansionBoardDetails(new ExpansionBoardDetails(HW_ID.VERISENSE_PULSE_PLUS, 9, -1));
		device.sensorAndConfigMapsCreate();

		byte[] opConfig = new byte[128];
		opConfig[OP_CONFIG_BYTE_INDEX.GEN_CFG_1] = (byte) channelEnables;
		opConfig[OP_CONFIG_BYTE_INDEX.GEN_CFG_3] = (byte) genCfg3;
		opConfig[OP_CONFIG_BYTE_INDEX.PPG_MODE_CONFIG2] = (byte) ((ppgSr & 0x07) << 2);
		device.configBytesParse(opConfig, COMMUNICATION_TYPE.BLUETOOTH);
		return device;
	}

	/** A stored block: [4][end ticks][data] */
	private static byte[] block(long endTicks, byte[] data) {
		ByteArrayOutputStream baos = new ByteArrayOutputStream();
		baos.write(4); // sensor ID: PPG
		baos.write((int) (endTicks & 0xFF));
		baos.write((int) ((endTicks >> 8) & 0xFF));
		baos.write((int) ((endTicks >> 16) & 0xFF));
		baos.write(data, 0, data.length);
		return baos.toByteArray();
	}

	/** A stream frame: a block and a 2-byte CRC (never checked by the parser) */
	private static byte[] streamFrame(long endTicks, byte[] data) {
		byte[] block = block(endTicks, data);
		byte[] frame = new byte[block.length + VerisenseDevice.STREAM_FRAME_CRC_BYTES];
		System.arraycopy(block, 0, frame, 0, block.length);
		frame[frame.length-2] = (byte) 0xA5;
		frame[frame.length-1] = (byte) 0x5A;
		return frame;
	}

	/** A FW 2.02.000 block with both photodiodes: [count], then the same 6 bytes a colour per sample */
	private static byte[] countedBothPdsData(int sampleCount, int colours) {
		ByteArrayOutputStream baos = new ByteArrayOutputStream();
		baos.write(sampleCount);
		for(int s=0;s<sampleCount;s++) {
			for(int c=0;c<colours*2;c++) {
				baos.write(s + 1);
				baos.write(0);
				baos.write(0);
			}
		}
		return baos.toByteArray();
	}

	private static DataBlockDetails parseStoredBlock(VerisenseDevice device, byte[] data) throws IOException {
		byte[] block = block(0x000100, data);
		DataBlockDetails dataBlockDetails = device.parseDataBlockMetaData(block, 0, 0, 0, 0);
		device.parseDataBlockData(dataBlockDetails, block, 4, COMMUNICATION_TYPE.SD);
		return dataBlockDetails;
	}

	/** As VerisenseDevice's eventNewPacket handles a streamed frame */
	private static DataBlockDetails parseStreamFrame(VerisenseDevice device, byte[] data) throws IOException {
		byte[] frame = streamFrame(0x000100, data);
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

	/**
	 * Values in {@link #ALL_CHANNELS_IN_BLOCK_ORDER}: green PD1, green PD3, IR
	 * PD2, IR PD1, red PD2, red PD1 (null for a channel that must be absent)
	 */
	private static Integer[] values(Integer greenFirst, Integer greenSecond, Integer irFirst, Integer irSecond, Integer redFirst, Integer redSecond) {
		return new Integer[] {greenFirst, greenSecond, irFirst, irSecond, redFirst, redSecond};
	}

	/** Every channel a sample gives a value is in the OJC, raw and calibrated equal; the rest are absent */
	private static void assertSample(ObjectCluster ojc, Integer[] expected) {
		for(int i=0;i<ALL_CHANNELS_IN_BLOCK_ORDER.length;i++) {
			String name = ALL_CHANNELS_IN_BLOCK_ORDER[i];
			if(expected[i]==null) {
				assertTrue(name + " should be absent", Double.isNaN(uncal(ojc, name)));
			} else {
				assertEquals(name + " raw", expected[i].doubleValue(), uncal(ojc, name), 0.0);
				assertEquals(name + " calibrated", expected[i].doubleValue(), cal(ojc, name), 0.0);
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

	/** Decoded alike from a stored payload and from a stream frame */
	private static void assertStoredAndStreamed(VerisenseDevice stored, VerisenseDevice streaming, byte[] data, Integer[]... expected) throws IOException {
		assertSamples(parseStoredBlock(stored, data), expected);
		assertSamples(parseStreamFrame(streaming, data), expected);
	}

	private static void assertRefused(VerisenseDevice device, byte[] data, boolean isStream, String expectedInMessage) {
		try {
			if(isStream) {
				parseStreamFrame(device, data);
			} else {
				parseStoredBlock(device, data);
			}
			fail("expected the block to be refused");
		} catch (IOException e) {
			assertTrue(e.getMessage(), e.getMessage().contains(expectedInMessage));
		}
	}

	/** Each colour's channel names, in its sensor details' order */
	private static List<String> channelNames(VerisenseDevice device, int sensorId) {
		SensorDetails sensorDetails = device.getSensorMax86176().getSensorDetails(sensorId);
		List<String> names = new ArrayList<String>();
		for(ChannelDetails channelDetails:sensorDetails.getListOfChannels()) {
			names.add(channelDetails.mObjectClusterName);
		}
		return names;
	}

	private static void assertChannels(VerisenseDevice device, boolean bothPds) {
		String[][] expected = bothPds?
				new String[][] {{PPG_GREEN, PPG_GREEN_PD3}, {PPG_IR, PPG_IR_PD1}, {PPG_RED, PPG_RED_PD1}}
				: new String[][] {{PPG_GREEN}, {PPG_IR}, {PPG_RED}};
		int[] sensorIds = {
				Configuration.Verisense.SENSOR_ID.MAX86916_PPG_GREEN,
				Configuration.Verisense.SENSOR_ID.MAX86XXX_PPG_IR,
				Configuration.Verisense.SENSOR_ID.MAX86XXX_PPG_RED};
		for(int i=0;i<sensorIds.length;i++) {
			assertArrayEquals("both photodiodes " + bothPds, expected[i], channelNames(device, sensorIds[i]).toArray(new String[0]));
		}
	}

	// ------------------------------------------------------------------------
	// The spec's vectors
	// ------------------------------------------------------------------------

	/** V1: all three colours, count 1: green PD1, green PD3, IR PD2, IR PD1, red PD2, red PD1 */
	@Test
	public void test001_v1_allThree() throws IOException {
		assertEquals(19, V1.length);
		VerisenseDevice stored = setupStoredDevice(FW_2_2_0, GREEN_RED_IR, 0, BOTH_PDS_LED_MODE_2);
		VerisenseDevice streaming = setupStreamingDevice(FW_2_2_0, GREEN_RED_IR, 0, BOTH_PDS_LED_MODE_2);
		for(VerisenseDevice device:new VerisenseDevice[] {stored, streaming}) {
			assertTrue(device.isPpgBothPdsActive());
			assertEquals(18, device.getSensorMax86176().getBytesPerSampleInBlock());
			assertChannels(device, true);
		}
		assertStoredAndStreamed(stored, streaming, V1, V1_VALUES);
	}

	/** V2: IR + red, count 2, the second photodiodes at full scale (524287) */
	@Test
	public void test002_v2_irAndRedFullScale() throws IOException {
		assertEquals(25, V2.length);
		VerisenseDevice stored = setupStoredDevice(FW_2_2_0, IR | RED, 0, BOTH_PDS_LED_MODE_2);
		VerisenseDevice streaming = setupStreamingDevice(FW_2_2_0, IR | RED, 0, BOTH_PDS_LED_MODE_2);
		assertEquals(12, streaming.getSensorMax86176().getBytesPerSampleInBlock());
		assertStoredAndStreamed(stored, streaming, V2,
				values(null, null, 421392, 524287, 408128, 524287),
				values(null, null, 421393, 524287, 408129, 524287));
	}

	/** V3: green only, count 1, signed: -40 and -524288 */
	@Test
	public void test003_v3_greenOnlySigned() throws IOException {
		assertEquals(7, V3.length);
		VerisenseDevice stored = setupStoredDevice(FW_2_2_0, GREEN, 0, BOTH_PDS_LED_MODE_2);
		VerisenseDevice streaming = setupStreamingDevice(FW_2_2_0, GREEN, 0, BOTH_PDS_LED_MODE_2);
		assertEquals(6, streaming.getSensorMax86176().getBytesPerSampleInBlock());
		assertStoredAndStreamed(stored, streaming, V3, values(-40, -524288, null, null, null, null));
	}

	/** V4: bit clear, all three, count 1: the DEV-1619 decode, and no second-photodiode channels */
	@Test
	public void test004_v4_bitClearUnchanged() throws IOException {
		assertEquals(10, V4.length);
		VerisenseDevice stored = setupStoredDevice(FW_2_2_0, GREEN_RED_IR, 0, LED_MODE_2);
		VerisenseDevice streaming = setupStreamingDevice(FW_2_2_0, GREEN_RED_IR, 0, LED_MODE_2);
		for(VerisenseDevice device:new VerisenseDevice[] {stored, streaming}) {
			assertFalse(device.isPpgBothPds());
			assertFalse(device.isPpgBothPdsActive());
			assertEquals(9, device.getSensorMax86176().getBytesPerSampleInBlock());
			assertChannels(device, false);
		}
		assertStoredAndStreamed(stored, streaming, V4, values(142000, null, 421392, null, 408128, null));
	}

	/**
	 * V5: FW 2.1.5 with the bit set decodes as before 2.2.0 (no count, 9-byte
	 * samples of all three, unsigned, the DEV-1619 warning): bit 6 is ignored.
	 */
	@Test
	public void test005_v5_earlierFirmwareIgnoresTheBit() throws IOException {
		VerisenseDevice device = setupStreamingDevice(FW_2_1_5, GREEN_RED_IR, 0, BOTH_PDS_LED_MODE_2);
		assertTrue("the bit is still set as configured", device.isPpgBothPds());
		assertFalse(device.isPpgBothPdsActive());
		assertEquals(9, device.getSensorMax86176().getBytesPerSampleInBlock());
		assertChannels(device, false);

		// V1's six values as two 9-byte samples: no count, all three columns, u24
		byte[] uncounted = hex("B0 2A 02 | A0 55 02 | 10 6E 06 | C8 F1 06 | 40 3A 06 | F0 D2 06");
		PrintStream originalOut = System.out;
		ByteArrayOutputStream captured = new ByteArrayOutputStream();
		System.setOut(new PrintStream(captured, true));
		DataBlockDetails dataBlockDetails;
		try {
			dataBlockDetails = parseStreamFrame(device, uncounted);
		} finally {
			System.setOut(originalOut);
		}
		assertSamples(dataBlockDetails,
				values(142000, null, 152992, null, 421392, null),
				values(455112, null, 408128, null, 447216, null));
		assertTrue(device.hasWarnedHubPpgColumns());
		assertTrue(captured.toString().contains(SensorMAX86176.WARNING_COLUMNS_BEFORE_FW_2_02_000));

		// The same from a stored header: copied into byte 29, not acted on
		VerisenseDevice stored = setupStoredDevice(FW_2_1_5, GREEN_RED_IR, 0, BOTH_PDS_LED_MODE_2);
		assertTrue(stored.isPpgBothPds());
		assertFalse(stored.isPpgBothPdsActive());
		assertChannels(stored, false);
	}

	/** V6: count 2 with only one sample's 18 bytes there: refused, stored or streamed, as any count past the data is */
	@Test
	public void test006_v6_countLengthMismatchRefused() {
		assertEquals(19, V6.length);
		assertRefused(setupStoredDevice(FW_2_2_0, GREEN_RED_IR, 0, BOTH_PDS_LED_MODE_2), V6, false, "more than the buffer has left");
		assertRefused(setupStreamingDevice(FW_2_2_0, GREEN_RED_IR, 0, BOTH_PDS_LED_MODE_2), V6, true, "more than the buffer has left");
	}

	// ------------------------------------------------------------------------
	// Where the bit comes from
	// ------------------------------------------------------------------------

	/** Op config byte 4 = 0x40: PPG_BOTH_PDS 1, and it is written back as read */
	@Test
	public void test007_opConfigByte4Parsed() {
		VerisenseDevice device = setupStreamingDevice(FW_2_2_0, GREEN, 0, 0x40);
		assertTrue(device.isPpgBothPds());
		assertTrue(device.isPpgBothPdsActive());
		assertFalse(device.isPpgFwControl());
		assertFalse(device.isAlgoHubEnabled());
		assertEquals(0x40, device.getGenCfg3());
		assertEquals(0x40, OP_CONFIG_BIT_MASK.PPG_BOTH_PDS);

		for(boolean generateForWriting:new boolean[] {false, true}) {
			byte[] opConfig = device.configBytesGenerate(generateForWriting, COMMUNICATION_TYPE.BLUETOOTH);
			assertEquals("for writing " + generateForWriting, 0x40, opConfig[OP_CONFIG_BYTE_INDEX.GEN_CFG_3] & 0xFF);
		}
	}

	/** Setting or clearing the field changes bit 6 only, for every value of the other seven bits */
	@Test
	public void test008_settingTheFieldPreservesTheOtherBits() {
		for(int byte4=0;byte4<0x100;byte4++) {
			int otherBits = byte4 & ~OP_CONFIG_BIT_MASK.PPG_BOTH_PDS;
			VerisenseDevice device = setupStreamingDevice(FW_2_2_0, GREEN, 0, byte4);

			device.setPpgBothPds(true);
			assertTrue(device.isPpgBothPds());
			byte[] opConfig = device.configBytesGenerate(true, COMMUNICATION_TYPE.BLUETOOTH);
			assertEquals("set on " + Integer.toHexString(byte4), otherBits | 0x40, opConfig[OP_CONFIG_BYTE_INDEX.GEN_CFG_3] & 0xFF);

			device.setPpgBothPds(false);
			assertFalse(device.isPpgBothPds());
			opConfig = device.configBytesGenerate(true, COMMUNICATION_TYPE.BLUETOOTH);
			assertEquals("cleared on " + Integer.toHexString(byte4), otherBits, opConfig[OP_CONFIG_BYTE_INDEX.GEN_CFG_3] & 0xFF);
		}
	}

	/** A generated config parses back to the same byte 4, so the bit survives a write and read */
	@Test
	public void test009_opConfigRoundTrip() {
		VerisenseDevice device = setupStreamingDevice(FW_2_2_0, GREEN | IR, 0, 0xA2);
		device.setPpgBothPds(true);
		byte[] opConfig = device.configBytesGenerate(true, COMMUNICATION_TYPE.BLUETOOTH);

		VerisenseDevice readBack = setupStreamingDevice(FW_2_2_0, 0, 0, 0);
		assertFalse(readBack.isPpgBothPdsActive());
		readBack.configBytesParse(opConfig, COMMUNICATION_TYPE.BLUETOOTH);
		assertEquals(0xE2, readBack.getGenCfg3());
		assertTrue(readBack.isPpgBothPdsActive());
		assertTrue(readBack.isAlgoHubEnabled());
		assertChannels(readBack, true);
	}

	/** Header byte 29 = 0x60 with FW 2.2.0: both photodiodes, algorithm hub on */
	@Test
	public void test010_headerByte29() throws IOException {
		VerisenseDevice device = setupStoredDevice(FW_2_2_0, GREEN_RED_IR, 0, BOTH_PDS_AND_ALGO);
		assertTrue(device.isPpgBothPds());
		assertTrue(device.isPpgBothPdsActive());
		assertTrue(device.isAlgoHubEnabled());
		assertFalse(device.isPpgFwControlActive());
		assertSamples(parseStoredBlock(device, V1), V1_VALUES);
	}

	/** Setting the field on a device changes its channels at once, and back */
	@Test
	public void test011_channelsFollowTheField() throws IOException {
		VerisenseDevice device = setupStreamingDevice(FW_2_2_0, GREEN_RED_IR, 0, LED_MODE_2);
		assertChannels(device, false);
		int channelsBefore = device.getNumberOfEnabledChannels(COMMUNICATION_TYPE.BLUETOOTH);

		device.setPpgBothPds(true);
		assertChannels(device, true);
		assertEquals(channelsBefore + 3, device.getNumberOfEnabledChannels(COMMUNICATION_TYPE.BLUETOOTH));
		assertEquals(18, device.getExpectedDataPacketSize(SENSORS.MAX86176));
		assertSamples(parseStreamFrame(device, V1), V1_VALUES);

		device.setPpgBothPds(false);
		assertChannels(device, false);
		assertEquals(channelsBefore, device.getNumberOfEnabledChannels(COMMUNICATION_TYPE.BLUETOOTH));
		assertSamples(parseStreamFrame(device, V4), values(142000, null, 421392, null, 408128, null));

		// A later config read sets them again
		device.configBytesParse(device.configBytesGenerate(true, COMMUNICATION_TYPE.BLUETOOTH), COMMUNICATION_TYPE.BLUETOOTH);
		assertChannels(device, false);
		byte[] opConfig = device.configBytesGenerate(true, COMMUNICATION_TYPE.BLUETOOTH);
		opConfig[OP_CONFIG_BYTE_INDEX.GEN_CFG_3] = (byte) BOTH_PDS_LED_MODE_2;
		device.configBytesParse(opConfig, COMMUNICATION_TYPE.BLUETOOTH);
		assertChannels(device, true);
	}

	/** Only the second-generation Pulse+ has the hub PPG: the first generation is untouched by bit 6 */
	@Test
	public void test012_firstGenerationPulsePlusUntouched() {
		VerisenseDevice gen1 = setupStoredDevice(FW_2_2_0, 8, GREEN_RED_IR, 0, BOTH_PDS_LED_MODE_2);
		assertTrue(gen1.isPpgBothPds());
		assertFalse(gen1.isPpgBothPdsActive());
		assertEquals(null, gen1.getSensorMax86176());
	}

	/** It applies under the firmware-controlled PPG too (DEV-1624), at that mode's 25 Hz */
	@Test
	public void test013_withFirmwareControlledPpg() throws IOException {
		VerisenseDevice stored = setupStoredDevice(FW_2_2_0, GREEN_RED_IR, 2, FW_CONTROL_AND_BOTH_PDS_LED_MODE_2);
		VerisenseDevice streaming = setupStreamingDevice(FW_2_2_0, GREEN_RED_IR, 2, FW_CONTROL_AND_BOTH_PDS_LED_MODE_2);
		for(VerisenseDevice device:new VerisenseDevice[] {stored, streaming}) {
			assertTrue(device.isPpgFwControlActive());
			assertTrue(device.isPpgBothPdsActive());
			assertEquals(25.0, device.getSamplingRateForSensor(SENSORS.MAX86176), 0.0);
			assertEquals(16, device.getSensorMax86176().getMaxSamplesPerBlock());
		}
		assertStoredAndStreamed(stored, streaming, V1, V1_VALUES);
	}

	// ------------------------------------------------------------------------
	// Block caps
	// ------------------------------------------------------------------------

	/** The spec's table: 32/24/16 at 25 Hz and 24/16/8 at 200 Hz with the bit; 32 and 24 without it */
	@Test
	public void test014_maxSamplesPerBlock() {
		int[] channelSets = {GREEN, IR | RED, GREEN_RED_IR};
		int[] expected25HzBoth = {32, 24, 16};
		int[] expected200HzBoth = {24, 16, 8};
		for(int i=0;i<channelSets.length;i++) {
			assertEquals("25 Hz, both, " + (i+1) + " colours", expected25HzBoth[i],
					setupStreamingDevice(FW_2_2_0, channelSets[i], 0, BOTH_PDS_LED_MODE_2).getSensorMax86176().getMaxSamplesPerBlock());
			assertEquals("200 Hz, both, " + (i+1) + " colours", expected200HzBoth[i],
					setupStreamingDevice(FW_2_2_0, channelSets[i], 2, BOTH_PDS_LED_MODE_2).getSensorMax86176().getMaxSamplesPerBlock());
			assertEquals("25 Hz, bit clear, " + (i+1) + " colours", 32,
					setupStreamingDevice(FW_2_2_0, channelSets[i], 0, LED_MODE_2).getSensorMax86176().getMaxSamplesPerBlock());
			assertEquals("200 Hz, bit clear, " + (i+1) + " colours", 24,
					setupStreamingDevice(FW_2_2_0, channelSets[i], 2, LED_MODE_2).getSensorMax86176().getMaxSamplesPerBlock());
		}
		assertEquals(289, SensorMAX86176.MAX_BLOCK_BYTES);
		assertEquals(217, SensorMAX86176.MAX_BLOCK_BYTES_200_HZ);
	}

	/** A full block is read; one sample more than the cap is refused, not read */
	@Test
	public void test015_blocksPastTheCapRefused() throws IOException {
		VerisenseDevice device25Hz = setupStreamingDevice(FW_2_2_0, GREEN_RED_IR, 0, BOTH_PDS_LED_MODE_2);
		assertEquals(16, parseStreamFrame(device25Hz, countedBothPdsData(16, 3)).getSampleCount());
		assertRefused(device25Hz, countedBothPdsData(17, 3), true, "more than the 16");

		VerisenseDevice device200Hz = setupStreamingDevice(FW_2_2_0, GREEN_RED_IR, 2, BOTH_PDS_LED_MODE_2);
		DataBlockDetails dataBlockDetails = parseStreamFrame(device200Hz, countedBothPdsData(8, 3));
		assertEquals(8, dataBlockDetails.getSampleCount());
		assertEquals(200.0, dataBlockDetails.getSamplingRate(), 0.0);
		assertRefused(device200Hz, countedBothPdsData(9, 3), true, "more than the 8");

		VerisenseDevice twoColours200Hz = setupStreamingDevice(FW_2_2_0, IR | RED, 2, BOTH_PDS_LED_MODE_2);
		assertEquals(16, parseStreamFrame(twoColours200Hz, countedBothPdsData(16, 2)).getSampleCount());
		assertRefused(twoColours200Hz, countedBothPdsData(17, 2), true, "more than the 16");
	}

	// ------------------------------------------------------------------------
	// Configuration string
	// ------------------------------------------------------------------------

	/** The CSV header says both photodiodes were recorded, and says nothing new without the bit */
	@Test
	public void test016_sensorConfigString() {
		String both = setupStoredDevice(FW_2_2_0, GREEN | RED, 0, BOTH_PDS_LED_MODE_2).generateSensorConfigStrSingleSensor(SENSORS.MAX86176, Double.NaN);
		assertTrue(both, both.contains("Channels = Green, Red; Photodiodes = Both;"));

		String one = setupStoredDevice(FW_2_2_0, GREEN | RED, 0, LED_MODE_2).generateSensorConfigStrSingleSensor(SENSORS.MAX86176, Double.NaN);
		assertTrue(one, one.contains("Channels = Green, Red;"));
		assertFalse(one, one.contains("Photodiodes"));
	}
}
