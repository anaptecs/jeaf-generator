package com.anaptecs.jeaf.fwk.generator.checks;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class CheckExclusion {

	private String modelElementName;

	private List<String> excludedChecks = new ArrayList<String>();

	public CheckExclusion() {
	}

	public String getModelElementName() {
		return modelElementName;
	}

	public void setModelElementName(String pMmodelElementName) {
		this.modelElementName = pMmodelElementName;
	}

	public void setExcludedChecks(String pExcludedChecks) {
		// Whitespace around the codes (e.g. "9202; 9205" or line breaks) is ignored, empty entries are skipped.
		if (pExcludedChecks != null) {
			Arrays.stream(pExcludedChecks.split(";")).map(String::trim).filter(lCode -> lCode.isEmpty() == false)
					.forEach(excludedChecks::add);
		}
	}

	public boolean isExcludedFromCheck(String pCheckCode) {
		boolean lExcluded;
		if (excludedChecks.size() > 0) {
			if (pCheckCode != null && pCheckCode.trim().length() > 0) {
				lExcluded = excludedChecks.contains(pCheckCode);
			} else {
				lExcluded = false;
			}
		} else {
			lExcluded = true;
		}
		return lExcluded;
	}
}
