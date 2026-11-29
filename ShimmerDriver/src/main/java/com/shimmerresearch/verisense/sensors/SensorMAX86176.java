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

/**
 * The second-generation Pulse+ PPG (SR68-9/10): a MAX86176 that only the
 * MAX32674C sensor hub can reach. Its raw counts come in sensor-id 4 blocks,
 * the id the first-generation MAX86150/MAX86916 use, but laid out differently
 * (verisense-firmware docs/VERISENSE_SENSOR_DATA_STORAGE_FORMAT.md section 4.4):
 * <ul>
 * <li><b>FW 2.02.000 and later</b>
 * ({@link VerisenseDevice#isPayloadDesignV15orAbove()}): a one-byte sample
 * count, then that many samples, each a 24-bit little-endian count for every
 * ENABLED channel of green, IR and red, in that order (3, 6 or 9 bytes).</li>
 * <li><b>Earlier firmware</b>: N samples of all three channels (9 bytes), with
 * no count. Any PPG enable bit, blue included, made the hub record all three,
 * so this class shows all three for such a recording whatever was enabled
 * ({@link #handleSpecCasesAfterSensorMapUpdateFromEnabledSensors()}). Without
 * a count, N can only come from the block's length, which a live stream frame
 * gives and a stored payload does not (DEV-1193).</li>
 * </ul>
 * The counts are the AFE's own, not masked and not scaled: the hub's automatic
 * exposure control sets the LED currents and gains, and nothing in the header
 * says what they were, so there is nothing to convert them with. Channel names
 * are the ones the first-generation PPG channels use (PPG_Green, PPG_IR,
 * PPG_Red), and so are the enable bits and sensor IDs. Blue is not offered:
 * the board has no blue LED.
 * <p>
 * The rate is 25 Hz, or 200 Hz when FW 2.02.000 or later is asked for 200 Hz
 * or more by PPG_SR (bits 4..2 of PPG_MODE_CONFIG2, payload header byte 21 or
 * operational config byte 60). It is NOT the first-generation PPG_SR table:
 * PPG_SR 0 and 1 mean 25 Hz here, and earlier firmware ran the hub at 25 Hz
 * whatever PPG_SR said.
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

	/** The most samples a block holds: firmware NUM_ALGO_PPG_SAMPLES_PER_BLOCK */
	public static final int MAX_SAMPLES_PER_BLOCK = 32;
	/** The most samples a 200 Hz block holds: firmware NUM_ALGO_PPG_200HZ_SAMPLES_PER_BLOCK */
	public static final int MAX_SAMPLES_PER_BLOCK_200_HZ = 24;

	public static final int BYTES_PER_CHANNEL = 3;
	/** Bytes a sample takes in a block without a sample count: always all three channels */
	public static final int BYTES_PER_SAMPLE_ALL_CHANNELS = 3 * BYTES_PER_CHANNEL;
	/** The sample-count byte that starts a block from FW 2.02.000 */
	public static final int SAMPLE_COUNT_BYTES = 1;

	/**
	 * Sensor IDs in the order a block holds their counts: green, IR, red (the
	 * hub's LED1, LED2, LED3 on PD1).
	 */
	public static final List<Integer> SENSOR_IDS_IN_BLOCK_ORDER = Collections.unmodifiableList(Arrays.asList(
			Configuration.Verisense.SENSOR_ID.MAX86916_PPG_GREEN,
			Configuration.Verisense.SENSOR_ID.MAX86XXX_PPG_IR,
			Configuration.Verisense.SENSOR_ID.MAX86XXX_PPG_RED));

	/** The PPG enable bits: header byte 17 or operational config GEN_CFG_1, blue included */
	private static final long ANY_PPG_ENABLE_BITS = Configuration.Verisense.SensorBitmap.MAX86916_PPG_GREEN
			| Configuration.Verisense.SensorBitmap.MAX86XXX_PPG_IR
			| Configuration.Verisense.SensorBitmap.MAX86XXX_PPG_RED
			| Configuration.Verisense.SensorBitmap.MAX86916_PPG_BLUE;

	public static class ObjectClusterSensorName {
		public static final String PPG_GREEN = SensorMAX86916.ObjectClusterSensorName.MAX86916_PPG_GREEN;
		public static final String PPG_IR = SensorMAX86XXX.ObjectClusterSensorNameCommon.MAX86XXX_PPG_IR;
		public static final String PPG_RED = SensorMAX86XXX.ObjectClusterSensorNameCommon.MAX86XXX_PPG_RED;
	}

	public static class DatabaseChannelHandles {
		public static final String MAX86176_PPG_GREEN = "MAX86176_PPG_Green";
		public static final String MAX86176_PPG_IR = "MAX86176_PPG_IR";
		public static final String MAX86176_PPG_RED = "MAX86176_PPG_Red";
	}

	//--------- Sensor info start --------------
	public static final SensorDetailsRef SENSOR_MAX86176_PPG_GREEN = createSensorDetailsRef(
			Configuration.Verisense.SensorBitmap.MAX86916_PPG_GREEN, GuiLabelSensors.PPG_GREEN, ObjectClusterSensorName.PPG_GREEN);
	public static final SensorDetailsRef SENSOR_MAX86176_PPG_IR = createSensorDetailsRef(
			Configuration.Verisense.SensorBitmap.MAX86XXX_PPG_IR, GuiLabelSensorsCommon.PPG_IR, ObjectClusterSensorName.PPG_IR);
	public static final SensorDetailsRef SENSOR_MAX86176_PPG_RED = createSensorDetailsRef(
			Configuration.Verisense.SensorBitmap.MAX86XXX_PPG_RED, GuiLabelSensorsCommon.PPG_RED, ObjectClusterSensorName.PPG_RED);

	private static SensorDetailsRef createSensorDetailsRef(int sensorBitmap, String guiLabel, String objectClusterName) {
		return new SensorDetailsRef(
				sensorBitmap,
				sensorBitmap,
				guiLabel,
				CompatibilityInfoForMaps.listOfCompatibleVersionInfoMAX86176,
				Arrays.asList(GuiLabelConfigCommonMax86.MAX86XXX_PPG_RATE),
				Arrays.asList(objectClusterName));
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
	public static final ChannelDetails CHANNEL_MAX86176_PPG_GREEN = createChannel(
			ObjectClusterSensorName.PPG_GREEN, DatabaseChannelHandles.MAX86176_PPG_GREEN);
	public static final ChannelDetails CHANNEL_MAX86176_PPG_IR = createChannel(
			ObjectClusterSensorName.PPG_IR, DatabaseChannelHandles.MAX86176_PPG_IR);
	public static final ChannelDetails CHANNEL_MAX86176_PPG_RED = createChannel(
			ObjectClusterSensorName.PPG_RED, DatabaseChannelHandles.MAX86176_PPG_RED);

	/** 24-bit little-endian raw counts, calibrated value equal to the raw one */
	private static ChannelDetails createChannel(String objectClusterName, String databaseHandle) {
		return new ChannelDetails(
				objectClusterName,
				objectClusterName,
				databaseHandle,
				CHANNEL_DATA_TYPE.UINT24, BYTES_PER_CHANNEL, CHANNEL_DATA_ENDIAN.LSB,
				CHANNEL_UNITS.NO_UNITS,
				Arrays.asList(CHANNEL_TYPE.CAL, CHANNEL_TYPE.UNCAL));
	}

	public static final Map<String, ChannelDetails> CHANNEL_MAP_REF;
	static {
		Map<String, ChannelDetails> aMap = new LinkedHashMap<String, ChannelDetails>();
		aMap.put(ObjectClusterSensorName.PPG_RED, CHANNEL_MAX86176_PPG_RED);
		aMap.put(ObjectClusterSensorName.PPG_IR, CHANNEL_MAX86176_PPG_IR);
		aMap.put(ObjectClusterSensorName.PPG_GREEN, CHANNEL_MAX86176_PPG_GREEN);
		CHANNEL_MAP_REF = Collections.unmodifiableMap(aMap);
	}
	//--------- Channel info end --------------

	public SensorMAX86176(VerisenseDevice verisenseDevice) {
		super(SENSORS.MAX86176, verisenseDevice);
	}

	@Override
	public void generateSensorMap() {
		super.createLocalSensorMapWithCustomParser(SENSOR_MAP_REF, CHANNEL_MAP_REF);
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
		// No masking: all 24 bits are the count (red's top nibble is legitimately set)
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
	 * Before FW 2.02.000 the hub recorded green, IR and red whenever any PPG
	 * enable bit was set, blue included, so all three are shown as enabled for
	 * such a recording. Only the channels' state in the sensor map changes: the
	 * device's enabled-sensors bits, which are what gets written to a device,
	 * are left as they were.
	 */
	@Override
	public void handleSpecCasesAfterSensorMapUpdateFromEnabledSensors() {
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

	/** 25 Hz, or 200 Hz from FW 2.02.000 when PPG_SR is 0b010 or above */
	@Override
	public double getSamplingRateFreq() {
		if(isSampleCountInBlock() && getPpgSrConfigValue()>=PPG_SR_FOR_200_HZ) {
			return RATE_HZ_FAST;
		}
		return RATE_HZ_DEFAULT;
	}

	/** The most samples one block can hold at the current rate */
	public int getMaxSamplesPerBlock() {
		return getSamplingRateFreq()==RATE_HZ_FAST? MAX_SAMPLES_PER_BLOCK_200_HZ:MAX_SAMPLES_PER_BLOCK;
	}

	/**
	 * Whether a block holds this channel's counts: from FW 2.02.000 only an
	 * enabled channel's, before it always all three.
	 */
	public boolean isChannelInBlock(int sensorId) {
		return !isSampleCountInBlock() || isSensorEnabled(sensorId);
	}

	/** Bytes one sample takes in a block: 3 for each channel it holds */
	public int getBytesPerSampleInBlock() {
		int bytesPerSample = 0;
		for(int sensorId:SENSOR_IDS_IN_BLOCK_ORDER) {
			if(isChannelInBlock(sensorId)) {
				bytesPerSample += BYTES_PER_CHANNEL;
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
	 * green), where a block holds green, IR, red.
	 *
	 * @param blockBytes the buffer holding the block
	 * @param sampleStartIndex where the sample starts in it
	 * @return 3 bytes for each enabled channel, in sensor map order
	 */
	public byte[] getSamplePacketFromBlock(byte[] blockBytes, int sampleStartIndex) {
		Map<Integer, Integer> offsetInSample = new HashMap<Integer, Integer>();
		int offset = 0;
		for(int sensorId:SENSOR_IDS_IN_BLOCK_ORDER) {
			if(isChannelInBlock(sensorId)) {
				offsetInSample.put(sensorId, offset);
				offset += BYTES_PER_CHANNEL;
			}
		}

		ByteArrayOutputStream packet = new ByteArrayOutputStream();
		for(Entry<Integer, SensorDetails> entry:mSensorMap.entrySet()) {
			Integer channelOffset = offsetInSample.get(entry.getKey());
			if(channelOffset!=null && entry.getValue().isEnabled()) {
				packet.write(blockBytes, sampleStartIndex + channelOffset, BYTES_PER_CHANNEL);
			}
		}
		return packet.toByteArray();
	}

}
