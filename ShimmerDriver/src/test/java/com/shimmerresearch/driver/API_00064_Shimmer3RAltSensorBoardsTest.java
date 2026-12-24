package com.shimmerresearch.driver;

import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.TreeSet;

import org.junit.Test;

import com.shimmerresearch.driver.Configuration.COMMUNICATION_TYPE;
import com.shimmerresearch.driver.Configuration.Shimmer3;
import com.shimmerresearch.driver.calibration.CalibDetails.CALIB_READ_SOURCE;
import com.shimmerresearch.driver.shimmer2r3.ConfigByteLayoutShimmer3;
import com.shimmerresearch.driverUtilities.ExpansionBoardDetails;
import com.shimmerresearch.driverUtilities.ShimmerVerDetails.FW_ID;
import com.shimmerresearch.driverUtilities.ShimmerVerDetails.HW_ID;
import com.shimmerresearch.driverUtilities.ShimmerVerDetails.HW_ID_SR_CODES;
import com.shimmerresearch.driverUtilities.ShimmerVerObject;

/**
 * DEV-1874: which Shimmer3R boards carry the high-g accelerometer (ADXL371) and
 * the alternative magnetometer (LIS3MDL). SR48-7-2 was missing from the driver's
 * lists. The driver rebuilds the configuration from an empty array, so on a board
 * it doesn't list, it wrote zeros over both sensors' calibration and left both out
 * of the calibration dump.
 * <p>
 * No hardware.
 *
 * @author Mark Nolan
 */
public class API_00064_Shimmer3RAltSensorBoardsTest {

	private static final ShimmerVerObject S3 = new ShimmerVerObject(HW_ID.SHIMMER_3, FW_ID.LOGANDSTREAM, 1, 1, 16);
	private static final ShimmerVerObject S3R = new ShimmerVerObject(HW_ID.SHIMMER_3R, FW_ID.LOGANDSTREAM, 1, 1, 32);

	/** The boards the firmware names by ID, revision and special revision, for both sensors: log-and-stream-common
	 * Boards/shimmer_boards.c, ShimBrd_isAdxl371Present() and ShimBrd_isLis3mdlPresent(), at f53297a (v1.01.032).
	 * The SR31 differs between the two sensors, see {@link #inFirmwareList}. */
	private static final int[][] FIRMWARE_BOARDS = {
			{HW_ID_SR_CODES.EXP_BRD_GSR_UNIFIED, 6, 0},
			{HW_ID_SR_CODES.EXP_BRD_GSR_UNIFIED, 7, 0},
			{HW_ID_SR_CODES.EXP_BRD_GSR_UNIFIED, 7, 1},
			{HW_ID_SR_CODES.EXP_BRD_GSR_UNIFIED, 7, 2},
			{HW_ID_SR_CODES.EXP_BRD_GSR_UNIFIED, 8, 0},
			{HW_ID_SR_CODES.EXP_BRD_EXG_UNIFIED, 7, 0},
			{HW_ID_SR_CODES.EXP_BRD_EXG_UNIFIED, 7, 1},
			{HW_ID_SR_CODES.EXP_BRD_EXG_UNIFIED, 8, 0},
			{HW_ID_SR_CODES.EXP_BRD_BR_AMP_UNIFIED, 4, 0},
			{HW_ID_SR_CODES.EXP_BRD_PROTO3_DELUXE, 4, 0},
	};

	private static final int[] BOARD_IDS = {
			HW_ID_SR_CODES.SHIMMER3,
			HW_ID_SR_CODES.EXP_BRD_GSR_UNIFIED,
			HW_ID_SR_CODES.EXP_BRD_EXG_UNIFIED,
			HW_ID_SR_CODES.EXP_BRD_BR_AMP_UNIFIED,
			HW_ID_SR_CODES.EXP_BRD_PROTO3_DELUXE,
	};

	/** The six calibration blocks of a Shimmer3R's configuration bytes: LN accel, gyro, mag, WR accel, high-g accel, alt mag */
	private static final int[] CALIBRATION_BLOCKS = {34, 55, 76, 97, 133, 154};
	private static final int BLOCK_LENGTH = 21;

	private static final ExpansionBoardDetails SR48_7_2 = new ExpansionBoardDetails(HW_ID_SR_CODES.EXP_BRD_GSR_UNIFIED, 7, 2);
	/** The production GSR+, listed all along */
	private static final ExpansionBoardDetails SR48_8_0 = new ExpansionBoardDetails(HW_ID_SR_CODES.EXP_BRD_GSR_UNIFIED, 8, 0);
	/** A later GSR+ without the two sensors */
	private static final ExpansionBoardDetails SR48_8_2 = new ExpansionBoardDetails(HW_ID_SR_CODES.EXP_BRD_GSR_UNIFIED, 8, 2);

	/** The smallest concrete ShimmerObject: configuration and calibration, no connection */
	private static class TestShimmer extends ShimmerObject {
		private static final long serialVersionUID = 1L;

		TestShimmer(ExpansionBoardDetails ebd) {
			setExpansionBoardDetails(ebd);
			setShimmerVersionObjectAndCreateSensorMap(S3R);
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

	private static boolean inFirmwareList(int id, int rev, int special, boolean altMag) {
		if (id == HW_ID_SR_CODES.SHIMMER3) {
			// Every Shimmer3R SR31 has the ADXL371; only SR31-11-0 has the LIS3MDL
			return !altMag || (rev == 11 && special == 0);
		}
		for (int[] board : FIRMWARE_BOARDS) {
			if (board[0] == id && board[1] == rev && board[2] == special) {
				return true;
			}
		}
		return false;
	}

	/** A calibration of its own for each block: offsets, sensitivities (both big-endian int16), alignment (int8 x100) */
	private static byte[] calibration(int seed) {
		byte[] block = new byte[BLOCK_LENGTH];
		for (int axis = 0; axis < 3; axis++) {
			block[axis * 2 + 1] = (byte) (seed + axis);
			block[axis * 2 + 7] = (byte) (40 + seed + axis);
			block[12 + axis * 4] = 100;
		}
		return block;
	}

	/** Configuration bytes as a unit holds them, with a calibration of its own in all six blocks */
	private static byte[] configurationOfAUnit() {
		TestShimmer factory = new TestShimmer(SR48_8_0);
		factory.setDefaultShimmerConfiguration();
		byte[] config = factory.configBytesGenerate(true, COMMUNICATION_TYPE.DOCK).clone();
		for (int i = 0; i < CALIBRATION_BLOCKS.length; i++) {
			System.arraycopy(calibration(10 * (i + 1)), 0, config, CALIBRATION_BLOCKS[i], BLOCK_LENGTH);
		}
		return config;
	}

	private static byte[] block(byte[] config, int index) {
		return Arrays.copyOfRange(config, index, index + BLOCK_LENGTH);
	}

	/** The sensor IDs in a dump. A record is ID (2), range (1), length (1), time (8), calibration (length). */
	private static TreeSet<Integer> sensorIdsIn(byte[] dump) {
		TreeSet<Integer> ids = new TreeSet<Integer>();
		int index = 10; // length (2), version (8)
		while (index + 12 <= dump.length) {
			ids.add((dump[index] & 0xFF) | ((dump[index + 1] & 0xFF) << 8));
			index += 12 + (dump[index + 3] & 0xFF);
		}
		assertEquals("the records fill the dump exactly", dump.length, index);
		return ids;
	}

	// ------------------------------------------------------------------ the lists

	@Test
	public void theBoardListsMatchTheFirmware() {
		for (int id : BOARD_IDS) {
			for (int rev = 0; rev <= 12; rev++) {
				for (int special = 0; special <= 5; special++) {
					ExpansionBoardDetails board = new ExpansionBoardDetails(id, rev, special);
					String name = "SR" + id + "-" + rev + "-" + special;
					assertEquals(name + " ADXL371", inFirmwareList(id, rev, special, false),
							ShimmerObject.isShimmer3RwithHighGAccelSupport(S3R, board));
					assertEquals(name + " LIS3MDL", inFirmwareList(id, rev, special, true),
							ShimmerObject.isShimmer3RwithAltMagSupport(S3R, board));
				}
			}
		}
	}

	@Test
	public void sr48_7_2CarriesBoth() {
		assertTrue(ShimmerObject.isShimmer3RwithHighGAccelSupport(S3R, SR48_7_2));
		assertTrue(ShimmerObject.isShimmer3RwithAltMagSupport(S3R, SR48_7_2));
	}

	@Test
	public void aShimmer3NeverMatches() {
		for (int[] board : FIRMWARE_BOARDS) {
			ExpansionBoardDetails ebd = new ExpansionBoardDetails(board[0], board[1], board[2]);
			assertFalse(ShimmerObject.isShimmer3RwithHighGAccelSupport(S3, ebd));
			assertFalse(ShimmerObject.isShimmer3RwithAltMagSupport(S3, ebd));
		}
	}

	// ------------------------------------------------------------------ the calibration

	@Test
	public void aConfigurationReadAndWrittenBackKeepsEveryCalibration() {
		for (ExpansionBoardDetails board : new ExpansionBoardDetails[] {SR48_7_2, SR48_8_0}) {
			byte[] read = configurationOfAUnit();
			TestShimmer shimmer = new TestShimmer(board);
			shimmer.configBytesParse(read.clone(), COMMUNICATION_TYPE.DOCK);
			byte[] written = shimmer.configBytesGenerate(true, COMMUNICATION_TYPE.DOCK);
			for (int index : CALIBRATION_BLOCKS) {
				assertArrayEquals("SR48-" + board.getExpansionBoardRev() + "-" + board.getExpansionBoardRevSpecial() + ", bytes from " + index,
						block(read, index), block(written, index));
			}
		}
	}

	@Test
	public void theCalibrationDumpHasBothSensors() {
		TestShimmer shimmer = new TestShimmer(SR48_7_2);
		shimmer.configBytesParse(configurationOfAUnit(), COMMUNICATION_TYPE.DOCK);
		byte[] dump = shimmer.calibByteDumpGenerate();

		assertEquals(new TreeSet<Integer>(Arrays.asList(
				Shimmer3.SENSOR_ID.SHIMMER_LSM6DSV_ACCEL_LN,
				Shimmer3.SENSOR_ID.SHIMMER_LSM6DSV_GYRO,
				Shimmer3.SENSOR_ID.SHIMMER_LIS2DW12_ACCEL_WR,
				Shimmer3.SENSOR_ID.SHIMMER_ADXL371_ACCEL_HIGHG,
				Shimmer3.SENSOR_ID.SHIMMER_LIS3MDL_MAG_ALT,
				Shimmer3.SENSOR_ID.SHIMMER_LIS2MDL_MAG)), sensorIdsIn(dump));

		// Read back from the card's file, it gives the same configuration bytes
		TestShimmer after = new TestShimmer(SR48_7_2);
		after.calibByteDumpParse(dump, CALIB_READ_SOURCE.FILE_DUMP);
		byte[] written = after.configBytesGenerate(true, COMMUNICATION_TYPE.DOCK);
		assertArrayEquals("ADXL371", calibration(50), block(written, 133));
		assertArrayEquals("LIS3MDL", calibration(60), block(written, 154));
	}

	@Test
	public void aBoardWithoutTheTwoSensorsStillHasNeither() {
		TestShimmer shimmer = new TestShimmer(SR48_8_2);
		shimmer.configBytesParse(configurationOfAUnit(), COMMUNICATION_TYPE.DOCK);
		TreeSet<Integer> ids = sensorIdsIn(shimmer.calibByteDumpGenerate());
		assertFalse(ids.contains(Shimmer3.SENSOR_ID.SHIMMER_ADXL371_ACCEL_HIGHG));
		assertFalse(ids.contains(Shimmer3.SENSOR_ID.SHIMMER_LIS3MDL_MAG_ALT));
	}
}
