package com.shimmerresearch.driver.ble.nativeble;

/**
 * The BLE service each device family uses as a serial byte pipe: the host writes commands to one
 * characteristic and receives data as notifications on another (or the same one).
 * <p>
 * Shimmer3R: CA102 offers notify and write-without-response, CA101 indicate and write. The
 * firmware sends on whichever is subscribed, so both pairings work, but CA101's indications are
 * acknowledged one by one and so have less headroom; this uses CA102 for both directions. (The
 * gRPC BLE servers in Shimmer-C-API subscribe to CA101; the Android and Swift APIs to CA102.)
 * <p>
 * Shimmer3R writes go in pieces of at most {@link #SHIMMER3R_MAX_WRITE} bytes (DEV-1645).
 */
public enum BleUartProfile {

	SHIMMER3R("Shimmer3R",
			"65333333-a115-11e2-9e9a-0800200ca100",
			"65333333-a115-11e2-9e9a-0800200ca102",
			"65333333-a115-11e2-9e9a-0800200ca102",
			Constants.SHIMMER3R_MAX_WRITE),
	/** Microchip transparent UART, used by the Shimmer3 BLE radio. */
	SHIMMER3("Shimmer3",
			"49535343-fe7d-4ae5-8fa9-9fafd205e455",
			"49535343-8841-43f4-a8d4-ecbe34729bb3",
			"49535343-1e4d-4bd9-ba61-23c647249616",
			Integer.MAX_VALUE),
	/** Nordic UART Service. */
	VERISENSE("Verisense",
			"6e400001-b5a3-f393-e0a9-e50e24dcca9e",
			"6e400002-b5a3-f393-e0a9-e50e24dcca9e",
			"6e400003-b5a3-f393-e0a9-e50e24dcca9e",
			Integer.MAX_VALUE);

	/**
	 * The most bytes the host writes to a Shimmer3R's IF820 at once. Its module firmware
	 * v1.4.16.16, on every Shimmer3R shipped, never answers a single BLE write of 64 bytes or more
	 * (DEV-1645): a 132-byte SET_INFOMEM sent whole goes unACKed and that connection answers nothing
	 * more. On the bench, pieces of 20 to 63 bytes were ACKed every time and 64 bytes or more never,
	 * on CA102 written without response and on CA101 written with response alike. 20 is what one
	 * write carries at the smallest MTU, so every link takes it.
	 */
	public static final int SHIMMER3R_MAX_WRITE = Constants.SHIMMER3R_MAX_WRITE;

	/** An enum constant's initialiser cannot read the enum's own static fields. */
	private static final class Constants {
		static final int SHIMMER3R_MAX_WRITE = 20;
	}

	public final String label;
	public final String serviceUuid;
	/** The characteristic the host writes commands to. */
	public final String writeUuid;
	/** The characteristic the device sends data on. */
	public final String notifyUuid;
	/**
	 * The most bytes the device's module takes in one write; {@link Integer#MAX_VALUE} for no limit
	 * of its own. The native library also cuts each write to the link's MTU.
	 */
	public final int maxWrite;

	BleUartProfile(String label, String serviceUuid, String writeUuid, String notifyUuid, int maxWrite) {
		this.label = label;
		this.serviceUuid = serviceUuid;
		this.writeUuid = writeUuid;
		this.notifyUuid = notifyUuid;
		this.maxWrite = maxWrite;
	}

	/**
	 * Picks the profile from an advertised name such as "Shimmer3R-2F31-BLE", or returns null if
	 * the name is not a known device family.
	 */
	public static BleUartProfile fromDeviceName(String name) {
		if (name == null) {
			return null;
		}
		// Shimmer3R first: "Shimmer3R" also contains "Shimmer".
		if (name.contains("Shimmer3R")) {
			return SHIMMER3R;
		}
		if (name.contains("Verisense")) {
			return VERISENSE;
		}
		if (name.contains("Shimmer")) {
			return SHIMMER3;
		}
		return null;
	}

	/** True for the families {@link ByteCommunicationNativeBle} carries (Shimmer3 and Shimmer3R). */
	public boolean isShimmer3Family() {
		return this == SHIMMER3 || this == SHIMMER3R;
	}
}
