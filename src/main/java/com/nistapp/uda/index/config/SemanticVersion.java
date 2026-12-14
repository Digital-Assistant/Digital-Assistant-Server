package com.nistapp.uda.index.config;

import java.math.BigInteger;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;

/**
 * A <a href="https://semver.org/spec/v2.0.0.html">Semantic Versioning 2.0.0</a> version, ordered by its precedence
 * rules. Build metadata has no part in the order, so it is not kept.
 *
 * @param preRelease the dot-separated pre-release identifiers, empty for a release
 */
record SemanticVersion(BigInteger major, BigInteger minor, BigInteger patch, List<String> preRelease)
		implements Comparable<SemanticVersion> {

	/** The version in the text, or empty when the text is not a version of at most the header length cap. */
	static Optional<SemanticVersion> parse(String text) {
		if (text == null) {
			return Optional.empty();
		}
		String value = text.strip();
		if (value.length() > ClientIdentity.MAX_VALUE_LENGTH) {
			return Optional.empty();
		}
		Matcher version = ClientIdentity.SEMVER.matcher(value);
		if (!version.matches()) {
			return Optional.empty();
		}
		String preRelease = version.group(4);
		return Optional.of(new SemanticVersion(new BigInteger(version.group(1)), new BigInteger(version.group(2)),
				new BigInteger(version.group(3)),
				preRelease == null ? List.of() : List.of(preRelease.split("\\."))));
	}

	@Override
	public int compareTo(SemanticVersion other) {
		int result = major.compareTo(other.major);
		if (result == 0) {
			result = minor.compareTo(other.minor);
		}
		if (result == 0) {
			result = patch.compareTo(other.patch);
		}
		return result != 0 ? result : comparePreRelease(preRelease, other.preRelease);
	}

	/** A pre-release is below its release; then identifier by identifier, and the shorter list is below. */
	private static int comparePreRelease(List<String> left, List<String> right) {
		if (left.isEmpty() || right.isEmpty()) {
			return Boolean.compare(left.isEmpty(), right.isEmpty());
		}
		for (int i = 0; i < Math.min(left.size(), right.size()); i++) {
			int result = compareIdentifier(left.get(i), right.get(i));
			if (result != 0) {
				return result;
			}
		}
		return Integer.compare(left.size(), right.size());
	}

	/** Numbers compare as numbers and are below words; words compare in ASCII order. */
	private static int compareIdentifier(String left, String right) {
		boolean leftIsNumber = isNumber(left);
		boolean rightIsNumber = isNumber(right);
		if (leftIsNumber && rightIsNumber) {
			return new BigInteger(left).compareTo(new BigInteger(right));
		}
		if (leftIsNumber || rightIsNumber) {
			return leftIsNumber ? -1 : 1;
		}
		return left.compareTo(right);
	}

	private static boolean isNumber(String identifier) {
		return identifier.chars().allMatch(c -> c >= '0' && c <= '9');
	}
}
