package com.shimmerresearch.verisense;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

import org.junit.Before;
import org.junit.Test;

import com.shimmerresearch.driver.Configuration.COMMUNICATION_TYPE;
import com.shimmerresearch.driver.ObjectCluster;
import com.shimmerresearch.driverUtilities.ExpansionBoardDetails;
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
import com.shimmerresearch.verisense.sensors.SensorMAX86916.PROX_DETECTION_MODE;

/**
 * The Pulse+ firmware-controlled PPG, DEV-1624 (verisense-firmware
 * docs/VERISENSE_OPERATIONAL_CONFIGURATION.md section 3.4,
 * docs/VERISENSE_SENSOR_DATA_STORAGE_FORMAT.md header bytes 21..27 and 29,
 * docs/VERISENSE_SENSOR_HUB_ALGORITHMS.md section 4.4). The rule under test:
 * <ul>
 * <li><b>Selector:</b> operational config byte 4 (GEN_CFG_3) bit 7,
 * PPG_FW_CONTROL. A stored payload's header byte 29 is a copy of byte 4.</li>
 * <li><b>Active</b> on a second-generation Pulse+ with FW 2.02.000 or later,
 * bit 7 set, bit 5 (ALGO_HUB_EN) clear and at least one of green, IR and red
 * enabled (op byte 2 / header byte 17: green 0x40, red 0x20, IR 0x10).
 * Earlier firmware copies a set bit 7 into byte 29 without acting on it.</li>
 * <li><b>Rate:</b> always 25 Hz while active, whatever PPG_SR says.</li>
 * <li><b>Header bytes 23..27</b>, only while active: green, IR and red drive
 * codes, 0, then the ranges (green bits 1..0, IR 3..2, red 5..4). Current =
 * code x 0.125 mA x (range + 1).</li>
 * </ul>
 * The test vectors V1..V6 are the ones every host API uses.
 */
public class API_00057_VerisensePulsePlusFwPpgControl {

	private static final int GREEN = 0x40;
	private static final int RED = 0x20;
	private static final int IR = 0x10;
	private static final int GREEN_RED_IR = GREEN | RED | IR; // 0x70

	private static final int[] FW_2_2_0 = {2, 2, 0};
	private static final int[] FW_2_1_5 = {2, 1, 5};

	/** GEN_CFG_3: PPG_FW_CONTROL, LED mode 2 */
	private static final int FW_CONTROL_LED_MODE_2 = 0x82;
	/** GEN_CFG_3: PPG_FW_CONTROL and ALGO_HUB_EN, LED mode 2 */
	private static final int FW_CONTROL_AND_ALGO_LED_MODE_2 = 0xA2;

	private static final int[] DRIVE_NONE = {0x00, 0x00, 0x00, 0x00, 0x00};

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
	 * @param channelEnables header byte 17
	 * @param ppgSr PPG_SR, written into bits 4..2 of header byte 21
	 * @param genCfg3 header byte 29
	 * @param drive header bytes 23..27
	 */
	private static VerisenseDevice setupStoredDevice(int[] fw, int hwMinor, int channelEnables, int ppgSr, int genCfg3, int[] drive) {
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
		configBytes[PAYLOAD_CONFIG_BYTE_INDEX.PAYLOAD_CONFIG8] = (byte) drive[0]; // header byte 23
		configBytes[PAYLOAD_CONFIG_BYTE_INDEX.PAYLOAD_CONFIG9] = (byte) drive[1]; // header byte 24
		configBytes[PAYLOAD_CONFIG_BYTE_INDEX.PAYLOAD_CONFIG10] = (byte) drive[2]; // header byte 25
		configBytes[PAYLOAD_CONFIG_BYTE_INDEX.PAYLOAD_CONFIG11] = (byte) drive[3]; // header byte 26
		configBytes[PAYLOAD_CONFIG_BYTE_INDEX.PAYLOAD_CONFIG12] = (byte) drive[4]; // header byte 27
		configBytes[PAYLOAD_CONFIG_BYTE_INDEX.GEN_CFG_3] = (byte) genCfg3; // header byte 29
		device.configBytesParse(configBytes, COMMUNICATION_TYPE.SD);
		return device;
	}

	/** "Pulse+ fw 2.2.0" of the vectors: SR68-9, header byte 17 = 0x70 */
	private static VerisenseDevice setupStoredDevice(int[] fw, int genCfg3, int[] drive) {
		return setupStoredDevice(fw, 9, GREEN_RED_IR, 0, genCfg3, drive);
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

	private static void assertActive(VerisenseDevice device, double greenMa, double irMa, double redMa) {
		assertTrue(device.isPpgFwControlActive());
		SensorMAX86176 sensor = device.getSensorMax86176();
		assertNotNull(sensor);
		assertTrue(sensor.isPpgFwControlActive());
		assertTrue(sensor.isLedDriveRecorded());
		assertEquals("green mA", greenMa, sensor.getLedDriveMilliampsGreen(), 0.0);
		assertEquals("IR mA", irMa, sensor.getLedDriveMilliampsIr(), 0.0);
		assertEquals("red mA", redMa, sensor.getLedDriveMilliampsRed(), 0.0);
	}

	private static void assertNotActive(VerisenseDevice device) {
		assertFalse(device.isPpgFwControlActive());
		SensorMAX86176 sensor = device.getSensorMax86176();
		if(sensor!=null) {
			assertFalse(sensor.isPpgFwControlActive());
			assertFalse("drive not decoded", sensor.isLedDriveRecorded());
			assertTrue(Double.isNaN(sensor.getLedDriveMilliampsGreen()));
			assertTrue(Double.isNaN(sensor.getLedDriveMilliampsIr()));
			assertTrue(Double.isNaN(sensor.getLedDriveMilliampsRed()));
		}
	}

	private static byte[] countedStreamFrame(long endTicks, int sampleCount) {
		ByteArrayOutputStream baos = new ByteArrayOutputStream();
		baos.write(4); // sensor ID: PPG
		baos.write((int) (endTicks & 0xFF));
		baos.write((int) ((endTicks >> 8) & 0xFF));
		baos.write((int) ((endTicks >> 16) & 0xFF));
		baos.write(sampleCount);
		for(int s=0;s<sampleCount;s++) {
			// green only, signed 24-bit little-endian
			baos.write(s + 1);
			baos.write(0);
			baos.write(0);
		}
		baos.write(0xA5); // CRC, not checked by the parser
		baos.write(0x5A);
		return baos.toByteArray();
	}

	private static DataBlockDetails parseStreamFrame(VerisenseDevice device, byte[] frame) throws IOException {
		DataBlockDetails dataBlockDetails = device.parseDataBlockMetaData(frame, 0L);
		device.parseDataBlockData(dataBlockDetails, frame, 4, COMMUNICATION_TYPE.BLUETOOTH);
		return dataBlockDetails;
	}

	// ------------------------------------------------------------------------
	// The spec's vectors, from a stored payload header
	// ------------------------------------------------------------------------

	/** V1: 0x82, 50 50 50 00 00: active, 10.0 mA each */
	@Test
	public void test001_v1_tenMilliampsEach() {
		VerisenseDevice device = setupStoredDevice(FW_2_2_0, FW_CONTROL_LED_MODE_2, new int[] {0x50, 0x50, 0x50, 0x00, 0x00});
		assertActive(device, 10.0, 10.0, 10.0);
		assertTrue(device.isPpgFwControl());
		assertFalse(device.isAlgoHubEnabled());
	}

	/** V2: 0x82, A0 00 A0 00 11: active, green 40.0, IR 0.0, red 40.0 mA */
	@Test
	public void test002_v2_rangeOneOnGreenAndRed() {
		VerisenseDevice device = setupStoredDevice(FW_2_2_0, FW_CONTROL_LED_MODE_2, new int[] {0xA0, 0x00, 0xA0, 0x00, 0x11});
		assertActive(device, 40.0, 0.0, 40.0);
	}

	/** V3: 0x82, FF FF FF 00 3F: active, 127.5 mA each */
	@Test
	public void test003_v3_fullScale() {
		VerisenseDevice device = setupStoredDevice(FW_2_2_0, FW_CONTROL_LED_MODE_2, new int[] {0xFF, 0xFF, 0xFF, 0x00, 0x3F});
		assertActive(device, 127.5, 127.5, 127.5);
	}

	/** V4: 0xA2 (ALGO_HUB_EN set), 00 00 00 00 00: not active, the algorithm wins */
	@Test
	public void test004_v4_algorithmWins() {
		VerisenseDevice device = setupStoredDevice(FW_2_2_0, FW_CONTROL_AND_ALGO_LED_MODE_2, DRIVE_NONE);
		assertTrue("the bit is still set as configured", device.isPpgFwControl());
		assertTrue(device.isAlgoHubEnabled());
		assertNotActive(device);
	}

	/** V5: FW 2.1.5, 0x82, 50 50 50 00 00: not active, older firmware; drive not decoded */
	@Test
	public void test005_v5_olderFirmware() {
		VerisenseDevice device = setupStoredDevice(FW_2_1_5, FW_CONTROL_LED_MODE_2, new int[] {0x50, 0x50, 0x50, 0x00, 0x00});
		assertTrue("earlier firmware copies the bit into byte 29", device.isPpgFwControl());
		assertNotActive(device);
	}

	/** V6: 0x82 with header byte 17 = 0x00: not active, no PPG channel */
	@Test
	public void test006_v6_noPpgChannel() {
		VerisenseDevice device = setupStoredDevice(FW_2_2_0, 9, 0x00, 0, FW_CONTROL_LED_MODE_2, new int[] {0x50, 0x50, 0x50, 0x00, 0x00});
		assertNotActive(device);
	}

	/** Any one of green, IR and red is enough; blue (0x04) alone is not one of them */
	@Test
	public void test007_anyOneChannelIsEnough() {
		for(int channel:new int[] {GREEN, IR, RED}) {
			VerisenseDevice device = setupStoredDevice(FW_2_2_0, 9, channel, 0, FW_CONTROL_LED_MODE_2, new int[] {0x50, 0x50, 0x50, 0x00, 0x00});
			assertActive(device, 10.0, 10.0, 10.0);
		}
		assertNotActive(setupStoredDevice(FW_2_2_0, 9, 0x04, 0, FW_CONTROL_LED_MODE_2, new int[] {0x50, 0x50, 0x50, 0x00, 0x00}));
	}

	/** Without the bit the header bytes are not decoded, and a first-generation Pulse+ has no such mode */
	@Test
	public void test008_bitClearAndFirstGenerationHardware() {
		VerisenseDevice bitClear = setupStoredDevice(FW_2_2_0, 0x02, DRIVE_NONE);
		assertFalse(bitClear.isPpgFwControl());
		assertNotActive(bitClear);

		// SR68 rev 8 keeps the MAX86916: its header bytes 23..27 are LED amplitudes
		VerisenseDevice gen1 = setupStoredDevice(FW_2_2_0, 8, GREEN_RED_IR, 0, FW_CONTROL_LED_MODE_2, new int[] {0x50, 0x50, 0x50, 0x00, 0x00});
		assertNull(gen1.getSensorMax86176());
		assertFalse(gen1.isPpgFwControlActive());
	}

	/** Current = code x 0.125 mA x (range + 1), every range */
	@Test
	public void test009_ledDriveFormula() {
		assertEquals(0.125, SensorMAX86176.calculateLedDriveMilliamps(1, 0), 0.0);
		assertEquals(31.875, SensorMAX86176.calculateLedDriveMilliamps(255, 0), 0.0);
		assertEquals(63.75, SensorMAX86176.calculateLedDriveMilliamps(255, 1), 0.0);
		assertEquals(95.625, SensorMAX86176.calculateLedDriveMilliamps(255, 2), 0.0);
		assertEquals(127.5, SensorMAX86176.calculateLedDriveMilliamps(255, 3), 0.0);

		// Each LED reads its own two range bits: green 1..0, IR 3..2, red 5..4
		VerisenseDevice device = setupStoredDevice(FW_2_2_0, FW_CONTROL_LED_MODE_2, new int[] {0x08, 0x08, 0x08, 0x00, (2 << 4) | (1 << 2) | 0});
		assertActive(device, 1.0, 2.0, 3.0);
	}

	// ------------------------------------------------------------------------
	// Rate: 25 Hz whatever PPG_SR says
	// ------------------------------------------------------------------------

	/** Active: 25 Hz for every PPG_SR, stored or streaming. Not active: PPG_SR decides, as DEV-1593 has it */
	@Test
	public void test010_rateIs25HzWhileActive() {
		for(int ppgSr=0;ppgSr<8;ppgSr++) {
			VerisenseDevice stored = setupStoredDevice(FW_2_2_0, 9, GREEN, ppgSr, FW_CONTROL_LED_MODE_2, DRIVE_NONE);
			assertTrue(stored.isPpgFwControlActive());
			assertEquals("stored, PPG_SR " + ppgSr, 25.0, stored.getSamplingRateForSensor(SENSORS.MAX86176), 0.0);

			VerisenseDevice streaming = setupStreamingDevice(FW_2_2_0, GREEN, ppgSr, FW_CONTROL_LED_MODE_2);
			assertTrue(streaming.isPpgFwControlActive());
			assertEquals("streaming, PPG_SR " + ppgSr, 25.0, streaming.getSamplingRateForSensor(SENSORS.MAX86176), 0.0);
		}

		// The algorithm wins, so PPG_SR is read again
		assertEquals(200.0, setupStoredDevice(FW_2_2_0, 9, GREEN, 2, FW_CONTROL_AND_ALGO_LED_MODE_2, DRIVE_NONE).getSamplingRateForSensor(SENSORS.MAX86176), 0.0);
		assertEquals(200.0, setupStreamingDevice(FW_2_2_0, GREEN, 2, FW_CONTROL_AND_ALGO_LED_MODE_2).getSamplingRateForSensor(SENSORS.MAX86176), 0.0);
		// and without the bit
		assertEquals(200.0, setupStreamingDevice(FW_2_2_0, GREEN, 2, 0x02).getSamplingRateForSensor(SENSORS.MAX86176), 0.0);
	}

	/**
	 * A streamed block is timed at 25 Hz with PPG_SR asking for 200 Hz, and may
	 * hold the 32 samples a 25 Hz block can, which a 200 Hz one cannot.
	 */
	@Test
	public void test011_streamedBlockTimedAt25Hz() throws IOException {
		VerisenseDevice device = setupStreamingDevice(FW_2_2_0, GREEN, 2, FW_CONTROL_LED_MODE_2);
		DataBlockDetails dataBlockDetails = parseStreamFrame(device, countedStreamFrame(32768, 3));
		assertEquals(25.0, dataBlockDetails.getSamplingRate(), 0.0);
		ObjectCluster[] ojcs = dataBlockDetails.getOjcArray();
		assertEquals(3, ojcs.length);
		assertEquals(40.0, ojcs[1].getTimestampMilliSecs() - ojcs[0].getTimestampMilliSecs(), 1e-6);
		assertEquals(40.0, ojcs[2].getTimestampMilliSecs() - ojcs[1].getTimestampMilliSecs(), 1e-6);

		assertEquals(32, parseStreamFrame(device, countedStreamFrame(65536, 32)).getSampleCount());

		// At 200 Hz the same 32-sample block is refused
		VerisenseDevice device200Hz = setupStreamingDevice(FW_2_2_0, GREEN, 2, 0x02);
		try {
			parseStreamFrame(device200Hz, countedStreamFrame(65536, 32));
			fail("expected a 32-sample block to be refused at 200 Hz");
		} catch (IOException e) {
			assertTrue(e.getMessage(), e.getMessage().contains("more than the 24"));
		}
	}

	// ------------------------------------------------------------------------
	// Streaming: the op config and the firmware version decide
	// ------------------------------------------------------------------------

	/** A stream has no header, so the mode comes from the op config and the firmware version, and there is no drive */
	@Test
	public void test012_streamingActiveFromOpConfig() {
		VerisenseDevice device = setupStreamingDevice(FW_2_2_0, GREEN_RED_IR, 0, FW_CONTROL_LED_MODE_2);
		assertTrue(device.isPpgFwControlActive());
		assertFalse("a stream records no LED drive", device.getSensorMax86176().isLedDriveRecorded());
		assertTrue(Double.isNaN(device.getSensorMax86176().getLedDriveMilliampsGreen()));

		assertFalse(setupStreamingDevice(FW_2_1_5, GREEN_RED_IR, 0, FW_CONTROL_LED_MODE_2).isPpgFwControlActive());
		assertFalse(setupStreamingDevice(FW_2_2_0, GREEN_RED_IR, 0, FW_CONTROL_AND_ALGO_LED_MODE_2).isPpgFwControlActive());
		assertFalse(setupStreamingDevice(FW_2_2_0, 0x00, 0, FW_CONTROL_LED_MODE_2).isPpgFwControlActive());
		assertFalse(setupStreamingDevice(FW_2_2_0, GREEN_RED_IR, 0, 0x02).isPpgFwControlActive());
	}

	// ------------------------------------------------------------------------
	// Operational config
	// ------------------------------------------------------------------------

	/** Byte 4 = 0x82: PPG_FW_CONTROL 1, ALGO_HUB_EN 0, LED mode 2, and it is written back as read */
	@Test
	public void test013_opConfigByte4Parsed() {
		VerisenseDevice device = setupStreamingDevice(FW_2_2_0, GREEN, 0, FW_CONTROL_LED_MODE_2);
		assertTrue(device.isPpgFwControl());
		assertFalse(device.isAlgoHubEnabled());
		assertEquals("LED mode", 2, device.getGenCfg3() & 0x03);
		assertEquals(FW_CONTROL_LED_MODE_2, device.getGenCfg3());

		for(boolean generateForWriting:new boolean[] {false, true}) {
			byte[] opConfig = device.configBytesGenerate(generateForWriting, COMMUNICATION_TYPE.BLUETOOTH);
			assertEquals("for writing " + generateForWriting, FW_CONTROL_LED_MODE_2, opConfig[OP_CONFIG_BYTE_INDEX.GEN_CFG_3] & 0xFF);
		}
	}

	/** Setting or clearing the field changes bit 7 only, for every value of the other seven bits */
	@Test
	public void test014_settingTheFieldPreservesTheOtherBits() {
		for(int otherBits=0;otherBits<0x80;otherBits++) {
			for(boolean bitWasSet:new boolean[] {false, true}) {
				int byte4 = otherBits | (bitWasSet? OP_CONFIG_BIT_MASK.PPG_FW_CONTROL:0);
				VerisenseDevice device = setupStreamingDevice(FW_2_2_0, GREEN, 0, byte4);

				device.setPpgFwControl(true);
				assertTrue(device.isPpgFwControl());
				byte[] opConfig = device.configBytesGenerate(true, COMMUNICATION_TYPE.BLUETOOTH);
				assertEquals("set on " + Integer.toHexString(byte4), otherBits | 0x80, opConfig[OP_CONFIG_BYTE_INDEX.GEN_CFG_3] & 0xFF);

				device.setPpgFwControl(false);
				assertFalse(device.isPpgFwControl());
				opConfig = device.configBytesGenerate(true, COMMUNICATION_TYPE.BLUETOOTH);
				assertEquals("cleared on " + Integer.toHexString(byte4), otherBits, opConfig[OP_CONFIG_BYTE_INDEX.GEN_CFG_3] & 0xFF);
			}
		}
	}

	/** A generated config parses back to the same byte 4, so the mode survives a write and read */
	@Test
	public void test015_opConfigRoundTrip() {
		VerisenseDevice device = setupStreamingDevice(FW_2_2_0, GREEN | IR, 0, 0x02);
		assertFalse(device.isPpgFwControlActive());
		device.setPpgFwControl(true);
		assertTrue(device.isPpgFwControlActive());
		assertEquals(25.0, device.getSamplingRateForSensor(SENSORS.MAX86176), 0.0);

		byte[] opConfig = device.configBytesGenerate(true, COMMUNICATION_TYPE.BLUETOOTH);
		VerisenseDevice readBack = setupStreamingDevice(FW_2_2_0, 0, 0, 0);
		readBack.configBytesParse(opConfig, COMMUNICATION_TYPE.BLUETOOTH);
		assertEquals(FW_CONTROL_LED_MODE_2, readBack.getGenCfg3());
		assertTrue(readBack.isPpgFwControlActive());
	}

	/**
	 * Byte 71 (PROX_AGC_MODE) under the mode: bits 1..0 are the mode, and the
	 * firmware ignores the upper bits. 3 means the same as 2 under
	 * PPG_FW_CONTROL and is written back as 2.
	 */
	@Test
	public void test016_proxAgcModeRoundTrip() {
		int[][] readAndWritten = {{0, 0}, {1, 1}, {2, 2}, {3, 2}};
		for(int[] pair:readAndWritten) {
			VerisenseDevice device = new VerisenseDevice(COMMUNICATION_TYPE.BLUETOOTH);
			device.setShimmerVersionObject(new ShimmerVerObject(HW_ID.VERISENSE_PULSE_PLUS, FW_ID.UNKNOWN, 2, 2, 0));
			device.setHardwareVersion(HW_ID.VERISENSE_PULSE_PLUS);
			device.setExpansionBoardDetails(new ExpansionBoardDetails(HW_ID.VERISENSE_PULSE_PLUS, 9, -1));
			device.sensorAndConfigMapsCreate();
			byte[] opConfig = device.configBytesGenerate(true, COMMUNICATION_TYPE.BLUETOOTH);
			opConfig[OP_CONFIG_BYTE_INDEX.GEN_CFG_1] = (byte) GREEN;
			opConfig[OP_CONFIG_BYTE_INDEX.GEN_CFG_3] = (byte) FW_CONTROL_LED_MODE_2;
			opConfig[OP_CONFIG_BYTE_INDEX.PROX_AGC_MODE] = (byte) pair[0];
			device.configBytesParse(opConfig, COMMUNICATION_TYPE.BLUETOOTH);
			assertTrue(device.isPpgFwControlActive());

			byte[] written = device.configBytesGenerate(true, COMMUNICATION_TYPE.BLUETOOTH);
			assertEquals("byte 71 read as " + pair[0], pair[1], written[OP_CONFIG_BYTE_INDEX.PROX_AGC_MODE] & 0xFF);
		}
	}

	/** A config generated for writing carries the console presets in bytes 61..66 and 71 */
	@Test
	public void test017_generatedConfigCarriesThePresets() {
		VerisenseDevice device = setupStreamingDevice(FW_2_2_0, GREEN, 0, FW_CONTROL_LED_MODE_2);
		device.getSensorMax86176().setProximityDetectionMode(PROX_DETECTION_MODE.AUTO_GAIN_ON_PROX_DETECTION_ON_DRIVER);
		byte[] opConfig = device.configBytesGenerate(true, COMMUNICATION_TYPE.BLUETOOTH);
		assertEquals(40, opConfig[OP_CONFIG_BYTE_INDEX.PPG_MA_DEFAULT] & 0xFF);
		assertEquals(204, opConfig[OP_CONFIG_BYTE_INDEX.PPG_MA_MAX_RED_IR] & 0xFF);
		assertEquals(204, opConfig[OP_CONFIG_BYTE_INDEX.PPG_MA_MAX_GREEN_BLUE] & 0xFF);
		assertEquals(30, opConfig[OP_CONFIG_BYTE_INDEX.PPG_AGC_TARGET_PERCENT_OF_RANGE] & 0xFF);
		assertEquals(10, opConfig[OP_CONFIG_BYTE_INDEX.PPG_MA_LED_PILOT] & 0xFF);
		assertEquals(1, opConfig[OP_CONFIG_BYTE_INDEX.PROX_AGC_MODE] & 0x03);
	}
}
