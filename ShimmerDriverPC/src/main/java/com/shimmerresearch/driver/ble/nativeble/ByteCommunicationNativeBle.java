package com.shimmerresearch.driver.ble.nativeble;

import com.shimmerresearch.bluetooth.ShimmerBluetooth.BT_CRC_MODE;
import com.shimmerresearch.driver.ShimmerObject;
import com.shimmerresearch.driverUtilities.UtilShimmer;
import com.shimmerresearch.shimmer3.communication.ByteCommunication;
import com.shimmerresearch.verisense.communication.ByteCommunicationListener;

import jssc.SerialPortException;
import jssc.SerialPortTimeoutException;

/**
 * A Shimmer3 or Shimmer3R over BLE through the in-process native library (shimmerble/), as the
 * {@link ByteCommunication} that ShimmerPC talks through in place of its COM port
 * (ByteCommunicationJSSC). The device object, its protocol and its state are the same whichever
 * way the bytes travel (DEV-1504).
 * <p>
 * Failures are reported as jssc exceptions, which is the interface's contract, so ShimmerPC
 * handles a dropped BLE link as it handles a dropped COM port: a {@link SerialPortException} from
 * {@link #getInputBufferBytesCount()}, {@link #readBytes(int, int)} or {@link #writeBytes(byte[])}
 * means the connection is lost.
 * <p>
 * The device must have been seen by a {@link BleCentral} scan before {@link #openPort()}: on
 * Windows and macOS the native library cannot connect to a device it has not seen advertising.
 */
public class ByteCommunicationNativeBle implements ByteCommunication {

	/** Kept well inside ShimmerPC's 20 s connecting timeout, which also covers the handshake. */
	public static final int CONNECT_TIMEOUT_MS = 15000;
	/** How long to listen for a stream already running, and the step while waiting for one to stop. */
	private static final int STREAM_CHECK_MS = 300;
	private static final int STREAM_STOP_TIMEOUT_MS = 3000;
	private static final int INITIAL_BUFFER_SIZE = 4096;

	/**
	 * On macOS, how long the link must have carried no writes before a command that makes the device
	 * busy may go: a stream start, or a logging start (DEV-1622). Needed until the Shimmer3R's
	 * Bluetooth module answers a read while it is busy; no firmware change is planned for it.
	 * <p>
	 * Some seconds after each connection, macOS reads the device's GAP Device Name by itself. While
	 * streaming at 256 Hz, the Shimmer3R leaves that read unanswered about half the time; macOS then
	 * holds every later write, the stop included, and drops the link 30 s later. A logging start was
	 * once seen to hang the link the same way, during SD tests; made straight after the connection,
	 * as Consensys does, it has not (6 of 6, on released and test firmware), but it is held too, for
	 * the cost of one wait. An idle device answers the read every time, and macOS reads once per
	 * link: seen over one link of nearly 7 minutes. PacketLogger
	 * captures (DEV-1622) show macOS sending the read once the app has written nothing for about
	 * 1.1 s, on a tick about 1.05 s apart: always 1.10-2.06 s after the last write of the handshake.
	 * So once the link has gone this long without a write, the read has been sent and answered
	 * while the device was idle, and a stream can start safely.
	 * <p>
	 * The driver starts its ACK timer (5 s when not streaming) before it writes, so this wait,
	 * never longer than this value, leaves the ACK enough time.
	 * <p>
	 * The cases match shimmer-host-core's rule for the same fault: a Shimmer3R's start waits for
	 * the quiet spell, nothing waits once the link has had one, a Shimmer3 never waits (its module
	 * answers the read), and a start held when the link drops is never written. One difference is
	 * deliberate: host-core holds the link's first command, whatever it is, because its protocol
	 * layer knows when the handshake ends; this transport sees only bytes, so it holds the commands
	 * that make the device busy instead. Any other command goes at once and restarts the quiet
	 * count, so a later start still waits for a quiet spell, and the device is idle when macOS reads.
	 */
	static final int MACOS_STREAM_START_SETTLE_MS = 2500;
	private static final boolean IS_MACOS = System.getProperty("os.name", "").toLowerCase().startsWith("mac");

	private final String mDeviceId;
	private final String mDeviceName;
	/** Null for the shared {@link BleCentral#getDefault()}; tests pass one over a fake radio. */
	private final BleCentral mCentralToUse;
	private final UtilShimmer mUtil = new UtilShimmer(getClass().getSimpleName(), true);

	private BleCentral mCentral;
	/** The profile the device's name selected, set by {@link #openPort()}. */
	private volatile BleUartProfile mProfile;
	private volatile long mHandle = 0;
	private volatile boolean mIsOpened = false;
	/** Set when the link drops while open; reads, writes and byte counts then fail. */
	private volatile String mLinkLostReason = null;

	/** Received bytes not yet read: a growable ring buffer, guarded by mLock. */
	private final Object mLock = new Object();
	private byte[] mBuffer = new byte[INITIAL_BUFFER_SIZE];
	private int mStart = 0;
	private int mCount = 0;

	/** See {@link #MACOS_STREAM_START_SETTLE_MS}; 0 turns the wait off, as on Windows. */
	private int mStreamStartSettleMs = IS_MACOS ? MACOS_STREAM_START_SETTLE_MS : 0;
	/** When the link came up or was last written to (System.nanoTime()), guarded by mWriteLock. */
	private long mLastWriteNanos;
	/** Whether the link has gone mStreamStartSettleMs without a write since it came up. */
	private boolean mSettled;
	private final Object mWriteLock = new Object();

	/** @param device a scan result for the device */
	public ByteCommunicationNativeBle(BleScanResult device) {
		this(device.getId(), device.getName(), null);
	}

	/**
	 * @param deviceId   the scan result's ID ({@link BleScanResult#getId()})
	 * @param deviceName the advertised name ({@link BleScanResult#getName()}), which selects the BLE profile
	 * @param central    the central to connect through, or null for {@link BleCentral#getDefault()}
	 */
	public ByteCommunicationNativeBle(String deviceId, String deviceName, BleCentral central) {
		mDeviceId = deviceId;
		mDeviceName = deviceName;
		mCentralToUse = central;
	}

	public String getDeviceName() {
		return mDeviceName;
	}

	/** For tests: sets the stream-start wait, which otherwise depends on the OS. */
	void setStreamStartSettleMs(int ms) {
		mStreamStartSettleMs = ms;
	}

	/** The negotiated ATT MTU, or 0 when not connected. */
	public int getMtu() {
		long handle = mHandle;
		if (handle == 0 || mCentral == null) {
			return 0;
		}
		try {
			return mCentral.mtu(handle);
		} catch (NativeBleException e) {
			return 0;
		}
	}

	@Override
	public boolean openPort() throws SerialPortException {
		BleUartProfile profile = BleUartProfile.fromDeviceName(mDeviceName);
		if (profile == null || !profile.isShimmer3Family()) {
			throw new SerialPortException(mDeviceName, "openPort()", "not a Shimmer3 or Shimmer3R BLE name");
		}
		clearBuffer();
		mLinkLostReason = null;
		try {
			mProfile = profile;
			mCentral = mCentralToUse!=null ? mCentralToUse : BleCentral.getDefault();
			mHandle = mCentral.connect(mDeviceId, profile, CONNECT_TIMEOUT_MS, new LinkListener());
			synchronized (mWriteLock) {
				mLastWriteNanos = System.nanoTime();
				mSettled = false;
			}
			mIsOpened = true;
			mUtil.consolePrintLn("BLE connected to " + mDeviceName + " as " + profile.label + ", MTU " + getMtu());
			stopStreamLeftRunning();
			return true;
		} catch (NativeBleException e) {
			closePort();
			throw new SerialPortException(mDeviceName, "openPort()", e.getMessage());
		}
	}

	/**
	 * If the device is already streaming, stops it before the driver's handshake, which cannot run
	 * over a stream. This happens after a crash: Windows keeps the BLE link open when the process
	 * that owned it is killed, and the device keeps streaming into it until another process takes
	 * the link over. A COM port has no such case: closing it ends the Bluetooth Classic link.
	 * <p>
	 * Such a device also keeps the checksum mode its earlier session set, until it is
	 * disconnected, while the handshake expects checksums off; so they are turned off here too.
	 * Firmware too old for checksums cannot have them on, and does not ACK the command.
	 */
	private void stopStreamLeftRunning() throws NativeBleException {
		sleep(STREAM_CHECK_MS);
		if (bufferedCount() == 0) {
			return;
		}
		mUtil.consolePrintLn("BLE: " + mDeviceName + " is already streaming (link left open by an earlier session); stopping it");
		send(mHandle, new byte[] { ShimmerObject.STOP_STREAMING_COMMAND });
		long deadline = System.currentTimeMillis() + STREAM_STOP_TIMEOUT_MS;
		int before;
		do {
			before = bufferedCount();
			sleep(STREAM_CHECK_MS);
		} while (bufferedCount() != before && System.currentTimeMillis() < deadline);
		send(mHandle, new byte[] { ShimmerObject.SET_CRC_COMMAND, (byte) BT_CRC_MODE.OFF.ordinal() });
		sleep(STREAM_CHECK_MS);
		// Discard the stream's tail and both commands' ACKs; the handshake starts clean.
		clearBuffer();
	}

	@Override
	public boolean isOpened() {
		return mIsOpened;
	}

	@Override
	public boolean closePort() {
		mIsOpened = false;
		long handle = mHandle;
		mHandle = 0;
		if (handle != 0 && mCentral != null) {
			try {
				mCentral.disconnect(handle);
			} catch (NativeBleException e) {
				mUtil.consolePrintLn("BLE disconnect from " + mDeviceName + ": " + e.getMessage());
			}
		}
		clearBuffer();
		return true;
	}

	@Override
	public int getInputBufferBytesCount() throws SerialPortException {
		throwIfLinkLost("getInputBufferBytesCount()");
		return bufferedCount();
	}

	/** Waits up to timeout ms for byteCount bytes, as jssc does; on a timeout, none are taken. */
	@Override
	public byte[] readBytes(int byteCount, int timeout) throws SerialPortTimeoutException, SerialPortException {
		long deadline = System.currentTimeMillis() + timeout;
		synchronized (mLock) {
			while (mCount < byteCount) {
				throwIfLinkLost("readBytes()");
				long wait = deadline - System.currentTimeMillis();
				if (wait <= 0) {
					throw new SerialPortTimeoutException(mDeviceName, "readBytes()", timeout);
				}
				try {
					mLock.wait(wait);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					throw new SerialPortException(mDeviceName, "readBytes()", "interrupted");
				}
			}
			byte[] result = new byte[byteCount];
			for (int i = 0; i < byteCount; i++) {
				result[i] = mBuffer[(mStart + i) % mBuffer.length];
			}
			mStart = (mStart + byteCount) % mBuffer.length;
			mCount -= byteCount;
			return result;
		}
	}

	@Override
	public boolean writeBytes(byte[] buffer) throws SerialPortException {
		throwIfLinkLost("writeBytes()");
		long handle = mHandle;
		if (handle == 0 || mCentral == null) {
			throw new SerialPortException(mDeviceName, "writeBytes()", "port not opened");
		}
		if (mProfile == BleUartProfile.SHIMMER3R && makesTheDeviceBusy(buffer)) {
			waitForMacOsNameRead();
			// The link may have dropped, or the port closed, while the start was held: write nothing.
			throwIfLinkLost("writeBytes()");
			handle = mHandle;
			if (handle == 0) {
				throw new SerialPortException(mDeviceName, "writeBytes()", "port closed while the start was held");
			}
		}
		try {
			send(handle, buffer);
			return true;
		} catch (NativeBleException e) {
			throw new SerialPortException(mDeviceName, "writeBytes()", e.getMessage());
		}
	}

	/** Every write goes through here, so the quiet time that {@link #waitForMacOsNameRead()} counts is right. */
	private void send(long handle, byte[] data) throws NativeBleException {
		synchronized (mWriteLock) {
			noteQuietPeriod();
			mLastWriteNanos = System.nanoTime();
		}
		mCentral.write(handle, data);
	}

	/** Marks the link settled if it has gone the settle time without a write. Holds mWriteLock. */
	private void noteQuietPeriod() {
		if (!mSettled && System.nanoTime() - mLastWriteNanos >= mStreamStartSettleMs * 1000000L) {
			mSettled = true;
		}
	}

	/** A stream start (alone, or with logging) or a logging start: the commands after which the device is busy. */
	private static boolean makesTheDeviceBusy(byte[] buffer) {
		return buffer.length > 0
				&& (buffer[0] == ShimmerObject.START_STREAMING_COMMAND || buffer[0] == ShimmerObject.START_SDBT_COMMAND
						|| buffer[0] == ShimmerObject.START_LOGGING_ONLY_COMMAND);
	}

	/**
	 * On macOS (DEV-1622), holds a Shimmer3R's stream or logging start until the link has gone
	 * {@link #MACOS_STREAM_START_SETTLE_MS} without a write since it came up, so that macOS's own
	 * Device Name read is answered before the device is busy. Returns at once once that has happened,
	 * which it usually has: the user rarely starts within seconds of the handshake ending.
	 */
	private void waitForMacOsNameRead() {
		long waitMs;
		synchronized (mWriteLock) {
			noteQuietPeriod();
			if (mSettled) {
				return;
			}
			waitMs = mStreamStartSettleMs - (System.nanoTime() - mLastWriteNanos) / 1000000L;
		}
		mUtil.consolePrintLn("BLE: holding the start to " + mDeviceName + " " + waitMs
				+ " ms, until macOS has read the device name (DEV-1622)");
		sleep((int) Math.max(0, waitMs));
		synchronized (mWriteLock) {
			noteQuietPeriod();
		}
	}

	/** Nothing to set over BLE. */
	@Override
	public boolean setParams(int i, int j, int k, int l) {
		return true;
	}

	/** Drops the received bytes not yet read. */
	@Override
	public boolean purgePort(int i) {
		clearBuffer();
		return true;
	}

	@Override
	public void setByteCommunicationListener(ByteCommunicationListener byteCommListener) {
	}

	@Override
	public void removeRadioListenerList() {
	}

	private void throwIfLinkLost(String methodName) throws SerialPortException {
		String reason = mLinkLostReason;
		if (reason != null) {
			throw new SerialPortException(mDeviceName, methodName, "BLE link lost: " + reason);
		}
	}

	private int bufferedCount() {
		synchronized (mLock) {
			return mCount;
		}
	}

	private void clearBuffer() {
		synchronized (mLock) {
			mStart = 0;
			mCount = 0;
		}
	}

	private void append(byte[] data) {
		synchronized (mLock) {
			if (mCount + data.length > mBuffer.length) {
				int newLength = mBuffer.length;
				while (newLength < mCount + data.length) {
					newLength *= 2;
				}
				byte[] bigger = new byte[newLength];
				for (int i = 0; i < mCount; i++) {
					bigger[i] = mBuffer[(mStart + i) % mBuffer.length];
				}
				mBuffer = bigger;
				mStart = 0;
			}
			int end = (mStart + mCount) % mBuffer.length;
			for (byte b : data) {
				mBuffer[end] = b;
				end = (end + 1) % mBuffer.length;
			}
			mCount += data.length;
			mLock.notifyAll();
		}
	}

	private static void sleep(int ms) {
		try {
			Thread.sleep(ms);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	private class LinkListener implements BleConnectionListener {
		@Override
		public void onBytes(byte[] data) {
			append(data);
		}

		@Override
		public void onDisconnected(String reason) {
			mUtil.consolePrintLn("BLE link to " + mDeviceName + " lost: " + reason);
			mHandle = 0;
			if (mIsOpened) {
				mLinkLostReason = reason==null || reason.isEmpty() ? "disconnected" : reason;
			}
			synchronized (mLock) {
				mLock.notifyAll();
			}
		}
	}

}
