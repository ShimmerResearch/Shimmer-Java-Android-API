package com.shimmerresearch.driver.ble.nativeble;

import java.io.ByteArrayOutputStream;
import java.util.Locale;

import com.shimmerresearch.driver.ShimmerObject;

/**
 * Reads a Shimmer3 or Shimmer3R's MAC address over BLE, for a unit that a scan found but whose
 * address the platform hides (macOS gives a CoreBluetooth UUID in its place, DEV-1853).
 * <p>
 * The firmware keeps the address in its configuration bytes (InfoMem), 6 bytes at
 * {@link #MAC_ID_ADDRESS}: {@code NV_MAC_ADDRESS} in log-and-stream-common's shimmer_config.h, and
 * {@code idxMacAddress} in ConfigByteLayoutShimmer3. This connects, reads those 6 bytes and
 * disconnects. It writes nothing to the unit.
 */
public final class BleMacIdReader {

	/** Where the configuration bytes hold the MAC address, in both Shimmer3 and Shimmer3R firmware */
	public static final int MAC_ID_ADDRESS = 128 + 96;
	public static final int MAC_ID_LENGTH = 6;

	private BleMacIdReader() {
	}

	/** The command that reads the MAC address: the opcode, the length, then the address, low byte first */
	static byte[] command() {
		return new byte[] { ShimmerObject.GET_INFOMEM_COMMAND, (byte) MAC_ID_LENGTH,
				(byte) (MAC_ID_ADDRESS & 0xFF), (byte) ((MAC_ID_ADDRESS >> 8) & 0xFF) };
	}

	/**
	 * The MAC address in what the unit has sent so far, as 12 hex digits, e.g. "D726AE4CB26C".
	 * The reply is the ACK, the response code, the length and the 6 bytes; anything before or
	 * after it is passed over, such as a status the unit sends by itself or a link CRC.
	 *
	 * @return null while the whole reply has not arrived
	 */
	static String macIdIn(byte[] received) {
		for (int i = 0; i + 3 + MAC_ID_LENGTH <= received.length; i++) {
			if (received[i] == ShimmerObject.ACK_COMMAND_PROCESSED && received[i + 1] == ShimmerObject.INFOMEM_RESPONSE
					&& received[i + 2] == MAC_ID_LENGTH) {
				StringBuilder macId = new StringBuilder();
				for (int b = 0; b < MAC_ID_LENGTH; b++) {
					macId.append(String.format(Locale.ROOT, "%02X", received[i + 3 + b] & 0xFF));
				}
				return macId.toString();
			}
		}
		return null;
	}

	/** False for the address a unit holds when it has none of its own: all 0x00 or all 0xFF */
	static boolean isMacIdSet(String macId) {
		return !macId.matches("(00){6}|(FF){6}");
	}

	/**
	 * Connects to a device a scan has just seen, reads its MAC address and disconnects. Blocks for
	 * up to {@code connectTimeoutMs + replyTimeoutMs}, so call it off the UI thread. The device
	 * must still be advertising: the native library connects only to a device it has seen in a
	 * scan since that device last disconnected.
	 *
	 * @return the MAC address as 12 hex digits, upper case, e.g. "D726AE4CB26C"
	 * @throws NativeBleException when the device's name is not a Shimmer3 or Shimmer3R BLE name,
	 *                            it cannot be connected, or it gives no address
	 */
	public static String readMacId(BleCentral central, BleScanResult device, int connectTimeoutMs, int replyTimeoutMs)
			throws NativeBleException {
		BleUartProfile profile = device.getProfile();
		if (profile == null || !profile.isShimmer3Family()) {
			throw new NativeBleException("\"" + device.getName() + "\" is not a Shimmer3 or Shimmer3R BLE name");
		}

		final ByteArrayOutputStream received = new ByteArrayOutputStream();
		final String[] lostLink = new String[1];
		long handle = central.connect(device.getId(), profile, connectTimeoutMs, new BleConnectionListener() {
			@Override
			public void onBytes(byte[] data) {
				synchronized (received) {
					received.write(data, 0, data.length);
					received.notifyAll();
				}
			}

			@Override
			public void onDisconnected(String reason) {
				synchronized (received) {
					lostLink[0] = reason == null ? "" : reason;
					received.notifyAll();
				}
			}
		});
		try {
			central.write(handle, command());
			long deadline = System.currentTimeMillis() + replyTimeoutMs;
			synchronized (received) {
				while (true) {
					String macId = macIdIn(received.toByteArray());
					if (macId != null) {
						if (!isMacIdSet(macId)) {
							throw new NativeBleException(device.getName() + " holds no MAC address in its configuration (" + macId + ")");
						}
						return macId;
					}
					if (lostLink[0] != null) {
						throw new NativeBleException("The link to " + device.getName() + " was lost before it gave its MAC address: " + lostLink[0]);
					}
					long left = deadline - System.currentTimeMillis();
					if (left <= 0) {
						throw new NativeBleException(device.getName() + " did not give its MAC address within " + replyTimeoutMs + " ms");
					}
					received.wait(left);
				}
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new NativeBleException("Interrupted while reading the MAC address of " + device.getName());
		} finally {
			try {
				central.disconnect(handle);
			} catch (NativeBleException e) {
				// Not thrown from here: it would replace the address just read, or the reason it was not
				System.err.println("BleMacIdReader: could not close the link to " + device.getName() + ": " + e.getMessage());
			}
		}
	}
}
