package com.shimmerresearch.verisense;

import static org.junit.Assert.assertEquals;

import org.junit.FixMethodOrder;
import org.junit.Test;
import org.junit.runners.MethodSorters;

import com.shimmerresearch.algorithms.verisense.gyroAutoCal.GyroOnTheFlyCalModuleVerisense;
import com.shimmerresearch.driver.Configuration.COMMUNICATION_TYPE;
import com.shimmerresearch.driver.Configuration.Verisense;
import com.shimmerresearch.driverUtilities.ExpansionBoardDetails;
import com.shimmerresearch.driverUtilities.ShimmerVerDetails.HW_ID;
import com.shimmerresearch.verisense.VerisenseDevice.FW_CHANGES;

/**
 * DEV-959: an enabled-sensors update re-derives the derived-sensor bits that
 * come from the enabled sensors (the gyro on-the-fly calibration bit, plus any
 * a subclass derives the same way) and keeps every other bit a caller set.
 * Before the fix, {@link VerisenseDevice#updateDerivedSensorsFromEnabledSensors()}
 * zeroed the whole field, so {@code configBytesParse}, which deliberately passes
 * {@code mDerivedSensors} through, lost any bit a consumer had set.
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
public class API_00055_VerisenseDerivedSensorsTest {

	private static final COMMUNICATION_TYPE COMM_TYPE = COMMUNICATION_TYPE.BLUETOOTH;

	private static final long GYRO_CAL_BIT = GyroOnTheFlyCalModuleVerisense.algoGyroOnTheFlyCalVerisense.mDerivedSensorBitmapID;
	/** Stands in for any bit a consumer sets on the device. No driver code derives it. */
	private static final long CONSUMER_BIT = Verisense.DerivedSensorsBitMask.NON_WEAR_DETECTION_LIS2DW12;

	/** A gen-1 SR61 (LIS2DW12 + LSM6DS3) on firmware with GSR/ADC-rate support. */
	private static <T extends VerisenseDevice> T setUp(T verisenseDevice) {
		ExpansionBoardDetails ebd = new ExpansionBoardDetails(HW_ID.VERISENSE_IMU, 1, 0);
		verisenseDevice.setShimmerVersionObject(FW_CHANGES.CCF21_010_3);
		verisenseDevice.setHardwareVersion(ebd.getExpansionBoardId());
		verisenseDevice.setExpansionBoardDetails(ebd);
		verisenseDevice.sensorAndConfigMapsCreate();
		return verisenseDevice;
	}

	private static byte[] generateConfigBytes(boolean gyroEnabled) {
		VerisenseDevice source = setUp(new VerisenseDevice());
		source.setSensorEnabledState(Verisense.SENSOR_ID.LIS2DW12_ACCEL, true);
		source.setSensorEnabledState(Verisense.SENSOR_ID.LSM6DS3_GYRO, gyroEnabled);
		return source.configBytesGenerate(true, COMM_TYPE);
	}

	private static String hex(long value) {
		return "0x" + Long.toHexString(value);
	}

	/** The ticket's path: configBytesParse passes mDerivedSensors through and must not lose a consumer's bit. */
	@Test
	public void test01_consumerBitSurvivesConfigBytesParse() {
		VerisenseDevice device = setUp(new VerisenseDevice());
		device.setDerivedSensors(CONSUMER_BIT);

		device.configBytesParse(generateConfigBytes(true), COMM_TYPE);

		assertEquals("consumer-set derived bit after configBytesParse (derivedSensors=" + hex(device.getDerivedSensors()) + ")",
				CONSUMER_BIT, device.getDerivedSensors() & CONSUMER_BIT);
		assertEquals("gyro on-the-fly cal bit with the gyro enabled",
				GYRO_CAL_BIT, device.getDerivedSensors() & GYRO_CAL_BIT);
	}

	@Test
	public void test02_consumerBitSurvivesEnabledSensorsUpdate() {
		VerisenseDevice device = setUp(new VerisenseDevice());

		device.setEnabledAndDerivedSensorsAndUpdateMaps(Verisense.SensorBitmap.LIS2DW12_ACCEL, CONSUMER_BIT, COMM_TYPE);

		assertEquals("derivedSensors after an enabled-sensors update with the gyro off",
				hex(CONSUMER_BIT), hex(device.getDerivedSensors()));
	}

	@Test
	public void test03_gyroCalBitFollowsTheGyro() {
		VerisenseDevice device = setUp(new VerisenseDevice());

		device.configBytesParse(generateConfigBytes(true), COMM_TYPE);
		assertEquals("gyro on", GYRO_CAL_BIT, device.getDerivedSensors() & GYRO_CAL_BIT);

		device.configBytesParse(generateConfigBytes(false), COMM_TYPE);
		assertEquals("gyro off after gyro on", 0, device.getDerivedSensors() & GYRO_CAL_BIT);

		// A caller passing the bit in does not keep it on without the gyro.
		device.setEnabledAndDerivedSensorsAndUpdateMaps(Verisense.SensorBitmap.LIS2DW12_ACCEL, GYRO_CAL_BIT | CONSUMER_BIT, COMM_TYPE);
		assertEquals("gyro off, bit passed in", hex(CONSUMER_BIT), hex(device.getDerivedSensors()));

		device.setEnabledAndDerivedSensorsAndUpdateMaps(Verisense.SensorBitmap.LIS2DW12_ACCEL | Verisense.SensorBitmap.LSM6DS3_GYRO, CONSUMER_BIT, COMM_TYPE);
		assertEquals("gyro on again", hex(CONSUMER_BIT | GYRO_CAL_BIT), hex(device.getDerivedSensors()));
	}

	/**
	 * A subclass that derives its own bits from the enabled sensors, the way
	 * ASM_PC's VerisenseDeviceAdvanced does (non-wear detection, PPG to HR):
	 * call super, then OR in the bits the enabled sensors imply. It relies on
	 * those bits being cleared again when their sensor is disabled.
	 */
	private static class DeviceDerivingFromAccel extends VerisenseDevice {
		private static final long serialVersionUID = 1L;

		@Override
		public void updateDerivedSensorsFromEnabledSensors() {
			super.updateDerivedSensorsFromEnabledSensors();
			if(isSensorEnabled(Verisense.SENSOR_ID.LIS2DW12_ACCEL)) {
				mDerivedSensors |= Verisense.DerivedSensorsBitMask.NON_WEAR_DETECTION_LIS2DW12;
			}
		}
	}

	@Test
	public void test04_subclassDerivedBitClearsWhenItsSensorIsDisabled() {
		DeviceDerivingFromAccel device = setUp(new DeviceDerivingFromAccel());
		long accelBit = Verisense.DerivedSensorsBitMask.NON_WEAR_DETECTION_LIS2DW12;

		device.setEnabledAndDerivedSensorsAndUpdateMaps(Verisense.SensorBitmap.LIS2DW12_ACCEL, 0, COMM_TYPE);
		assertEquals("accel on", hex(accelBit), hex(device.getDerivedSensors()));

		// configBytesParse-style: the current field is passed straight back in.
		device.setEnabledAndDerivedSensorsAndUpdateMaps(Verisense.SensorBitmap.LSM6DS3_GYRO, device.getDerivedSensors(), COMM_TYPE);
		assertEquals("accel off, gyro on", hex(GYRO_CAL_BIT), hex(device.getDerivedSensors()));

		device.setEnabledAndDerivedSensorsAndUpdateMaps(0, device.getDerivedSensors(), COMM_TYPE);
		assertEquals("everything off", hex(0), hex(device.getDerivedSensors()));
	}

	@Test
	public void test05_subclassKeepsAConsumerBit() {
		DeviceDerivingFromAccel device = setUp(new DeviceDerivingFromAccel());
		long consumerBit = Verisense.DerivedSensorsBitMask.ORIENTATION_6DOF_QUAT;

		device.setEnabledAndDerivedSensorsAndUpdateMaps(Verisense.SensorBitmap.LIS2DW12_ACCEL, consumerBit, COMM_TYPE);
		device.setEnabledAndDerivedSensorsAndUpdateMaps(0, device.getDerivedSensors(), COMM_TYPE);

		assertEquals("consumer bit kept, subclass bit cleared", hex(consumerBit), hex(device.getDerivedSensors()));
	}
}
