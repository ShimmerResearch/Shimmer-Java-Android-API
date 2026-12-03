package com.shimmerresearch.verisense.communication;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

import com.shimmerresearch.driverUtilities.ShimmerVerDetails.FW_ID;
import com.shimmerresearch.driverUtilities.ShimmerVerObject;
import com.shimmerresearch.exceptions.ShimmerException;
import com.shimmerresearch.verisense.VerisenseDevice;
import com.shimmerresearch.verisense.communication.VerisenseMessage.VERISENSE_PROPERTY;
import com.shimmerresearch.verisense.communication.payloads.AbstractPayload;
import com.shimmerresearch.verisense.communication.payloads.OperationalConfigPayload.OP_CONFIG_BIT_MASK;
import com.shimmerresearch.verisense.communication.payloads.OperationalConfigPayload.OP_CONFIG_BYTE_INDEX;

/**
 * DEV-1096: firmware before V2.01.003 loses USB with Bluetooth off, so an
 * operational config write keeps Bluetooth on for it. The same guard as the C#
 * API's (Shimmer-C-API#207) and ASM_BaseStation's (#463).
 */
public class API_00052_VerisenseBluetoothOffGuardTest {

	private static final int OP_CONFIG_LENGTH = 72;

	// ---------------------------------------------------------------- the rule

	@Test
	public void bluetoothOffIsSupportedFromV2_01_003() {
		assertFalse(VerisenseDevice.isBluetoothOffSupported(null));
		assertFalse(VerisenseDevice.isBluetoothOffSupported(fw(1, 2, 87)));
		assertFalse(VerisenseDevice.isBluetoothOffSupported(fw(2, 0, 7)));
		assertFalse(VerisenseDevice.isBluetoothOffSupported(fw(2, 1, 2)));
		assertTrue(VerisenseDevice.isBluetoothOffSupported(fw(2, 1, 3)));
		assertTrue(VerisenseDevice.isBluetoothOffSupported(fw(2, 2, 0)));
		assertTrue(VerisenseDevice.isBluetoothOffSupported(fw(3, 0, 0)));
	}

	@Test
	public void anErasedOrUnknownVersionDoesNotSupportBluetoothOff() {
		// ProductionConfigPayload parses the major byte as signed, so an erased 0xFF arrives as -1
		assertFalse(VerisenseDevice.isBluetoothOffSupported(fw(-1, -1, 65535)));
		assertFalse(VerisenseDevice.isBluetoothOffSupported(fw(255, 255, 65535)));
		assertFalse(VerisenseDevice.isBluetoothOffSupported(new ShimmerVerObject()));
	}

	@Test
	public void theGuardSetsBluetoothBackOnForOldFirmwareOnly() {
		byte[] opConfig = opConfig(false);
		assertTrue(VerisenseDevice.enforceBluetoothOffFirmwareGuard(opConfig, fw(2, 1, 2)));
		assertTrue(isBluetoothOn(opConfig));

		opConfig = opConfig(false);
		assertTrue(VerisenseDevice.enforceBluetoothOffFirmwareGuard(opConfig, null));
		assertTrue(isBluetoothOn(opConfig));

		opConfig = opConfig(false);
		assertFalse(VerisenseDevice.enforceBluetoothOffFirmwareGuard(opConfig, fw(2, 1, 3)));
		assertFalse(isBluetoothOn(opConfig));
	}

	@Test
	public void theGuardChangesNothingElse() {
		byte[] opConfig = opConfig(false);
		byte[] expected = opConfig.clone();
		expected[OP_CONFIG_BYTE_INDEX.GEN_CFG_0] |= OP_CONFIG_BIT_MASK.BLUETOOTH_ENABLED;
		VerisenseDevice.enforceBluetoothOffFirmwareGuard(opConfig, fw(2, 0, 7));
		assertArrayEquals(expected, opConfig);
	}

	@Test
	public void theGuardLeavesBluetoothOnAndShortInputAlone() {
		byte[] opConfig = opConfig(true);
		byte[] before = opConfig.clone();
		assertFalse(VerisenseDevice.enforceBluetoothOffFirmwareGuard(opConfig, fw(2, 1, 2)));
		assertArrayEquals(before, opConfig);

		assertFalse(VerisenseDevice.enforceBluetoothOffFirmwareGuard(null, fw(2, 1, 2)));
		assertFalse(VerisenseDevice.enforceBluetoothOffFirmwareGuard(new byte[] {AbstractPayload.VALID_CONFIG_BYTE}, fw(2, 1, 2)));
	}

	// ------------------------------------------- writes through the protocol class

	@Test
	public void oldFirmwareGetsBluetoothOnAndTheCallersArrayIsUnchanged() throws ShimmerException {
		FakeVerisenseRadio radio = new FakeVerisenseRadio(prodConfigPayload(2, 1, 2));
		VerisenseProtocolByteCommunication protocol = new VerisenseProtocolByteCommunication(radio);
		protocol.readProductionConfig();

		byte[] opConfig = opConfig(false);
		byte[] callersCopy = opConfig.clone();
		protocol.writeOperationalConfig(opConfig);

		byte[] written = radio.lastOpConfigWritten();
		assertTrue("Bluetooth must be kept on for V2.01.002", isBluetoothOn(written));
		assertArrayEquals("caller's array must not change", callersCopy, opConfig);
		assertEquals(1, radio.countOf(VERISENSE_PROPERTY.CONFIG_PROD.readByte()));
	}

	@Test
	public void newFirmwareGetsBluetoothOff() throws ShimmerException {
		FakeVerisenseRadio radio = new FakeVerisenseRadio(prodConfigPayload(2, 1, 3));
		VerisenseProtocolByteCommunication protocol = new VerisenseProtocolByteCommunication(radio);
		protocol.readProductionConfig();

		protocol.writeOperationalConfig(opConfig(false));

		assertFalse("V2.01.003 can run with Bluetooth off", isBluetoothOn(radio.lastOpConfigWritten()));
	}

	@Test
	public void withNoVersionKnownTheProductionConfigIsReadFirst_new() throws ShimmerException {
		FakeVerisenseRadio radio = new FakeVerisenseRadio(prodConfigPayload(2, 1, 3));
		VerisenseProtocolByteCommunication protocol = new VerisenseProtocolByteCommunication(radio);

		protocol.writeOperationalConfig(opConfig(false));

		assertEquals(1, radio.countOf(VERISENSE_PROPERTY.CONFIG_PROD.readByte()));
		assertEquals("the production config is read before the write",
				VERISENSE_PROPERTY.CONFIG_PROD.readByte(), radio.commandsSent().get(0).byteValue());
		assertFalse(isBluetoothOn(radio.lastOpConfigWritten()));
	}

	@Test
	public void withNoVersionKnownTheProductionConfigIsReadFirst_old() throws ShimmerException {
		FakeVerisenseRadio radio = new FakeVerisenseRadio(prodConfigPayload(2, 1, 2));
		VerisenseProtocolByteCommunication protocol = new VerisenseProtocolByteCommunication(radio);

		protocol.writeOperationalConfig(opConfig(false));

		assertEquals(1, radio.countOf(VERISENSE_PROPERTY.CONFIG_PROD.readByte()));
		assertTrue(isBluetoothOn(radio.lastOpConfigWritten()));
	}

	@Test
	public void aWriteThatKeepsBluetoothOnReadsNothingFirst() throws ShimmerException {
		FakeVerisenseRadio radio = new FakeVerisenseRadio(prodConfigPayload(2, 1, 2));
		VerisenseProtocolByteCommunication protocol = new VerisenseProtocolByteCommunication(radio);

		byte[] opConfig = opConfig(true);
		protocol.writeOperationalConfig(opConfig);

		assertEquals(0, radio.countOf(VERISENSE_PROPERTY.CONFIG_PROD.readByte()));
		assertArrayEquals(opConfig, radio.lastOpConfigWritten());
	}

	@Test
	public void anErasedProductionConfigKeepsBluetoothOn() throws ShimmerException {
		byte[] erased = new byte[13];
		java.util.Arrays.fill(erased, (byte) 0xFF);
		FakeVerisenseRadio radio = new FakeVerisenseRadio(erased);
		VerisenseProtocolByteCommunication protocol = new VerisenseProtocolByteCommunication(radio);

		protocol.writeOperationalConfig(opConfig(false));

		assertTrue(isBluetoothOn(radio.lastOpConfigWritten()));
	}

	@Test
	public void anUnansweredProductionConfigReadKeepsBluetoothOn() throws ShimmerException {
		FakeVerisenseRadio radio = new FakeVerisenseRadio(null);
		VerisenseProtocolByteCommunication protocol = new VerisenseProtocolByteCommunication(radio);

		protocol.writeOperationalConfig(opConfig(false));

		assertEquals(1, radio.countOf(VERISENSE_PROPERTY.CONFIG_PROD.readByte()));
		assertTrue(isBluetoothOn(radio.lastOpConfigWritten()));
	}

	// ---------------------------------------------------------------- helpers

	private static ShimmerVerObject fw(int major, int minor, int internal) {
		return new ShimmerVerObject(FW_ID.VERISENSE, major, minor, internal);
	}

	/** A 72-byte operational config with only the header and the Bluetooth bit set as asked */
	private static byte[] opConfig(boolean bluetoothOn) {
		byte[] opConfig = new byte[OP_CONFIG_LENGTH];
		opConfig[0] = AbstractPayload.VALID_CONFIG_BYTE;
		// USB on and the device enabled, so the byte differs from the Bluetooth bit alone
		opConfig[OP_CONFIG_BYTE_INDEX.GEN_CFG_0] = (byte) (OP_CONFIG_BIT_MASK.USB_ENABLED | OP_CONFIG_BIT_MASK.DEVICE_ENABLED);
		if (bluetoothOn) {
			opConfig[OP_CONFIG_BYTE_INDEX.GEN_CFG_0] |= OP_CONFIG_BIT_MASK.BLUETOOTH_ENABLED;
		}
		for (int i = OP_CONFIG_BYTE_INDEX.GEN_CFG_0 + 1; i < opConfig.length; i++) {
			opConfig[i] = (byte) i;
		}
		return opConfig;
	}

	private static boolean isBluetoothOn(byte[] opConfig) {
		assertNotNull("no operational config was written", opConfig);
		return (opConfig[OP_CONFIG_BYTE_INDEX.GEN_CFG_0] & OP_CONFIG_BIT_MASK.BLUETOOTH_ENABLED) != 0;
	}

	/** A production config payload: header, 6-byte ID, HW 68.9, then the firmware version */
	private static byte[] prodConfigPayload(int major, int minor, int internal) {
		return new byte[] {AbstractPayload.VALID_CONFIG_BYTE,
				(byte) 0x98, 0x58, 0x01, 0x26, 0x09, 0x18,
				68, 9,
				(byte) major, (byte) minor, (byte) (internal & 0xFF), (byte) ((internal >> 8) & 0xFF)};
	}

	/**
	 * A sensor that answers a production config read with the payload it was
	 * given (or not at all when that is null) and ACKs an operational config
	 * write. It answers from another thread, after the protocol class has
	 * started waiting, as a real link does.
	 */
	private static class FakeVerisenseRadio extends AbstractByteCommunication {

		private final byte[] prodConfigPayload;
		private final List<byte[]> packetsSent = Collections.synchronizedList(new ArrayList<byte[]>());

		FakeVerisenseRadio(byte[] prodConfigPayload) {
			this.prodConfigPayload = prodConfigPayload;
		}

		@Override
		public void writeBytes(byte[] bytes) {
			packetsSent.add(bytes.clone());
			byte command = bytes[0];
			if (command == VERISENSE_PROPERTY.CONFIG_PROD.readByte() && prodConfigPayload != null) {
				answerLater(packet(VERISENSE_PROPERTY.CONFIG_PROD.responseByte(), prodConfigPayload));
			} else if (command == VERISENSE_PROPERTY.CONFIG_OPER.writeByte()) {
				answerLater(packet(VERISENSE_PROPERTY.CONFIG_OPER.ackByte(), new byte[0]));
			}
		}

		private void answerLater(final byte[] reply) {
			Thread t = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						Thread.sleep(20);
					} catch (InterruptedException e) {
						return;
					}
					mByteCommunicationListener.eventNewBytesReceived(reply);
				}
			});
			t.setDaemon(true);
			t.start();
		}

		private static byte[] packet(byte command, byte[] payload) {
			byte[] packet = new byte[3 + payload.length];
			packet[0] = command;
			packet[1] = (byte) (payload.length & 0xFF);
			packet[2] = (byte) ((payload.length >> 8) & 0xFF);
			System.arraycopy(payload, 0, packet, 3, payload.length);
			return packet;
		}

		List<Byte> commandsSent() {
			List<Byte> commands = new ArrayList<Byte>();
			synchronized (packetsSent) {
				for (byte[] p : packetsSent) {
					commands.add(p[0]);
				}
			}
			return commands;
		}

		int countOf(byte command) {
			return Collections.frequency(commandsSent(), command);
		}

		byte[] lastOpConfigWritten() {
			byte[] last = null;
			synchronized (packetsSent) {
				for (byte[] p : packetsSent) {
					if (p[0] == VERISENSE_PROPERTY.CONFIG_OPER.writeByte()) {
						last = new byte[p.length - 3];
						System.arraycopy(p, 3, last, 0, last.length);
					}
				}
			}
			return last;
		}

		@Override
		public void connect() throws ShimmerException {
		}

		@Override
		public void disconnect() throws ShimmerException {
		}

		@Override
		public void stop() {
		}

		@Override
		public String getUuid() {
			return "fake";
		}
	}
}
