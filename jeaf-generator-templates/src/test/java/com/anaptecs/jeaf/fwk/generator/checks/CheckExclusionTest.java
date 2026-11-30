package com.anaptecs.jeaf.fwk.generator.checks;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

public class CheckExclusionTest {
  @Test
  void testSingleCheck( ) {
    CheckExclusion lExclusion = new CheckExclusion();
    lExclusion.setExcludedChecks("9202");
    assertTrue(lExclusion.isExcludedFromCheck("9202"));
    assertFalse(lExclusion.isExcludedFromCheck("9205"));
  }

  @Test
  void testSeveralChecksWithWhitespace( ) {
    CheckExclusion lExclusion = new CheckExclusion();
    lExclusion.setExcludedChecks(" 9202 ;\n\t9205; CUSTOM-4711 ;");
    assertTrue(lExclusion.isExcludedFromCheck("9202"));
    assertTrue(lExclusion.isExcludedFromCheck("9205"));
    assertTrue(lExclusion.isExcludedFromCheck("CUSTOM-4711"));
    assertFalse(lExclusion.isExcludedFromCheck("9204"));
    assertFalse(lExclusion.isExcludedFromCheck(""));
  }

  @Test
  void testAllChecks( ) {
    CheckExclusion lExclusion = new CheckExclusion();
    assertTrue(lExclusion.isExcludedFromCheck("9202"));

    lExclusion.setExcludedChecks(" ; ");
    assertTrue(lExclusion.isExcludedFromCheck("9202"));
  }
}
