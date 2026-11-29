package com.shimmerresearch.driver;

import static org.junit.Assert.*;

import org.junit.Test;

import com.shimmerresearch.driver.Configuration.COMMUNICATION_TYPE;
import com.shimmerresearch.driver.calibration.CalibDetails.CALIB_READ_SOURCE;
import com.shimmerresearch.driver.shimmer2r3.ConfigByteLayoutShimmer3;
import com.shimmerresearch.driverUtilities.ExpansionBoardDetails;
import com.shimmerresearch.driverUtilities.ShimmerVerDetails.FW_ID;
import com.shimmerresearch.driverUtilities.ShimmerVerDetails.HW_ID;
import com.shimmerresearch.driverUtilities.ShimmerVerDetails.HW_ID_SR_CODES;
import com.shimmerresearch.driverUtilities.ShimmerVerObject;
import com.shimmerresearch.sensors.kionix.SensorKionixAccel;
import com.shimmerresearch.sensors.kionix.SensorKionixKXRB52042;
import com.shimmerresearch.sensors.kionix.SensorKionixKXTC92050;

/**
 * DEV-1525 (the rule was agreed on DEV-1521; the web SDK's side is DEV-1528, C#'s
 * DEV-1526). LogAndStream before DEV-4 (Feb 2025) wrote offset 2253 and
 * sensitivity 92, the KXTC9-2050's 3.3 V figures, into a new-IMU Shimmer3's own
 * low-noise accel calibration record. Every Shimmer3 runs the part at 3.0 V, so
 * that record reads about 17 % high. The driver keeps using it, unchanged, and
 * says so once per connection or SD file.
 * <p>
 * No hardware.
 */
public class API_00053_StaleKxtc9CalibrationTest {

	private static final ShimmerVerObject S3 = new ShimmerVerObject(HW_ID.SHIMMER_3, FW_ID.LOGANDSTREAM, 1, 1, 9);
	private static final ShimmerVerObject S3R = new ShimmerVerObject(HW_ID.SHIMMER_3R, FW_ID.LOGANDSTREAM, 1, 1, 25);
	/** SR48-3-0 and later carry the new IMU, so the KXTC9-2050 */
	private static final ExpansionBoardDetails NEW_IMU_BOARD = new ExpansionBoardDetails(HW_ID_SR_CODES.EXP_BRD_GSR_UNIFIED, 5, 0);
	/** SR48-2-0: the old IMU, the KXRB5-2042 */
	private static final ExpansionBoardDetails OLD_IMU_BOARD = new ExpansionBoardDetails(HW_ID_SR_CODES.EXP_BRD_GSR_UNIFIED, 2, 0);

	private static final double[][] KIONIX_ALIGNMENT = {{0,-1,0},{-1,0,0},{0,0,-1}};
	private static final double[][] STALE_SENSITIVITY = {{92,0,0},{0,92,0},{0,0,92}};
	private static final double[][] STALE_OFFSET = {{2253},{2253},{2253}};

	/** Big-endian int16 offsets and sensitivities, then the alignment as int8 x100 */
	private static final byte[] STALE_RECORD = hex("08CD08CD08CD005C005C005C009C009C000000009C");
	private static final byte[] TODAY_2047_RECORD = hex("07FF07FF07FF005300530053009C009C000000009C");
	/** A real unit's LN accel calibration */
	private static final byte[] REAL_RECORD = hex("083C081F0825005300530054019C009C0100FEFF9C");
	private static final byte[] BLANK_00_RECORD = new byte[21];
	private static final byte[] BLANK_FF_RECORD = hex("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFF");

	/** The smallest concrete ShimmerObject: calibration, no connection. Counts the warnings. */
	private static class TestShimmer extends ShimmerObject {
		private static final long serialVersionUID = 1L;
		int warnings = 0;
		boolean connected = false;

		TestShimmer(ShimmerVerObject svo, ExpansionBoardDetails ebd) {
			setExpansionBoardDetails(ebd);
			setShimmerVersionObjectAndCreateSensorMap(svo);
		}

		@Override
		protected void onLnAccelCalibrationStaleDefault() {
			warnings++;
		}

		@Override
		public boolean isConnected() {
			return connected;
		}

		void newConnection() {
			resetLnAccelCalibrationStaleDefaultWarning();
		}

		@Override
		public void createConfigBytesLayout() {
			mConfigByteLayout = new ConfigByteLayoutShimmer3(getFirmwareIdentifier(), getFirmwareVersionMajor(), getFirmwareVersionMinor(), getFirmwareVersionInternal(), mShimmerVerObject.mHardwareVersion);
		}

		@Override
		protected void checkBattery() {
		}

		@Override
		public ShimmerDevice deepClone() {
			return null;
		}

		@Override
		protected void interpretDataPacketFormat(Object object, COMMUNICATION_TYPE commType) {
		}

		@Override
		protected void dataHandler(ObjectCluster ojc) {
		}

		@Override
		protected void processMsgFromCallback(ShimmerMsg shimmerMSG) {
		}
	}

	// ------------------------------------------------------------------ the rule

	@Test
	public void theStaleRecordMatches() {
		assertEquals(2253, SensorKionixAccel.STALE_KXTC9_DEFAULT_OFFSET);
		assertEquals(92, SensorKionixAccel.STALE_KXTC9_DEFAULT_SENSITIVITY);
		assertTrue(SensorKionixAccel.isStaleKxtc9DefaultCalibration(STALE_OFFSET, STALE_SENSITIVITY, KIONIX_ALIGNMENT));
		assertTrue(SensorKionixAccel.isStaleKxtc9DefaultRecord(STALE_RECORD));
	}

	@Test
	public void todaysDefaultAndRealCalibrationsDoNotMatch() {
		assertFalse(SensorKionixAccel.isStaleKxtc9DefaultRecord(TODAY_2047_RECORD));
		assertFalse(SensorKionixAccel.isStaleKxtc9DefaultRecord(REAL_RECORD));
		assertFalse(SensorKionixAccel.isStaleKxtc9DefaultCalibration(
				SensorKionixKXRB52042.OffsetVectorLowNoiseAccelShimmer3, SensorKionixKXRB52042.SensitivityMatrixLowNoiseAccel2gShimmer3, KIONIX_ALIGNMENT));
		// One axis off is enough
		assertFalse(SensorKionixAccel.isStaleKxtc9DefaultCalibration(new double[][] {{2253},{2253},{2254}}, STALE_SENSITIVITY, KIONIX_ALIGNMENT));
		assertFalse(SensorKionixAccel.isStaleKxtc9DefaultCalibration(STALE_OFFSET, new double[][] {{92,0,0},{0,92,0},{0,0,91}}, KIONIX_ALIGNMENT));
	}

	@Test
	public void theDefaultAlignmentIsNeededToo() {
		assertFalse(SensorKionixAccel.isStaleKxtc9DefaultCalibration(STALE_OFFSET, STALE_SENSITIVITY, new double[][] {{1,0,0},{0,1,0},{0,0,1}}));
	}

	@Test
	public void blankShortAndMissingRecordsDoNotMatch() {
		assertFalse(SensorKionixAccel.isStaleKxtc9DefaultRecord(BLANK_00_RECORD));
		assertFalse(SensorKionixAccel.isStaleKxtc9DefaultRecord(BLANK_FF_RECORD));
		assertFalse(SensorKionixAccel.isStaleKxtc9DefaultRecord(new byte[20]));
		assertFalse(SensorKionixAccel.isStaleKxtc9DefaultRecord(null));
		assertFalse(SensorKionixAccel.isStaleKxtc9DefaultCalibration(null, STALE_SENSITIVITY, KIONIX_ALIGNMENT));
	}

	@Test
	public void theWarningIsInTheAgreedWords() {
		assertEquals("This sensor's low-noise accelerometer still has the pre-2025 default calibration "
				+ "(offset 2253, sensitivity 92), which reads about 17 % high on a Shimmer3. Raw data "
				+ "is unaffected. Recalibrate the low-noise accelerometer in Consensys to correct it.",
				SensorKionixAccel.STALE_LN_ACCEL_DEFAULT_WARNING);
	}

	// ------------------------------------------------- records read from a unit

	@Test
	public void aStaleRecordWarnsOnceAndStaysInForce() {
		TestShimmer shimmer = new TestShimmer(S3, NEW_IMU_BOARD);
		shimmer.parseCalibParamFromPacketAccelAnalog(STALE_RECORD, CALIB_READ_SOURCE.LEGACY_BT_COMMAND);

		assertEquals("one warning", 1, shimmer.warnings);
		assertTrue("flagged", shimmer.isLnAccelCalibrationStaleDefault());
		assertArrayEquals("offset in force unchanged", STALE_OFFSET, shimmer.getOffsetVectorMatrixAccel());
		assertArrayEquals("sensitivity in force unchanged", STALE_SENSITIVITY, shimmer.getSensitivityMatrixAccel());
		assertArrayEquals("alignment in force unchanged", KIONIX_ALIGNMENT, shimmer.getAlignmentMatrixAccel());

		// Read again on the same connection: no second warning
		shimmer.parseCalibParamFromPacketAccelAnalog(STALE_RECORD, CALIB_READ_SOURCE.LEGACY_BT_COMMAND);
		assertEquals("still one warning", 1, shimmer.warnings);

		// A new connection may warn again
		shimmer.newConnection();
		shimmer.parseCalibParamFromPacketAccelAnalog(STALE_RECORD, CALIB_READ_SOURCE.LEGACY_BT_COMMAND);
		assertEquals("a warning for the new connection", 2, shimmer.warnings);
	}

	@Test
	public void anSdHeaderWithTheStaleRecordWarns() {
		// Shimmer-Advance-API's ShimmerSDLog reads the header's LN accel block through this call
		TestShimmer shimmer = new TestShimmer(S3, NEW_IMU_BOARD);
		shimmer.parseCalibParamFromPacketAccelAnalog(STALE_RECORD, CALIB_READ_SOURCE.SD_HEADER);
		assertEquals(1, shimmer.warnings);
		assertTrue(shimmer.isLnAccelCalibrationStaleDefault());
	}

	@Test
	public void noWarningForTodaysDefaultARealCalibrationOrABlankRecord() {
		for (byte[] record : new byte[][] {TODAY_2047_RECORD, REAL_RECORD, BLANK_00_RECORD, BLANK_FF_RECORD}) {
			for (CALIB_READ_SOURCE source : new CALIB_READ_SOURCE[] {CALIB_READ_SOURCE.LEGACY_BT_COMMAND, CALIB_READ_SOURCE.SD_HEADER}) {
				TestShimmer shimmer = new TestShimmer(S3, NEW_IMU_BOARD);
				shimmer.parseCalibParamFromPacketAccelAnalog(record, source);
				assertEquals("no warning for " + toHex(record) + " from " + source, 0, shimmer.warnings);
				assertFalse("not flagged for " + toHex(record) + " from " + source, shimmer.isLnAccelCalibrationStaleDefault());
			}
		}
	}

	/**
	 * Until DEV-1521 (#357) the driver's own KXTC9-2050 default is 2253/92. Calibration
	 * reset to it puts those values in force, but they are the driver's, not a record
	 * read from the unit, so the bytes adopted from the unit decide.
	 */
	@Test
	public void aResetToTheDriversDefaultIsNotFlagged() {
		TestShimmer shimmer = new TestShimmer(S3, NEW_IMU_BOARD);
		shimmer.parseCalibParamFromPacketAccelAnalog(BLANK_FF_RECORD, CALIB_READ_SOURCE.LEGACY_BT_COMMAND);
		shimmer.getCurrentCalibDetailsAccelLn().resetToDefaultParameters();
		assertTrue(shimmer.getCurrentCalibDetailsAccelLn().isCurrentValuesSet());
		assertFalse(shimmer.isLnAccelCalibrationStaleDefault());
		assertFalse(shimmer.warnIfLnAccelCalibrationStaleDefault());
	}

	/**
	 * A blank record leaves the driver's own default in force, which is not the
	 * unit's record.
	 */
	@Test
	public void theDriversOwnDefaultIsNotFlagged() {
		TestShimmer shimmer = new TestShimmer(S3, NEW_IMU_BOARD);
		shimmer.parseCalibParamFromPacketAccelAnalog(BLANK_FF_RECORD, CALIB_READ_SOURCE.LEGACY_BT_COMMAND);
		assertFalse(shimmer.isLnAccelCalibrationStaleDefault());
		assertEquals(0, shimmer.warnings);
		assertEquals(SensorKionixKXTC92050.OffsetVectorLowNoiseAccelShimmer3[0][0], shimmer.getOffsetVectorMatrixAccel()[0][0], 0.0);
	}

	/** Values alone: an old-IMU board carrying the record is flagged too */
	@Test
	public void anOldImuBoardWithTheRecordIsFlagged() {
		TestShimmer shimmer = new TestShimmer(S3, OLD_IMU_BOARD);
		shimmer.parseCalibParamFromPacketAccelAnalog(STALE_RECORD, CALIB_READ_SOURCE.LEGACY_BT_COMMAND);
		assertTrue(shimmer.isLnAccelCalibrationStaleDefault());
		assertEquals(1, shimmer.warnings);
	}

	@Test
	public void aRecalibratedUnitIsNoLongerFlagged() {
		TestShimmer shimmer = new TestShimmer(S3, NEW_IMU_BOARD);
		shimmer.parseCalibParamFromPacketAccelAnalog(STALE_RECORD, CALIB_READ_SOURCE.LEGACY_BT_COMMAND);
		assertTrue(shimmer.isLnAccelCalibrationStaleDefault());
		shimmer.parseCalibParamFromPacketAccelAnalog(REAL_RECORD, CALIB_READ_SOURCE.LEGACY_BT_COMMAND);
		assertFalse(shimmer.isLnAccelCalibrationStaleDefault());
	}

	@Test
	public void aShimmer3RIsNeverFlagged() {
		TestShimmer shimmer = new TestShimmer(S3R, NEW_IMU_BOARD);
		shimmer.parseCalibParamFromPacketAccelAnalog(STALE_RECORD, CALIB_READ_SOURCE.LEGACY_BT_COMMAND);
		assertFalse(shimmer.isLnAccelCalibrationStaleDefault());
		assertEquals(0, shimmer.warnings);
	}

	/** The Bluetooth calibration dump (sensor ID 2, range 0) adopts the record through the same calibration details */
	@Test
	public void aCalibrationDumpWithTheStaleRecordIsFlagged() {
		TestShimmer source = new TestShimmer(S3, NEW_IMU_BOARD);
		source.parseCalibParamFromPacketAccelAnalog(STALE_RECORD, CALIB_READ_SOURCE.USER_MODIFIED);
		byte[] dump = source.calibByteDumpGenerate();

		TestShimmer shimmer = new TestShimmer(S3, NEW_IMU_BOARD);
		shimmer.calibByteDumpParse(dump, CALIB_READ_SOURCE.RADIO_DUMP);
		assertTrue(shimmer.isLnAccelCalibrationStaleDefault());
		// ShimmerBluetooth warns once the dump is parsed
		assertTrue(shimmer.warnIfLnAccelCalibrationStaleDefault());
		assertFalse(shimmer.warnIfLnAccelCalibrationStaleDefault());
		assertEquals(1, shimmer.warnings);
	}

	/** InfoMem read from a connected unit warns; bytes parsed offline (a clone, a saved configuration) only set the flag */
	@Test
	public void infoMemWarnsOnlyFromAConnectedUnit() {
		TestShimmer offline = new TestShimmer(S3, NEW_IMU_BOARD);
		offline.configBytesParse(infoMemWithLnAccelRecord(offline, STALE_RECORD), COMMUNICATION_TYPE.BLUETOOTH);
		assertTrue(offline.isLnAccelCalibrationStaleDefault());
		assertEquals(0, offline.warnings);

		TestShimmer connected = new TestShimmer(S3, NEW_IMU_BOARD);
		connected.connected = true;
		connected.configBytesParse(infoMemWithLnAccelRecord(connected, STALE_RECORD), COMMUNICATION_TYPE.BLUETOOTH);
		assertTrue(connected.isLnAccelCalibrationStaleDefault());
		assertEquals(1, connected.warnings);
	}

	// ------------------------------------------------------------------ helpers

	/** The unit's own configuration bytes with the given LN accel calibration block in place */
	private static byte[] infoMemWithLnAccelRecord(TestShimmer shimmer, byte[] record) {
		byte[] infoMem = shimmer.configBytesGenerate(true);
		ConfigByteLayoutShimmer3 layout = (ConfigByteLayoutShimmer3) shimmer.getConfigByteLayout();
		System.arraycopy(record, 0, infoMem, layout.idxAnalogAccelCalibration, record.length);
		return infoMem;
	}

	private static byte[] hex(String s) {
		byte[] b = new byte[s.length() / 2];
		for (int i = 0; i < b.length; i++) {
			b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
		}
		return b;
	}

	private static String toHex(byte[] b) {
		StringBuilder sb = new StringBuilder();
		for (byte x : b) {
			sb.append(String.format("%02X", x));
		}
		return sb.toString();
	}
}
