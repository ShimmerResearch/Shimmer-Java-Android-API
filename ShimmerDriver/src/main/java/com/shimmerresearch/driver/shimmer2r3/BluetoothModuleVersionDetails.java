package com.shimmerresearch.driver.shimmer2r3;

import java.io.Serializable;
import java.nio.charset.StandardCharsets;

/**
 * The Bluetooth module a Shimmer3 or Shimmer3R carries, from the text the
 * firmware read from it (GET_BT_VERSION_STR): an RN41's, RN42's or RN4678's
 * banner on a Shimmer3, and on a Shimmer3R a line the firmware writes from the
 * IF820's version record ({@code CYW20820 app=v01.04.18.18, stack=...}).
 *
 * <p>{@link #getUserFriendlyName()} is the module's label, the same in every
 * app (DEV-1812): {@code IF820 v1.4.18.18}, {@code IF820 v1.4.18.18 test_249}
 * for an Infineon test build, {@code RN4678 v1.23}. The name is the module's,
 * not its chip's (the IF820 is Ezurio's module around Infineon's CYW20820), and
 * the IF820's version is written as Ezurio writes it, without the firmware's
 * zero padding. shimmer-host-core's {@code bluetooth_module_label} gives the
 * same label for the same text; API_00063_BluetoothModuleLabelTest holds both
 * to one list.
 *
 * @author Mark Nolan
 *
 */
public class BluetoothModuleVersionDetails implements Serializable {

	private static final long serialVersionUID = -4602970064289358794L;

	public static enum BT_MODULE_VERSION {
		NOT_READ("", "", ""),

		RN41_VERSION_RESPONSE_V4_77("Ver 4.77 05/12/09 \r\n(c) Roving Networks", "Ver 4.77 05", "RN41 v4.77"),
		
		RN42_VERSION_RESPONSE_V4_77("Ver 4.77 RN-42 01/05/10 \r\n(c) Roving Networks", "Ver 4.77 RN-42", "RN42 v4.77"),
		RN42_VERSION_RESPONSE_V6_15("Ver 6.15 04/26/2013\r\n(c) Roving Networks", "Ver 6.15 04", "RN42 v6.15"),

		RN4678_VERSION_RESPONSE_V1_00_5("RN4678 V1.00.5 11/15/2016 (c)Microchip Technology Inc", "RN4678 V1.00.5 ", "RN4678 v1.00.5"),
		RN4678_VERSION_RESPONSE_V1_11_0("RN4678 V1.11.00 6/1/2017 (c)Microchip Technology Inc", "RN4678 V1.11.00 ", "RN4678 v1.11.0"),
		RN4678_VERSION_RESPONSE_V1_13_5("RN4678 V1.13.5 8/29/2018 (c)Microchip Technology Inc", "RN4678 V1.13.5 ", "RN4678 v1.13.5"),
		RN4678_VERSION_RESPONSE_V1_22_0("RN4678 V1.22 12/08/2020 (c)Microchip Technology Inc   ", "RN4678 V1.22 ", "RN4678 v1.22"),
		RN4678_VERSION_RESPONSE_V1_23_0("RN4678 V1.23 06/30/2021 (c)Microchip Technology Inc", "RN4678 V1.23 ", "RN4678 v1.23"),

		// An IF820's label is made from its text (getUserFriendlyName), which
		// adds a test build's name and never reads these; they are its public
		// releases' labels.
		VELA_IF820_V01_04_12_12("CYW20820 app=v01.04.12.12", "CYW20820 app=v01.04.12.12", "IF820 v1.4.12.12"),
		VELA_IF820_V01_04_16_16("CYW20820 app=v01.04.16.16", "CYW20820 app=v01.04.16.16", "IF820 v1.4.16.16"),
		VELA_IF820_V01_04_18_18("CYW20820 app=v01.04.18.18", "CYW20820 app=v01.04.18.18", "IF820 v1.4.18.18"),

		UNKNOWN("Unknown", "Unknown", "Unknown");

		public String btModuleVerStrFull = "";
		public String btModuleVerStrComparison = "";
		public String btModuleVerStrUserFriendly = "";

		BT_MODULE_VERSION(String btModuleVerStrExpected, String btModuleVerStrComparison, String btModuleVerStrUserFriendly) {
			this.btModuleVerStrFull = btModuleVerStrExpected;
			this.btModuleVerStrComparison = btModuleVerStrComparison;
			this.btModuleVerStrUserFriendly = btModuleVerStrUserFriendly;
		}
	}

	public BT_MODULE_VERSION mBtModuleVersionParsed = BT_MODULE_VERSION.NOT_READ;
	public String mBtModuleVersionReceived = mBtModuleVersionParsed.btModuleVerStrFull;

	public void parseBtModuleVerBytes(byte[] responseData) {
		mBtModuleVersionReceived = new String(responseData, StandardCharsets.UTF_8);
		
		mBtModuleVersionParsed = BT_MODULE_VERSION.UNKNOWN;
		for (BT_MODULE_VERSION btModuleVersion : BT_MODULE_VERSION.values()) {
			if(btModuleVersion == BT_MODULE_VERSION.NOT_READ) {
				// Nothing but the NULs a fixed buffer leaves: the firmware read nothing
				if(oneLine(mBtModuleVersionReceived).isEmpty()) {
					mBtModuleVersionParsed = BT_MODULE_VERSION.NOT_READ;
					break;
				}
			}
			else if(mBtModuleVersionReceived.contains(btModuleVersion.btModuleVerStrComparison)) {
				mBtModuleVersionParsed = btModuleVersion;
				break;
			}
		}
	}

	/**
	 * The module's label, as every app shows it: {@code IF820 v1.4.18.18},
	 * {@code IF820 v1.4.18.18 test_249} for an Infineon test build, or
	 * {@code RN4678 v1.23}. An IF820 is labelled from its text whatever its
	 * version, so a release this table doesn't list still reads as one. A text
	 * no rule knows is shown as it came, on one line: its line breaks and runs
	 * of spaces become one space, and NULs are dropped. So is an IF820 line
	 * whose version isn't four numbers ended by a comma, a space or the end of
	 * the text. Empty when the firmware read nothing from its module.
	 */
	public String getUserFriendlyName() {
		String if820Version = parseIf820Version(mBtModuleVersionReceived);
		if (if820Version != null) {
			String build = parseIf820Build(mBtModuleVersionReceived);
			return "IF820 v" + if820Version + (build == null ? "" : " " + build);
		}
		// An IF820's label comes only from the rule above. A line that rule
		// can't read is shown as it came, as shimmer-host-core shows it, even
		// when the table lists its version.
		if (mBtModuleVersionParsed == BT_MODULE_VERSION.UNKNOWN || isBtModuleVersionVelaIf820()) {
			return oneLine(mBtModuleVersionReceived);
		} else {
			return mBtModuleVersionParsed.btModuleVerStrUserFriendly;
		}
	}

	/** The IF820's version, "1.4.18.18"; null for any other module. */
	public String getIf820Version() {
		return parseIf820Version(mBtModuleVersionReceived);
	}

	/**
	 * The Infineon test build the IF820 runs, "test_249"; null for a public
	 * release and for any other module. Every build of one EZ-Serial version
	 * reports the same version, so this is the only thing that tells them apart.
	 * A Shimmer3R names it from LogAndStream v1.01.027; before that its module
	 * reads as a public release.
	 */
	public String getIf820Build() {
		return parseIf820Build(mBtModuleVersionReceived);
	}

	/**
	 * An IF820's version from a Shimmer3R's line
	 * ({@code CYW20820 app=v01.04.18.18, stack=...}, the fields printed
	 * {@code %02d}): "1.4.18.18". Null for any other text.
	 */
	public static String parseIf820Version(String text) {
		if (text == null) {
			return null;
		}
		int at = text.indexOf("CYW20820");
		if (at < 0) {
			return null;
		}
		int i = at + "CYW20820".length();
		while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
			i++;
		}
		if (!text.startsWith("app=v", i)) {
			return null;
		}
		i += "app=v".length();
		int end = i;
		while (end < text.length() && text.charAt(end) != ',' && text.charAt(end) != ' ') {
			end++;
		}
		String[] fields = text.substring(i, end).split("\\.", -1);
		if (fields.length != 4) {
			return null;
		}
		StringBuilder version = new StringBuilder();
		for (String field : fields) {
			if (field.isEmpty()) {
				return null;
			}
			for (int c = 0; c < field.length(); c++) {
				if (field.charAt(c) < '0' || field.charAt(c) > '9') {
					return null;
				}
			}
			String number = field.replaceFirst("^0+", "");
			if (version.length() > 0) {
				version.append('.');
			}
			version.append(number.isEmpty() ? "0" : number);
		}
		return version.toString();
	}

	/**
	 * An IF820's test build from a Shimmer3R's line ({@code ..., build=test_249}):
	 * "test_249". Null for a public release, which the firmware gives no name,
	 * and for any other text.
	 */
	public static String parseIf820Build(String text) {
		if (parseIf820Version(text) == null) {
			return null;
		}
		String rest = text.substring(text.indexOf("CYW20820"));
		int at = rest.indexOf(", build=");
		if (at < 0) {
			return null;
		}
		int start = at + ", build=".length();
		int end = start;
		while (end < rest.length()) {
			char c = rest.charAt(end);
			if (c == ',' || c == '\0' || Character.isWhitespace(c)) {
				break;
			}
			end++;
		}
		return end > start ? rest.substring(start, end) : null;
	}

	/** The text on one line: runs of whitespace become one space, NULs are dropped, and the ends are trimmed. */
	private static String oneLine(String text) {
		StringBuilder line = new StringBuilder();
		StringBuilder word = new StringBuilder();
		for (int i = 0; i <= text.length(); i++) {
			char c = i < text.length() ? text.charAt(i) : ' ';
			if (Character.isWhitespace(c) || c == '\0') {
				if (word.length() > 0) {
					if (line.length() > 0) {
						line.append(' ');
					}
					line.append(word);
					word.setLength(0);
				}
			} else {
				word.append(c);
			}
		}
		return line.toString();
	}

	public String getBtModuleVersionReceived() {
		return mBtModuleVersionReceived;
	}

	public boolean isBtModuleVersionKnown() {
		return mBtModuleVersionParsed != BT_MODULE_VERSION.UNKNOWN && mBtModuleVersionParsed != BT_MODULE_VERSION.NOT_READ;
	}
	
	public boolean isBtModuleVersionRn42() {
		return mBtModuleVersionParsed == BT_MODULE_VERSION.RN42_VERSION_RESPONSE_V4_77 ||
				mBtModuleVersionParsed == BT_MODULE_VERSION.RN42_VERSION_RESPONSE_V6_15;
	}
	
	public boolean isBtModuleVersionRn41() {
		return mBtModuleVersionParsed == BT_MODULE_VERSION.RN41_VERSION_RESPONSE_V4_77;
	}

	public boolean isBtModuleVersionRn4678() {
		return mBtModuleVersionParsed == BT_MODULE_VERSION.RN4678_VERSION_RESPONSE_V1_00_5
				|| mBtModuleVersionParsed == BT_MODULE_VERSION.RN4678_VERSION_RESPONSE_V1_11_0
				|| mBtModuleVersionParsed == BT_MODULE_VERSION.RN4678_VERSION_RESPONSE_V1_13_5
				|| mBtModuleVersionParsed == BT_MODULE_VERSION.RN4678_VERSION_RESPONSE_V1_22_0
				|| mBtModuleVersionParsed == BT_MODULE_VERSION.RN4678_VERSION_RESPONSE_V1_23_0;
	}
	
	public boolean isBtModuleVersionVelaIf820() {
		return mBtModuleVersionParsed == BT_MODULE_VERSION.VELA_IF820_V01_04_12_12
				|| mBtModuleVersionParsed == BT_MODULE_VERSION.VELA_IF820_V01_04_16_16
				|| mBtModuleVersionParsed == BT_MODULE_VERSION.VELA_IF820_V01_04_18_18;
	}
}
