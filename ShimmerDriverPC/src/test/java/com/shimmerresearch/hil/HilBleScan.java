package com.shimmerresearch.hil;

import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import com.shimmerresearch.driver.ble.nativeble.BleCentral;
import com.shimmerresearch.driver.ble.nativeble.BleScanListener;
import com.shimmerresearch.driver.ble.nativeble.BleScanResult;
import com.shimmerresearch.driver.ble.nativeble.NativeBleException;

/**
 * Finds a unit for a connect over native BLE (hil.transport=ble): the native library connects only
 * to a device a scan has seen, and a scan result is good for one connection, so every connect
 * scans again. Consensys does the same (ShimmerBluetoothManagerPc.scanFor in Shimmer-Advance-API).
 * <p>
 * A unit is told by its MAC where the scan gives one (Windows) and by its advertised name where
 * the platform hides it (macOS). Either way the result needs a name, because the name picks the
 * BLE profile.
 */
final class HilBleScan {

	private HilBleScan() {
	}

	/** 12 hex digits, upper case, from a MAC in any form; empty when it does not hold 12. */
	static String macId(String mac) {
		if (mac == null) {
			return "";
		}
		String hex = mac.replaceAll("[^0-9A-Fa-f]", "");
		return hex.length() == 12 ? hex.toUpperCase(Locale.ROOT) : "";
	}

	/**
	 * The name a Shimmer3R advertises over BLE, e.g. "Shimmer3R-2F31-BLE" for a MAC ending 2F31,
	 * or empty for any other type: a Shimmer3's BLE name does not follow from its MAC, so its rig
	 * entry gives it (bleName).
	 */
	static String defaultBleName(String type, String mac) {
		String id = macId(mac);
		return "Shimmer3R".equals(type) && !id.isEmpty() ? "Shimmer3R-" + id.substring(8) + "-BLE" : "";
	}

	/**
	 * @param macId   the unit's MAC as 12 hex digits, or empty
	 * @param bleName the name the unit advertises, or empty
	 */
	static boolean matches(BleScanResult found, String macId, String bleName) {
		if (found.getName().isEmpty()) {
			return false;
		}
		if (!found.getMacId().isEmpty()) {
			return !macId.isEmpty() && macId.equals(found.getMacId());
		}
		return !bleName.isEmpty() && bleName.equals(found.getName());
	}

	/**
	 * Scans until the unit is seen in this scan, or the time is up.
	 *
	 * @return the scan result to connect with, or null when the unit was not seen
	 * @throws NativeBleException when the scan cannot start, e.g. there is no Bluetooth adapter
	 */
	static BleScanResult find(BleCentral central, String macId, String bleName, long timeoutMs)
			throws NativeBleException, InterruptedException {
		AtomicReference<BleScanResult> found = new AtomicReference<>();
		CountDownLatch seen = new CountDownLatch(1);
		BleScanListener listener = device -> {
			if (matches(device, macId, bleName) && found.compareAndSet(null, device)) {
				seen.countDown();
			}
		};
		central.addScanListener(listener);
		try {
			central.startScan();
			try {
				seen.await(timeoutMs, TimeUnit.MILLISECONDS);
			} finally {
				central.stopScan();
			}
		} finally {
			central.removeScanListener(listener);
		}
		return found.get();
	}
}
