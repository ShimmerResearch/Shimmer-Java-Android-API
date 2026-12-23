package com.shimmerresearch.driverUtilities;

import static org.junit.Assert.*;

import org.junit.Test;

import com.shimmerresearch.driver.ShimmerDevice;
import com.shimmerresearch.driverUtilities.ShimmerVerDetails.FW_ID;
import com.shimmerresearch.driverUtilities.ShimmerVerDetails.HW_ID;

/**
 * The hardware-taking {@link ShimmerVerObject#compareVersions} overloads must
 * check the hardware. Shimmer3 and Shimmer3R LogAndStream version numbers
 * overlap (both FW_ID 3), so a "Shimmer3R LogAndStream >= x" gate built on a
 * version comparison alone would also match a Shimmer3 - which is what these
 * overloads did until DEV-1124.
 *
 * @author Mark Nolan
 */
public class API_00023_ShimmerVerObjectHardwareGateTest {

	private static final int ANY = ShimmerVerDetails.ANY_VERSION;

	private static ShimmerVerObject shimmer3(int major, int minor, int internal) {
		return new ShimmerVerObject(HW_ID.SHIMMER_3, FW_ID.LOGANDSTREAM, major, minor, internal);
	}

	private static ShimmerVerObject shimmer3r(int major, int minor, int internal) {
		return new ShimmerVerObject(HW_ID.SHIMMER_3R, FW_ID.LOGANDSTREAM, major, minor, internal);
	}

	@Test
	public void staticOverloadRejectsOtherHardware() {
		ShimmerVerObject s3 = shimmer3(1, 1, 5);
		ShimmerVerObject s3r = shimmer3r(1, 1, 17);

		assertTrue(ShimmerVerObject.compareVersions(s3, HW_ID.SHIMMER_3, FW_ID.LOGANDSTREAM, 1, 1, 5));
		assertFalse("a Shimmer3 must not pass a Shimmer3R gate",
				ShimmerVerObject.compareVersions(s3, HW_ID.SHIMMER_3R, FW_ID.LOGANDSTREAM, 1, 1, 5));

		assertTrue(ShimmerVerObject.compareVersions(s3r, HW_ID.SHIMMER_3R, FW_ID.LOGANDSTREAM, 1, 1, 17));
		assertFalse("a Shimmer3R must not pass a Shimmer3 gate",
				ShimmerVerObject.compareVersions(s3r, HW_ID.SHIMMER_3, FW_ID.LOGANDSTREAM, 1, 1, 17));
	}

	@Test
	public void instanceOverloadRejectsOtherHardware() {
		assertTrue(shimmer3(1, 1, 5).compareVersions(HW_ID.SHIMMER_3, FW_ID.LOGANDSTREAM, 1, 0, 4));
		assertFalse(shimmer3(1, 1, 5).compareVersions(HW_ID.SHIMMER_3R, FW_ID.LOGANDSTREAM, 1, 0, 40));
		assertTrue(shimmer3r(1, 1, 17).compareVersions(HW_ID.SHIMMER_3R, FW_ID.LOGANDSTREAM, 1, 0, 40));
		assertFalse(shimmer3r(1, 1, 17).compareVersions(HW_ID.SHIMMER_3, FW_ID.LOGANDSTREAM, 1, 0, 4));
	}

	@Test
	public void anyVersionHardwareMatchesBoth() {
		assertTrue(ShimmerVerObject.compareVersions(shimmer3(1, 1, 5), ANY, FW_ID.LOGANDSTREAM, 1, 1, 5));
		assertTrue(ShimmerVerObject.compareVersions(shimmer3r(1, 1, 17), ANY, FW_ID.LOGANDSTREAM, 1, 1, 17));
	}

	@Test
	public void versionAndFirmwareStillDecide() {
		// The right hardware is necessary, not sufficient.
		assertFalse("older than the gate",
				ShimmerVerObject.compareVersions(shimmer3(1, 1, 5), HW_ID.SHIMMER_3, FW_ID.LOGANDSTREAM, 1, 1, 6));
		assertFalse("different firmware",
				ShimmerVerObject.compareVersions(shimmer3(1, 1, 5), HW_ID.SHIMMER_3, FW_ID.BTSTREAM, 0, 7, 0));
	}

	@Test
	public void existingDerivedSensorsGateUnchanged() {
		// isSupportedDerivedSensors is the one existing gate that reaches the
		// static overload with a hardware it relied on not being checked; it
		// also ORs isShimmerGen3R(), so both platforms must still pass.
		assertTrue(ShimmerDevice.isSupportedDerivedSensors(shimmer3(0, 3, 17)));
		assertTrue(ShimmerDevice.isSupportedDerivedSensors(shimmer3(1, 1, 5)));
		assertTrue(ShimmerDevice.isSupportedDerivedSensors(shimmer3r(1, 0, 0)));
		assertFalse(ShimmerDevice.isSupportedDerivedSensors(shimmer3(0, 3, 16)));
	}

	/**
	 * DEV-1873: isSupportedCalibDump named only the Shimmer3 and also relied on
	 * the hardware not being checked. After DEV-1124 a Shimmer3R failed it, so
	 * Consensys stopped reading and writing a docked Shimmer3R's calibration file
	 * and the unit's old calibration came back when it was undocked.
	 */
	@Test
	public void calibrationDumpGateCoversBothPlatforms() {
		assertTrue("the first Shimmer3 LogAndStream with a dump", shimmer3(0, 6, 7).isSupportedCalibDump());
		assertFalse(shimmer3(0, 6, 6).isSupportedCalibDump());
		assertTrue(shimmer3(1, 1, 16).isSupportedCalibDump());
		assertTrue(new ShimmerVerObject(HW_ID.SHIMMER_3, FW_ID.SDLOG, 0, 12, 6).isSupportedCalibDump());
		assertFalse(new ShimmerVerObject(HW_ID.SHIMMER_3, FW_ID.SDLOG, 0, 12, 5).isSupportedCalibDump());
		assertFalse(new ShimmerVerObject(HW_ID.SHIMMER_3, FW_ID.BTSTREAM, 0, 8, 1).isSupportedCalibDump());

		// Every Shimmer3R LogAndStream has it, v0.00.002 included
		assertTrue(shimmer3r(0, 0, 2).isSupportedCalibDump());
		assertTrue(shimmer3r(1, 0, 5).isSupportedCalibDump());
		assertTrue(shimmer3r(1, 1, 31).isSupportedCalibDump());
		assertTrue(shimmer3r(1, 1, 32).isSupportedCalibDump());
	}
}
