package com.shimmerresearch.verisense.sensors;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;

import com.shimmerresearch.driver.Configuration;
import com.shimmerresearch.driver.ObjectCluster;
import com.shimmerresearch.driver.ShimmerDevice;
import com.shimmerresearch.driver.Configuration.CHANNEL_UNITS;
import com.shimmerresearch.driver.Configuration.COMMUNICATION_TYPE;
import com.shimmerresearch.driver.Configuration.Verisense.CompatibilityInfoForMaps;
import com.shimmerresearch.driverUtilities.ChannelDetails;
import com.shimmerresearch.driverUtilities.ChannelDetails.CHANNEL_DATA_ENDIAN;
import com.shimmerresearch.driverUtilities.ChannelDetails.CHANNEL_DATA_TYPE;
import com.shimmerresearch.driverUtilities.ChannelDetails.CHANNEL_TYPE;
import com.shimmerresearch.driverUtilities.SensorDetails;
import com.shimmerresearch.driverUtilities.SensorDetailsRef;
import com.shimmerresearch.driverUtilities.SensorGroupingDetails;
import com.shimmerresearch.verisense.VerisenseDevice;
import com.shimmerresearch.verisense.payloaddesign.AsmBinaryFileConstants.PAYLOAD_CONFIG_BYTE_INDEX;

/**
 * The second-generation Pulse+ PPG (SR68-9/10): a MAX86176 that only the
 * MAX32674C sensor hub can reach. Its raw counts come in sensor-id 4 blocks,
 * the id the first-generation MAX86150/MAX86916 use, but laid out differently
 * (verisense-firmware docs/VERISENSE_SENSOR_DATA_STORAGE_FORMAT.md section 4.4):
 * <ul>
 * <li><b>FW 2.02.000 and later</b>
 * ({@link VerisenseDevice#isPayloadDesignV15orAbove()}): a one-byte sample
 * count, then that many samples, each a value for every ENABLED channel of
 * green, IR and red, in that order (3, 6 or 9 bytes), or two values a channel
 * with both photodiodes (6, 12 or 18 bytes, below). Each value is a SIGNED
 * 24-bit little-endian integer: the MAX86176's 20-bit two's-complement reading
 * with its FIFO tag stripped and the sign extended, so -524288 to 524287, and
 * exposure overflow reads full scale, 0x07FFFF (DEV-1619). Green is measured
 * on photodiode PD1, IR and red on PD2.</li>
 * <li><b>Earlier firmware</b>: N samples of all three channels (9 bytes), with
 * no count. Any PPG enable bit, blue included, made the hub record all three,
 * so this class shows all three for such a recording whatever was enabled
 * ({@link #handleSpecCasesAfterSensorMapUpdateFromEnabledSensors()}). Without
 * a count, N can only come from the block's length, which a live stream frame
 * gives and a stored payload does not (DEV-1193). The values are decoded as
 * they always were, unsigned 24-bit, but the columns are not what their names
 * say ({@link #WARNING_COLUMNS_BEFORE_FW_2_02_000}, DEV-1619): the device
 * warns once when it decodes one.</li>
 * </ul>
 * The values are the AFE's own, not scaled: the hub's automatic exposure
 * control, or the nRF firmware's AGC under PPG_FW_CONTROL, sets the LED
 * currents and gains, so there is nothing to convert them with. Channel names
 * are the ones the first-generation PPG channels use (PPG_Green, PPG_IR,
 * PPG_Red), and so are the enable bits and sensor IDs. Blue is not offered: the
 * board has no blue LED.
 * <p>
 * The rate is 25 Hz, or 200 Hz when FW 2.02.000 or later is asked for 200 Hz
 * or more by PPG_SR (bits 4..2 of PPG_MODE_CONFIG2, payload header byte 21 or
 * operational config byte 60). It is NOT the first-generation PPG_SR table:
 * PPG_SR 0 and 1 mean 25 Hz here, and earlier firmware ran the hub at 25 Hz
 * whatever PPG_SR said. Under PPG_FW_CONTROL it is always 25 Hz.
 * <p>
 * <b>Firmware-controlled PPG</b> (DEV-1624,
 * {@link VerisenseDevice#isPpgFwControlActive()}): from FW 2.02.000 the nRF
 * firmware can run the MAX86176 itself, with the hub only as a bridge and no
 * algorithm. The id-4 blocks are laid out as above, at 25 Hz, and there is no
 * id-8 block. A stored payload's header then records each LED's drive at the
 * moment the payload was packaged, in header bytes 23..27
 * ({@link #getLedDriveMilliampsGreen()} and the like). The AGC may have
 * stepped the drive during the payload.
 * <p>
 * <b>Both photodiodes</b> (DEV-1629, {@link VerisenseDevice#isPpgBothPdsActive()}):
 * the MAX86176 measures each LED on two photodiodes. From FW 2.02.000, with
 * PPG_BOTH_PDS (operational config byte 4 bit 6, copied into a stored
 * payload's header byte 29), each enabled colour carries both, two signed
 * 24-bit values, first then second: green PD1 then PD3, IR PD2 then PD1, red
 * PD2 then PD1 (6, 12 or 18 bytes a sample). The block carries no flag of its
 * own: the bit says which layout it is. The first value of each pair is the
 * one recorded without the bit, so it keeps its channel (PPG_Green, PPG_IR,
 * PPG_Red), and the second gets a channel of its own, present only with the
 * bit: {@link ObjectClusterSensorName#PPG_GREEN_PD3},
 * {@link ObjectClusterSensorName#PPG_IR_PD1} and
 * {@link ObjectClusterSensorName#PPG_RED_PD1}. The second photodiode is not
 * regulated by the gain control, since both see the same LED pulse and only
 * one can be held in range, so it can overflow and sit at full scale, 524287.
 * A block holds fewer samples with the bit ({@link #getMaxSamplesPerBlock()}).
 * It applies to the hub's PPG and to the firmware-controlled PPG alike.
 * <p>
 * The configuration bytes are the first-generation ones (the firmware reads
 * PPG_SR from the same place), which is why this class extends
 * {@link SensorMAX86916}: parsing and generating them stays exactly as it was,
 * so writing an operational config to a Pulse+ round-trips its PPG settings.
 */
public class SensorMAX86176 extends SensorMAX86916 {

	private static final long serialVersionUID = -3196526398117745371L;

	/** The hub's rate unless PPG_SR asks for more, and always before FW 2.02.000 */
	public static final double RATE_HZ_DEFAULT = 25.0;
	/** The hub's rate from FW 2.02.000 when PPG_SR is {@link #PPG_SR_FOR_200_HZ} or above */
	public static final double RATE_HZ_FAST = 200.0;
	/** PPG_SR code (0b010) from which the hub runs at {@link #RATE_HZ_FAST} */
	public static final int PPG_SR_FOR_200_HZ = 2;

	/**
	 * The most samples a block holds: firmware NUM_ALGO_PPG_SAMPLES_PER_BLOCK.
	 * With both photodiodes a block may hold fewer: see
	 * {@link #getMaxSamplesPerBlock()}.
	 */
	public static final int MAX_SAMPLES_PER_BLOCK = 32;
	/** The most samples a 200 Hz block holds: firmware NUM_ALGO_PPG_200HZ_SAMPLES_PER_BLOCK */
	public static final int MAX_SAMPLES_PER_BLOCK_200_HZ = 24;

	/** One value: a signed (from FW 2.02.000) or unsigned 24-bit integer */
	public static final int BYTES_PER_CHANNEL = 3;
	/** Bytes a sample takes in a block without a sample count: always all three channels */
	public static final int BYTES_PER_SAMPLE_ALL_CHANNELS = 3 * BYTES_PER_CHANNEL;
	/** The sample-count byte that starts a block from FW 2.02.000 */
	public static final int SAMPLE_COUNT_BYTES = 1;
	/** Values a colour carries in a sample with PPG_BOTH_PDS: its first photodiode, then its second (DEV-1629) */
	public static final int PHOTODIODES_PER_CHANNEL_BOTH_PDS = 2;

	/**
	 * A 25 Hz block's byte limit, 289: firmware ALGO_PPG_BLOCK_MAX_BYTES, a
	 * count and {@link #MAX_SAMPLES_PER_BLOCK} samples of three values. Both
	 * photodiodes keep to it, so they take fewer samples.
	 */
	public static final int MAX_BLOCK_BYTES = SAMPLE_COUNT_BYTES + MAX_SAMPLES_PER_BLOCK * BYTES_PER_SAMPLE_ALL_CHANNELS;
	/** A 200 Hz block's byte limit, 217: firmware ALGO_PPG_200HZ_BLOCK_MAX_BYTES */
	public static final int MAX_BLOCK_BYTES_200_HZ = SAMPLE_COUNT_BYTES + MAX_SAMPLES_PER_BLOCK_200_HZ * BYTES_PER_SAMPLE_ALL_CHANNELS;
	/**
	 * PPG frames in one hub output sample at 200 Hz: firmware
	 * ALGO_HUB_PPG_FRAMES_PER_SAMPLE_200HZ. A 200 Hz block holds whole output
	 * samples.
	 */
	public static final int FRAMES_PER_HUB_SAMPLE_200_HZ = 8;

	/**
	 * Stored payload header bytes 23, 24 and 25 (PAYLOAD_CONFIG8..10) under
	 * PPG_FW_CONTROL: the green, IR and red LEDs' MEASm_DRVA_PA drive codes,
	 * 0..255. Header byte 26 is 0.
	 */
	public static final int[] HEADER_INDEX_LED_DRIVE_CODE_GREEN_IR_RED = {
			PAYLOAD_CONFIG_BYTE_INDEX.PAYLOAD_CONFIG8,
			PAYLOAD_CONFIG_BYTE_INDEX.PAYLOAD_CONFIG9,
			PAYLOAD_CONFIG_BYTE_INDEX.PAYLOAD_CONFIG10};
	/**
	 * Stored payload header byte 27 (PAYLOAD_CONFIG12) under PPG_FW_CONTROL: the
	 * three LEDs' MEASm_LED_RGE ranges, two bits each, green in bits 1..0, IR in
	 * 3..2 and red in 5..4
	 */
	public static final int HEADER_INDEX_LED_RANGES = PAYLOAD_CONFIG_BYTE_INDEX.PAYLOAD_CONFIG12;
	/** Bit shift of the green, IR and red ranges in {@link #HEADER_INDEX_LED_RANGES} */
	public static final int[] LED_RANGE_BIT_SHIFT_GREEN_IR_RED = {0, 2, 4};
	/** The drive step at range 0 (32 mA full scale): 0.125 mA a code */
	public static final double LED_DRIVE_MILLIAMPS_PER_CODE_AT_RANGE_0 = 0.125;

	/**
	 * Sensor IDs in the order a block holds their counts: green, IR, red (the
	 * MAX86176's LED1, LED2, LED3; from FW 2.02.000 green is on photodiode PD1,
	 * IR and red on PD2). With PPG_BOTH_PDS each colour's two values are
	 * together, its first photodiode then its second.
	 */
	public static final List<Integer> SENSOR_IDS_IN_BLOCK_ORDER = Collections.unmodifiableList(Arrays.asList(
			Configuration.Verisense.SENSOR_ID.MAX86916_PPG_GREEN,
			Configuration.Verisense.SENSOR_ID.MAX86XXX_PPG_IR,
			Configuration.Verisense.SENSOR_ID.MAX86XXX_PPG_RED));

	/**
	 * What a Pulse+ hub PPG recording from firmware earlier than 2.02.000 really
	 * holds (DEV-1619). The hub's frame has six MAX86176 FIFO words, each a 4-bit
	 * tag over 20-bit data, and that firmware packed the first three as green, IR
	 * and red.
	 */
	public static final String WARNING_COLUMNS_BEFORE_FW_2_02_000 = "Pulse+ hub PPG from firmware earlier than v2.02.000 is not what its"
			+ " columns say (DEV-1619): PPG_Green is green, but PPG_IR is green on photodiode PD3, PPG_Red is IR on"
			+ " PD2 with the MAX86176 FIFO tag still in bits 23..20, and red was not recorded. The values are shown"
			+ " as recorded.";

	/** The PPG enable bits: header byte 17 or operational config GEN_CFG_1, blue included */
	private static final long ANY_PPG_ENABLE_BITS = Configuration.Verisense.SensorBitmap.MAX86916_PPG_GREEN
			| Configuration.Verisense.SensorBitmap.MAX86XXX_PPG_IR
			| Configuration.Verisense.SensorBitmap.MAX86XXX_PPG_RED
			| Configuration.Verisense.SensorBitmap.MAX86916_PPG_BLUE;

	public static class ObjectClusterSensorName {
		/** Green on its first photodiode, PD1 (from FW 2.02.000), the one the gain control regulates */
		public static final String PPG_GREEN = SensorMAX86916.ObjectClusterSensorName.MAX86916_PPG_GREEN;
		/** IR on its first photodiode, PD2 (from FW 2.02.000), the one the gain control regulates */
		public static final String PPG_IR = SensorMAX86XXX.ObjectClusterSensorNameCommon.MAX86XXX_PPG_IR;
		/** Red on its first photodiode, PD2 (from FW 2.02.000), the one the gain control regulates */
		public static final String PPG_RED = SensorMAX86XXX.ObjectClusterSensorNameCommon.MAX86XXX_PPG_RED;
		/**
		 * Green on its second photodiode, PD3: present only with PPG_BOTH_PDS
		 * ({@link VerisenseDevice#isPpgBothPdsActive()}, DEV-1629). Not regulated
		 * by the gain control, so it may sit at full scale, 524287.
		 */
		public static final String PPG_GREEN_PD3 = "PPG_Green_PD3";
		/**
		 * IR on its second photodiode, PD1: present only with PPG_BOTH_PDS
		 * ({@link VerisenseDevice#isPpgBothPdsActive()}, DEV-1629). Not regulated
		 * by the gain control, so it may sit at full scale, 524287.
		 */
		public static final String PPG_IR_PD1 = "PPG_IR_PD1";
		/**
		 * Red on its second photodiode, PD1: present only with PPG_BOTH_PDS
		 * ({@link VerisenseDevice#isPpgBothPdsActive()}, DEV-1629). Not regulated
		 * by the gain control, so it may sit at full scale, 524287.
		 */
		public static final String PPG_RED_PD1 = "PPG_Red_PD1";
	}

	public static class DatabaseChannelHandles {
		public static final String MAX86176_PPG_GREEN = "MAX86176_PPG_Green";
		public static final String MAX86176_PPG_IR = "MAX86176_PPG_IR";
		public static final String MAX86176_PPG_RED = "MAX86176_PPG_Red";
		public static final String MAX86176_PPG_GREEN_PD3 = "MAX86176_PPG_Green_PD3";
		public static final String MAX86176_PPG_IR_PD1 = "MAX86176_PPG_IR_PD1";
		public static final String MAX86176_PPG_RED_PD1 = "MAX86176_PPG_Red_PD1";
	}

	//--------- Sensor info start --------------
	/*
	 * Each colour lists both its channels, first photodiode then second, the
	 * order a sample holds them. The channel map in force
	 * (getChannelMapRef()) decides which a colour has: the second only with
	 * PPG_BOTH_PDS.
	 */
	public static final SensorDetailsRef SENSOR_MAX86176_PPG_GREEN = createSensorDetailsRef(
			Configuration.Verisense.SensorBitmap.MAX86916_PPG_GREEN, GuiLabelSensors.PPG_GREEN, ObjectClusterSensorName.PPG_GREEN, ObjectClusterSensorName.PPG_GREEN_PD3);
	public static final SensorDetailsRef SENSOR_MAX86176_PPG_IR = createSensorDetailsRef(
			Configuration.Verisense.SensorBitmap.MAX86XXX_PPG_IR, GuiLabelSensorsCommon.PPG_IR, ObjectClusterSensorName.PPG_IR, ObjectClusterSensorName.PPG_IR_PD1);
	public static final SensorDetailsRef SENSOR_MAX86176_PPG_RED = createSensorDetailsRef(
			Configuration.Verisense.SensorBitmap.MAX86XXX_PPG_RED, GuiLabelSensorsCommon.PPG_RED, ObjectClusterSensorName.PPG_RED, ObjectClusterSensorName.PPG_RED_PD1);

	private static SensorDetailsRef createSensorDetailsRef(int sensorBitmap, String guiLabel, String firstPhotodiodeName, String secondPhotodiodeName) {
		return new SensorDetailsRef(
				sensorBitmap,
				sensorBitmap,
				guiLabel,
				CompatibilityInfoForMaps.listOfCompatibleVersionInfoMAX86176,
				Arrays.asList(GuiLabelConfigCommonMax86.MAX86XXX_PPG_RATE),
				Arrays.asList(firstPhotodiodeName, secondPhotodiodeName));
	}

	public static final Map<Integer, SensorDetailsRef> SENSOR_MAP_REF;
	static {
		Map<Integer, SensorDetailsRef> aMap = new LinkedHashMap<Integer, SensorDetailsRef>();
		aMap.put(Configuration.Verisense.SENSOR_ID.MAX86XXX_PPG_RED, SENSOR_MAX86176_PPG_RED);
		aMap.put(Configuration.Verisense.SENSOR_ID.MAX86XXX_PPG_IR, SENSOR_MAX86176_PPG_IR);
		aMap.put(Configuration.Verisense.SENSOR_ID.MAX86916_PPG_GREEN, SENSOR_MAX86176_PPG_GREEN);
		SENSOR_MAP_REF = Collections.unmodifiableMap(aMap);
	}
	//--------- Sensor info end --------------

	//--------- Channel info start --------------
	/** FW 2.02.000 and later: signed 24-bit (DEV-1619) */
	public static final ChannelDetails CHANNEL_MAX86176_PPG_GREEN = createChannel(
			ObjectClusterSensorName.PPG_GREEN, DatabaseChannelHandles.MAX86176_PPG_GREEN, CHANNEL_DATA_TYPE.INT24);
	public static final ChannelDetails CHANNEL_MAX86176_PPG_IR = createChannel(
			ObjectClusterSensorName.PPG_IR, DatabaseChannelHandles.MAX86176_PPG_IR, CHANNEL_DATA_TYPE.INT24);
	public static final ChannelDetails CHANNEL_MAX86176_PPG_RED = createChannel(
			ObjectClusterSensorName.PPG_RED, DatabaseChannelHandles.MAX86176_PPG_RED, CHANNEL_DATA_TYPE.INT24);

	/**
	 * FW 2.02.000 and later with PPG_BOTH_PDS (DEV-1629): each colour's second
	 * photodiode, signed 24-bit like the first. Not gain-regulated, so a value
	 * may sit at full scale, 524287.
	 */
	public static final ChannelDetails CHANNEL_MAX86176_PPG_GREEN_PD3 = createChannel(
			ObjectClusterSensorName.PPG_GREEN_PD3, DatabaseChannelHandles.MAX86176_PPG_GREEN_PD3, CHANNEL_DATA_TYPE.INT24);
	public static final ChannelDetails CHANNEL_MAX86176_PPG_IR_PD1 = createChannel(
			ObjectClusterSensorName.PPG_IR_PD1, DatabaseChannelHandles.MAX86176_PPG_IR_PD1, CHANNEL_DATA_TYPE.INT24);
	public static final ChannelDetails CHANNEL_MAX86176_PPG_RED_PD1 = createChannel(
			ObjectClusterSensorName.PPG_RED_PD1, DatabaseChannelHandles.MAX86176_PPG_RED_PD1, CHANNEL_DATA_TYPE.INT24);

	/** Earlier firmware: unsigned 24-bit, as recorded (see {@link #WARNING_COLUMNS_BEFORE_FW_2_02_000}) */
	public static final ChannelDetails CHANNEL_MAX86176_PPG_GREEN_BEFORE_FW_2_02_000 = createChannel(
			ObjectClusterSensorName.PPG_GREEN, DatabaseChannelHandles.MAX86176_PPG_GREEN, CHANNEL_DATA_TYPE.UINT24);
	public static final ChannelDetails CHANNEL_MAX86176_PPG_IR_BEFORE_FW_2_02_000 = createChannel(
			ObjectClusterSensorName.PPG_IR, DatabaseChannelHandles.MAX86176_PPG_IR, CHANNEL_DATA_TYPE.UINT24);
	public static final ChannelDetails CHANNEL_MAX86176_PPG_RED_BEFORE_FW_2_02_000 = createChannel(
			ObjectClusterSensorName.PPG_RED, DatabaseChannelHandles.MAX86176_PPG_RED, CHANNEL_DATA_TYPE.UINT24);

	/** 24-bit little-endian values, calibrated value equal to the raw one */
	private static ChannelDetails createChannel(String objectClusterName, String databaseHandle, CHANNEL_DATA_TYPE dataType) {
		return new ChannelDetails(
				objectClusterName,
				objectClusterName,
				databaseHandle,
				dataType, BYTES_PER_CHANNEL, CHANNEL_DATA_ENDIAN.LSB,
				CHANNEL_UNITS.NO_UNITS,
				Arrays.asList(CHANNEL_TYPE.CAL, CHANNEL_TYPE.UNCAL));
	}

	/** FW 2.02.000 and later: each colour's first photodiode */
	public static final Map<String, ChannelDetails> CHANNEL_MAP_REF = createChannelMap(
			CHANNEL_MAX86176_PPG_RED, CHANNEL_MAX86176_PPG_IR, CHANNEL_MAX86176_PPG_GREEN);
	/** FW 2.02.000 and later with PPG_BOTH_PDS: each colour's first photodiode, then its second */
	public static final Map<String, ChannelDetails> CHANNEL_MAP_REF_BOTH_PDS = createChannelMap(
			CHANNEL_MAX86176_PPG_RED, CHANNEL_MAX86176_PPG_RED_PD1,
			CHANNEL_MAX86176_PPG_IR, CHANNEL_MAX86176_PPG_IR_PD1,
			CHANNEL_MAX86176_PPG_GREEN, CHANNEL_MAX86176_PPG_GREEN_PD3);
	/** Earlier firmware: the three columns as recorded */
	public static final Map<String, ChannelDetails> CHANNEL_MAP_REF_BEFORE_FW_2_02_000 = createChannelMap(
			CHANNEL_MAX86176_PPG_RED_BEFORE_FW_2_02_000, CHANNEL_MAX86176_PPG_IR_BEFORE_FW_2_02_000, CHANNEL_MAX86176_PPG_GREEN_BEFORE_FW_2_02_000);

	private static Map<String, ChannelDetails> createChannelMap(ChannelDetails... channels) {
		Map<String, ChannelDetails> aMap = new LinkedHashMap<String, ChannelDetails>();
		for(ChannelDetails channelDetails:channels) {
			aMap.put(channelDetails.mObjectClusterName, channelDetails);
		}
		return Collections.unmodifiableMap(aMap);
	}
	//--------- Channel info end --------------

	/**
	 * Green, IR and red drive codes and ranges from a stored payload's header
	 * under PPG_FW_CONTROL, else null. See {@link #isLedDriveRecorded()}.
	 */
	private int[] ledDriveCodes = null;
	private int[] ledRanges = null;

	public SensorMAX86176(VerisenseDevice verisenseDevice) {
		super(SENSORS.MAX86176, verisenseDevice);
	}

	/**
	 * As {@link SensorMAX86916}, then, for a stored payload under PPG_FW_CONTROL
	 * ({@link VerisenseDevice#isPpgFwControlActive()}), the LED drive at
	 * packaging from header bytes 23..27. Those bytes mean that only then: with
	 * the mode off they are 0, and before FW 2.02.000 they are not decoded. A
	 * stream has no header, so it never has a drive to give.
	 */
	@Override
	public void configBytesParse(ShimmerDevice shimmerDevice, byte[] configBytes, COMMUNICATION_TYPE commType) {
		super.configBytesParse(shimmerDevice, configBytes, commType);

		ledDriveCodes = null;
		ledRanges = null;
		if(commType==COMMUNICATION_TYPE.SD
				&& shimmerDevice instanceof VerisenseDevice
				&& ((VerisenseDevice) shimmerDevice).isPpgFwControlActive()) {
			int ranges = configBytes[HEADER_INDEX_LED_RANGES] & 0xFF;
			int[] codes = new int[HEADER_INDEX_LED_DRIVE_CODE_GREEN_IR_RED.length];
			int[] rangesPerLed = new int[codes.length];
			for(int i=0;i<codes.length;i++) {
				codes[i] = configBytes[HEADER_INDEX_LED_DRIVE_CODE_GREEN_IR_RED[i]] & 0xFF;
				rangesPerLed[i] = (ranges >> LED_RANGE_BIT_SHIFT_GREEN_IR_RED[i]) & 0x03;
			}
			ledDriveCodes = codes;
			ledRanges = rangesPerLed;
		}
	}

	/**
	 * The MAX86176's LED current for a drive code and range: code x 0.125 mA x
	 * (range + 1), where ranges 0..3 are 32, 64, 96 and 128 mA full scale.
	 *
	 * @param driveCode MEASm_DRVA_PA, 0..255
	 * @param range MEASm_LED_RGE, 0..3
	 * @return the current in mA
	 */
	public static double calculateLedDriveMilliamps(int driveCode, int range) {
		return driveCode * LED_DRIVE_MILLIAMPS_PER_CODE_AT_RANGE_0 * (range + 1);
	}

	/**
	 * @return true when this payload's header recorded the LED drive, which it
	 *         does when PPG_FW_CONTROL is active
	 *         ({@link VerisenseDevice#isPpgFwControlActive()}) in a stored payload
	 *         from FW 2.02.000
	 */
	public boolean isLedDriveRecorded() {
		return ledDriveCodes!=null;
	}

	/** @return the green LED's drive when the payload was packaged, mA, or NaN when {@link #isLedDriveRecorded()} is false */
	public double getLedDriveMilliampsGreen() {
		return getLedDriveMilliamps(0);
	}

	/** @return the IR LED's drive when the payload was packaged, mA, or NaN when {@link #isLedDriveRecorded()} is false */
	public double getLedDriveMilliampsIr() {
		return getLedDriveMilliamps(1);
	}

	/** @return the red LED's drive when the payload was packaged, mA, or NaN when {@link #isLedDriveRecorded()} is false */
	public double getLedDriveMilliampsRed() {
		return getLedDriveMilliamps(2);
	}

	/** @param ledIndex 0 green, 1 IR, 2 red, the order of header bytes 23..25 */
	private double getLedDriveMilliamps(int ledIndex) {
		if(!isLedDriveRecorded()) {
			return Double.NaN;
		}
		return calculateLedDriveMilliamps(ledDriveCodes[ledIndex], ledRanges[ledIndex]);
	}

	/** @see VerisenseDevice#isPpgFwControlActive() */
	public boolean isPpgFwControlActive() {
		return (mShimmerDevice instanceof VerisenseDevice) && ((VerisenseDevice) mShimmerDevice).isPpgFwControlActive();
	}

	/** @see VerisenseDevice#isPpgBothPdsActive() */
	public boolean isPpgBothPdsActive() {
		return (mShimmerDevice instanceof VerisenseDevice) && ((VerisenseDevice) mShimmerDevice).isPpgBothPdsActive();
	}

	/** @return the values each enabled colour carries in a sample: 2 with PPG_BOTH_PDS ({@link #isPpgBothPdsActive()}), else 1 */
	public int getPhotodiodesPerChannel() {
		return isPpgBothPdsActive()? PHOTODIODES_PER_CHANNEL_BOTH_PDS:1;
	}

	/**
	 * The channels each colour has under the firmware version and PPG_BOTH_PDS:
	 * from FW 2.02.000 signed, with each colour's second photodiode too when
	 * {@link #isPpgBothPdsActive()}; before it unsigned, as recorded.
	 */
	public Map<String, ChannelDetails> getChannelMapRef() {
		if(!isSampleCountInBlock()) {
			return CHANNEL_MAP_REF_BEFORE_FW_2_02_000;
		}
		return isPpgBothPdsActive()? CHANNEL_MAP_REF_BOTH_PDS:CHANNEL_MAP_REF;
	}

	/** The device's firmware version is set before its sensor classes are created, so it picks the encoding */
	@Override
	public void generateSensorMap() {
		super.createLocalSensorMapWithCustomParser(SENSOR_MAP_REF, getChannelMapRef());
	}

	/**
	 * Give each colour the channels {@link #getChannelMapRef()} says it has now.
	 * PPG_BOTH_PDS is read with the config, after this class's sensor map was
	 * made, so each colour's second-photodiode channel is added or removed here
	 * (DEV-1629). Only the channel lists change; whether each colour is enabled
	 * is left as it is.
	 */
	public void updateChannelsForPhotodiodes() {
		if(mSensorMap==null) {
			return;
		}
		Map<String, ChannelDetails> channelMapRef = getChannelMapRef();
		for(SensorDetails sensorDetails:mSensorMap.values()) {
			sensorDetails.mListOfChannels.clear();
			updateSensorDetailsWithChannels(sensorDetails, channelMapRef);
		}
	}

	@Override
	public void generateSensorGroupMapping() {
		int groupIndex = Configuration.Shimmer3.LABEL_SENSOR_TILE.MPU_OTHER.ordinal();
		if(mShimmerVerObject.isShimmerGenVerisense()){
			mSensorGroupingMap.put(groupIndex, new SensorGroupingDetails(
					LABEL_SENSOR_TILE.PPG,
					SENSOR_IDS_IN_BLOCK_ORDER,
					CompatibilityInfoForMaps.listOfCompatibleVersionInfoMAX86176));
		}
		super.updateSensorGroupingMap();
	}

	@Override
	public ObjectCluster processDataCustom(SensorDetails sensorDetails, byte[] rawData, COMMUNICATION_TYPE commType, ObjectCluster objectCluster, boolean isTimeSyncEnabled, double pcTimestampMs) {
		// No masking: from FW 2.02.000 the firmware has stripped the FIFO tag already,
		// and before it the values are shown as recorded (tag included, DEV-1619)
		objectCluster = sensorDetails.processDataCommon(rawData, commType, objectCluster, isTimeSyncEnabled, pcTimestampMs);
		for(ChannelDetails channelDetails:sensorDetails.mListOfChannels) {
			double ppgUncal = objectCluster.getFormatClusterValue(channelDetails, CHANNEL_TYPE.UNCAL);
			if(Double.isFinite(ppgUncal)) {
				objectCluster.addCalData(channelDetails, ppgUncal);
			}
		}
		return objectCluster;
	}

	/**
	 * Each colour gets the channels PPG_BOTH_PDS gives it
	 * ({@link #updateChannelsForPhotodiodes()}): this runs whenever the config is
	 * parsed, after GEN_CFG_3 is read.
	 * <p>
	 * Before FW 2.02.000 the hub recorded green, IR and red whenever any PPG
	 * enable bit was set, blue included, so all three are shown as enabled for
	 * such a recording. Only the channels' state in the sensor map changes: the
	 * device's enabled-sensors bits, which are what gets written to a device,
	 * are left as they were.
	 */
	@Override
	public void handleSpecCasesAfterSensorMapUpdateFromEnabledSensors() {
		updateChannelsForPhotodiodes();

		if(isSampleCountInBlock() || mShimmerDevice==null) {
			return;
		}
		if((mShimmerDevice.getEnabledSensors() & ANY_PPG_ENABLE_BITS)!=0) {
			for(int sensorId:SENSOR_IDS_IN_BLOCK_ORDER) {
				SensorDetails sensorDetails = mSensorMap.get(sensorId);
				if(sensorDetails!=null) {
					sensorDetails.setIsEnabled(true);
				}
			}
		}
	}

	/**
	 * @return true from FW 2.02.000, whose blocks start with a sample count and
	 *         hold only the enabled channels; false before it, whose blocks hold
	 *         all three channels and no count
	 */
	public boolean isSampleCountInBlock() {
		return (mShimmerDevice instanceof VerisenseDevice) && ((VerisenseDevice) mShimmerDevice).isPayloadDesignV15orAbove();
	}

	/** The PPG_SR code, bits 4..2 of PPG_MODE_CONFIG2 */
	public int getPpgSrConfigValue() {
		return getSampleRate().configValue;
	}

	/**
	 * 25 Hz, or 200 Hz from FW 2.02.000 when PPG_SR is 0b010 or above. Under
	 * PPG_FW_CONTROL ({@link #isPpgFwControlActive()}) the firmware does not read
	 * PPG_SR and always runs at 25 Hz.
	 */
	@Override
	public double getSamplingRateFreq() {
		if(isSampleCountInBlock() && getPpgSrConfigValue()>=PPG_SR_FOR_200_HZ && !isPpgFwControlActive()) {
			return RATE_HZ_FAST;
		}
		return RATE_HZ_DEFAULT;
	}

	/**
	 * The most samples one block can hold at the current rate and layout, as the
	 * firmware caps it (algoHubStream_ppgBlockCap): {@link #MAX_SAMPLES_PER_BLOCK}
	 * at 25 Hz and {@link #MAX_SAMPLES_PER_BLOCK_200_HZ} at 200 Hz, fewer where
	 * that many would pass the block's byte limit ({@link #MAX_BLOCK_BYTES},
	 * {@link #MAX_BLOCK_BYTES_200_HZ}), and at 200 Hz a whole number of hub
	 * output samples ({@link #FRAMES_PER_HUB_SAMPLE_200_HZ}). Three values a
	 * sample fill the limit exactly, so only both photodiodes
	 * ({@link #isPpgBothPdsActive()}) take fewer: 32, 24 or 16 at 25 Hz and 24,
	 * 16 or 8 at 200 Hz, for one, two or three colours.
	 */
	public int getMaxSamplesPerBlock() {
		boolean is200Hz = getSamplingRateFreq()==RATE_HZ_FAST;
		int maxSamples = is200Hz? MAX_SAMPLES_PER_BLOCK_200_HZ:MAX_SAMPLES_PER_BLOCK;
		int bytesPerSample = getBytesPerSampleInBlock();
		if(bytesPerSample>0) {
			int maxBlockBytes = is200Hz? MAX_BLOCK_BYTES_200_HZ:MAX_BLOCK_BYTES;
			maxSamples = Math.min(maxSamples, (maxBlockBytes - SAMPLE_COUNT_BYTES) / bytesPerSample);
		}
		if(is200Hz) {
			maxSamples -= maxSamples % FRAMES_PER_HUB_SAMPLE_200_HZ;
		}
		return maxSamples;
	}

	/**
	 * Whether a block holds this channel's counts: from FW 2.02.000 only an
	 * enabled channel's, before it always all three.
	 */
	public boolean isChannelInBlock(int sensorId) {
		return !isSampleCountInBlock() || isSensorEnabled(sensorId);
	}

	/** Bytes one colour takes in a sample: 3, or 6 with both photodiodes */
	public int getBytesPerChannelInBlock() {
		return BYTES_PER_CHANNEL * getPhotodiodesPerChannel();
	}

	/** Bytes one sample takes in a block: 3 for each channel it holds, or 6 with both photodiodes */
	public int getBytesPerSampleInBlock() {
		int bytesPerChannel = getBytesPerChannelInBlock();
		int bytesPerSample = 0;
		for(int sensorId:SENSOR_IDS_IN_BLOCK_ORDER) {
			if(isChannelInBlock(sensorId)) {
				bytesPerSample += bytesPerChannel;
			}
		}
		return bytesPerSample;
	}

	/** The enabled channels, e.g. "Green, IR, Red", in block order */
	public String getEnabledChannelsString() {
		StringBuilder sb = new StringBuilder();
		for(int sensorId:SENSOR_IDS_IN_BLOCK_ORDER) {
			if(!isSensorEnabled(sensorId)) {
				continue;
			}
			if(sb.length()>0) {
				sb.append(", ");
			}
			if(sensorId==Configuration.Verisense.SENSOR_ID.MAX86916_PPG_GREEN) {
				sb.append("Green");
			} else if(sensorId==Configuration.Verisense.SENSOR_ID.MAX86XXX_PPG_IR) {
				sb.append("IR");
			} else {
				sb.append("Red");
			}
		}
		return sb.toString();
	}

	/**
	 * One sample of a block, as the packet
	 * {@link VerisenseDevice#buildMsgForSensorList} reads: the enabled channels
	 * only, in this class's sensor map order (ascending sensor ID: red, IR,
	 * green), where a block holds green, IR, red. With both photodiodes each
	 * colour's two values stay together, first then second, the order of its
	 * channels.
	 *
	 * @param blockBytes the buffer holding the block
	 * @param sampleStartIndex where the sample starts in it
	 * @return {@link #getBytesPerChannelInBlock()} bytes for each enabled
	 *         channel, in sensor map order
	 */
	public byte[] getSamplePacketFromBlock(byte[] blockBytes, int sampleStartIndex) {
		int bytesPerChannel = getBytesPerChannelInBlock();
		Map<Integer, Integer> offsetInSample = new HashMap<Integer, Integer>();
		int offset = 0;
		for(int sensorId:SENSOR_IDS_IN_BLOCK_ORDER) {
			if(isChannelInBlock(sensorId)) {
				offsetInSample.put(sensorId, offset);
				offset += bytesPerChannel;
			}
		}

		ByteArrayOutputStream packet = new ByteArrayOutputStream();
		for(Entry<Integer, SensorDetails> entry:mSensorMap.entrySet()) {
			Integer channelOffset = offsetInSample.get(entry.getKey());
			if(channelOffset!=null && entry.getValue().isEnabled()) {
				packet.write(blockBytes, sampleStartIndex + channelOffset, bytesPerChannel);
			}
		}
		return packet.toByteArray();
	}

}
