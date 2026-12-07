package com.shimmerresearch.sensors;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import com.shimmerresearch.exgConfig.ExGConfigBytesDetails;
import com.shimmerresearch.exgConfig.ExGConfigBytesDetails.EXG_SETTINGS;
import com.shimmerresearch.exgConfig.ExGConfigBytesDetails.EXG_SETTING_OPTIONS;
import com.shimmerresearch.exgConfig.ExGConfigOption;
import com.shimmerresearch.exgConfig.ExGConfigOptionDetails.EXG_CHIP_INDEX;

/**
 * The ADS1292R reference is locked at 2.42 V (DEV-1692).
 * <p>
 * CONFIG2 bit 4 (VREF_4V) selects 4.033 V, which the ADS1292R allows only with a 5 V analog supply
 * (TI SBAS502C, section 8.3.6 "Reference"), and no Shimmer ExG board has one. The samples have always
 * been calibrated at 2.42 V here. So the option is gone, what the driver generates never sets the bit,
 * and a register image that holds it, from a unit or an SD file written before the firmware cleared it,
 * reads as 2.42 V and is written back with the bit clear.
 */
public class API_00059_ExgReferenceLockedAt2v42Test {

	private static final int VREF_4V = 0x10;

	/** The firmware's ECG default (ShimConfig_setExgConfigForEcg), chip 1 with the tied-clock bit. */
	private static final byte[] ECG_CHIP1 = new byte[] {0x02, (byte) 0x88, 0x10, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x02};

	@Test
	public void onlyTheTwoPointFourTwoVoltReferenceIsOffered() {
		ExGConfigOption[] options = ExGConfigBytesDetails.getExGConfigOptionFields(EXG_SETTING_OPTIONS.REG2.VOLTAGE_REFERENCE.class);
		assertEquals(1, options.length);
		assertEquals("2.42 V", options[0].guiValue);
		assertEquals(0, options[0].configValueInt);
	}

	@Test
	public void aGeneratedRegisterImageNeverSetsBitFour() {
		for (EXG_CHIP_INDEX chip : new EXG_CHIP_INDEX[] {EXG_CHIP_INDEX.CHIP1, EXG_CHIP_INDEX.CHIP2}) {
			ExGConfigBytesDetails details = new ExGConfigBytesDetails();
			details.startNewExGConig();
			// Set the setting's value directly, as an older caller or a deserialised model could
			details.setExgPropertyValue(chip, EXG_SETTINGS.REG2_VOLTAGE_REFERENCE, 1);
			byte[] generated = details.generateExgByteArray(chip);
			assertEquals(chip + ": bit 4", 0, generated[1] & VREF_4V);
			assertEquals(chip + ": the must-be-1 bit 7", 0x80, generated[1] & 0x80);
		}
	}

	@Test
	public void aRegisterImageHoldingTheFourVoltReferenceReadsAsTwoPointFourTwo() {
		for (EXG_CHIP_INDEX chip : new EXG_CHIP_INDEX[] {EXG_CHIP_INDEX.CHIP1, EXG_CHIP_INDEX.CHIP2}) {
			ExGConfigBytesDetails details = new ExGConfigBytesDetails();
			details.startNewExGConig();
			byte[] held = ECG_CHIP1.clone();
			held[1] |= VREF_4V;
			details.updateFromRegisterArray(chip, held);

			assertEquals(chip + ": read as 2.42 V", 0,
					details.getExgPropertySingleChip(chip, EXG_SETTINGS.REG2_VOLTAGE_REFERENCE));

			byte[] written = details.generateExgByteArray(chip);
			assertEquals(chip + ": written with bit 4 clear", 0, written[1] & VREF_4V);
			assertEquals(chip + ": every other CONFIG2 bit kept", (ECG_CHIP1[1] & 0xFF) & ~VREF_4V, written[1] & 0xFF);
		}
	}
}
