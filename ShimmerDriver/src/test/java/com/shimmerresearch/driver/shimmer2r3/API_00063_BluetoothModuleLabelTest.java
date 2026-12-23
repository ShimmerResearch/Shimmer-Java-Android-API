package com.shimmerresearch.driver.shimmer2r3;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;

import org.junit.Test;

import com.shimmerresearch.driver.shimmer2r3.BluetoothModuleVersionDetails.BT_MODULE_VERSION;

/**
 * DEV-1812: one label for the Bluetooth module in every app. LABELS is the
 * list shimmer-host-core's tests/logandstream/bluetooth_module.rs holds its
 * bluetooth_module_label to, with the same texts and labels: the RN banners
 * this class's table lists, the IF820 lines Shimmer3R units answer, and the
 * build name a LogAndStream v1.01.027 unit adds for an Infineon test build.
 * Where host-core gives no label (the firmware read nothing) this class gives
 * "".
 */
public class API_00063_BluetoothModuleLabelTest {

	private static final String[][] LABELS = {
		{"Ver 4.77 05/12/09 \r\n(c) Roving Networks", "RN41 v4.77"},
		{"Ver 4.77 RN-42 01/05/10 \r\n(c) Roving Networks", "RN42 v4.77"},
		{"Ver 6.15 04/26/2013\r\n(c) Roving Networks", "RN42 v6.15"},
		{"RN4678 V1.00.5 11/15/2016 (c)Microchip Technology Inc", "RN4678 v1.00.5"},
		{"RN4678 V1.11.00 6/1/2017 (c)Microchip Technology Inc", "RN4678 v1.11.0"},
		{"RN4678 V1.13.5 8/29/2018 (c)Microchip Technology Inc", "RN4678 v1.13.5"},
		{"RN4678 V1.22 12/08/2020 (c)Microchip Technology Inc   ", "RN4678 v1.22"},
		{"RN4678 V1.23 06/30/2021 (c)Microchip Technology Inc", "RN4678 v1.23"},
		{"CYW20820 app=v01.04.16.16, stack=0x00000000, protocol=0x0104, hardware=0xf1", "IF820 v1.4.16.16"},
		{"CYW20820 app=v01.04.18.18, stack=0x00000233, protocol=0x0104, hardware=0x50", "IF820 v1.4.18.18"},
		{"CYW20820 app=v01.04.18.18, stack=0x00000233, protocol=0x0104, hardware=0x50, build=test_249", "IF820 v1.4.18.18 test_249"},
		{"CYW20820 app=v01.04.19.19, stack=0x00000233, protocol=0x0104, hardware=0x50", "IF820 v1.4.19.19"},
		// No rule knows these: shown as they came, on one line
		{"RN4678 V1.24 01/10/2024 (c)Microchip Technology Inc", "RN4678 V1.24 01/10/2024 (c)Microchip Technology Inc"},
		{"IF820 V9.9\r\n(c)Someone", "IF820 V9.9 (c)Someone"},
		{"RN4678 V1.23\0\0\0\0\0\0\0\0", "RN4678 V1.23"},
		// The firmware had read nothing from its module
		{"", ""},
		{"\0\0\0\0", ""},
	};

	private static BluetoothModuleVersionDetails parsed(String text) {
		BluetoothModuleVersionDetails details = new BluetoothModuleVersionDetails();
		details.parseBtModuleVerBytes(text.getBytes(StandardCharsets.UTF_8));
		return details;
	}

	@Test
	public void everyModuleHasOneLabel() {
		for (String[] row : LABELS) {
			assertEquals(row[0], row[1], parsed(row[0]).getUserFriendlyName());
		}
	}

	/** The IF820 is named as the module, not its chip, and its version as Ezurio writes it. */
	@Test
	public void anIf820IsItsModelVersionAndBuild() {
		BluetoothModuleVersionDetails test249 = parsed("CYW20820 app=v01.04.18.18, stack=0x00000233, protocol=0x0104, hardware=0x50, build=test_249");
		assertEquals("1.4.18.18", test249.getIf820Version());
		assertEquals("test_249", test249.getIf820Build());
		// A test build is still the version it reports, for every rule that asks
		assertEquals(BT_MODULE_VERSION.VELA_IF820_V01_04_18_18, test249.mBtModuleVersionParsed);
		assertTrue(test249.isBtModuleVersionVelaIf820());

		BluetoothModuleVersionDetails release = parsed("CYW20820 app=v01.04.18.18, stack=0x00000233, protocol=0x0104, hardware=0x50");
		assertEquals("1.4.18.18", release.getIf820Version());
		assertNull(release.getIf820Build());

		BluetoothModuleVersionDetails rn4678 = parsed("RN4678 V1.23 06/30/2021 (c)Microchip Technology Inc");
		assertNull(rn4678.getIf820Version());
		assertNull(rn4678.getIf820Build());
	}

	/** A version field that isn't four numbers is no IF820 version. */
	@Test
	public void anIf820VersionIsFourNumbers() {
		assertNull(BluetoothModuleVersionDetails.parseIf820Version("CYW20820 app=v01.04.18.18."));
		assertNull(BluetoothModuleVersionDetails.parseIf820Version("CYW20820 app=v01.04.18"));
		assertNull(BluetoothModuleVersionDetails.parseIf820Version("CYW20820 app=v01.04.x8.18"));
		assertNull(BluetoothModuleVersionDetails.parseIf820Version("CYW20820 stack=0x00000233"));
		assertEquals("0.4.18.18", BluetoothModuleVersionDetails.parseIf820Version("CYW20820 app=v00.04.18.18"));
		assertNull(BluetoothModuleVersionDetails.parseIf820Build("CYW20820 app=v01.04.18.18, build="));
	}

	/**
	 * An IF820 line whose version the rule can't read is shown as it came, as
	 * any text no rule knows is and as shimmer-host-core shows it: its label is
	 * never taken from the table instead. The firmware always follows the
	 * version with ", stack=", so no unit sends these lines. The table still
	 * knows the version, for every rule that asks.
	 */
	@Test
	public void anIf820LineTheRuleCannotReadIsShownAsItCame() {
		String[][] rows = {
			{"CYW20820 app=v01.04.18.18\0\0\0\0", "CYW20820 app=v01.04.18.18"},
			{"CYW20820 app=v01.04.18.18\r\n", "CYW20820 app=v01.04.18.18"},
			{"CYW20820 app=v01.04.18.18.5, stack=0x00000233", "CYW20820 app=v01.04.18.18.5, stack=0x00000233"},
			// As a version the table doesn't list always was
			{"CYW20820 app=v01.04.19.19\0\0", "CYW20820 app=v01.04.19.19"},
		};
		for (String[] row : rows) {
			assertEquals(row[0], row[1], parsed(row[0]).getUserFriendlyName());
		}
		assertTrue(parsed("CYW20820 app=v01.04.18.18\0\0\0\0").isBtModuleVersionVelaIf820());

		// NULs or a line break after a whole line, or after a build's name, change nothing
		String line = "CYW20820 app=v01.04.18.18, stack=0x00000233, protocol=0x0104, hardware=0x50";
		assertEquals("IF820 v1.4.18.18", parsed(line + "\0\0\0\0").getUserFriendlyName());
		assertEquals("IF820 v1.4.18.18 test_249", parsed(line + ", build=test_249\0\0\0").getUserFriendlyName());
		assertEquals("IF820 v1.4.18.18 test_249", parsed(line + ", build=test_249\r\n").getUserFriendlyName());
		// Only spaces and line breaks is a module not read, as only NULs is
		assertEquals("", parsed("  \r\n ").getUserFriendlyName());
	}

	/**
	 * The first row that matches wins: an RN42's 4.77 banner is not an RN41's,
	 * though both begin "Ver 4.77".
	 */
	@Test
	public void anRn42On477IsNotAnRn41() {
		BluetoothModuleVersionDetails rn42 = parsed("Ver 4.77 RN-42 01/05/10 \r\n(c) Roving Networks");
		assertEquals(BT_MODULE_VERSION.RN42_VERSION_RESPONSE_V4_77, rn42.mBtModuleVersionParsed);
		assertTrue(rn42.isBtModuleVersionRn42());
		assertFalse(rn42.isBtModuleVersionRn41());

		BluetoothModuleVersionDetails rn41 = parsed("Ver 4.77 05/12/09 \r\n(c) Roving Networks");
		assertEquals(BT_MODULE_VERSION.RN41_VERSION_RESPONSE_V4_77, rn41.mBtModuleVersionParsed);
	}

	/** Only NULs, as a fixed buffer leaves them, is a module not read, as an empty text is. */
	@Test
	public void onlyNulsIsNotRead() {
		assertEquals(BT_MODULE_VERSION.NOT_READ, parsed("\0\0\0\0").mBtModuleVersionParsed);
		assertEquals(BT_MODULE_VERSION.NOT_READ, parsed("").mBtModuleVersionParsed);
		assertEquals(BT_MODULE_VERSION.UNKNOWN, parsed("IF820 V9.9\r\n(c)Someone").mBtModuleVersionParsed);
		assertFalse(parsed("\0\0\0\0").isBtModuleVersionKnown());
	}
}
