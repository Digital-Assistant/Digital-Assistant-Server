package com.nistapp.uda.index.config;

import java.math.BigInteger;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A <a href="https://semver.org/spec/v2.0.0.html">Semantic Versioning 2.0.0</a> version, ordered by its precedence
 * rules. Build metadata has no part in the order, so it is not kept.
 *
 * @param preRelease the dot-separated pre-release identifiers, empty for a release
 */
record SemanticVersion(BigInteger major, BigInteger minor, BigInteger patch, List<String> preRelease)
		implements
			Comparable<SemanticVersion> {

	private static final Pattern CORE = Pattern.compile("(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)");
	private static final Pattern IDENTIFIER = Pattern.compile("[0-9a-zA-Z-]+");

	/**
	 * The version in the text, or empty when the text is not a version. A long version is still a version. The
	 * pre-release and build parts are checked one identifier at a time, because one expression for the whole text can
	 * overflow the stack on a long value.
	 */
	static Optional<SemanticVersion> parse(String text) {
		if (text == null) {
			return Optional.empty();
		}
		String value = text.strip();
		int plus = value.indexOf('+');
		if (plus >= 0 && !identifiers(value.substring(plus + 1)).stream().allMatch(SemanticVersion::isIdentifier)) {
			return Optional.empty();
		}
		String precedence = plus < 0 ? value : value.substring(0, plus);
		int dash = precedence.indexOf('-');
		Matcher core = CORE.matcher(dash < 0 ? precedence : precedence.substring(0, dash));
		List<String> preRelease = dash < 0 ? List.of() : identifiers(precedence.substring(dash + 1));
		if (!core.matches() || !preRelease.stream().allMatch(SemanticVersion::isPreReleaseIdentifier)) {
			return Optional.empty();
		}
		return Optional.of(new SemanticVersion(new BigInteger(core.group(1)), new BigInteger(core.group(2)),
				new BigInteger(core.group(3)), preRelease));
	}

	/** The dot-separated parts, empty ones included so that they are refused. */
	private static List<String> identifiers(String part) {
		return List.of(part.split("\\.", -1));
	}

	private static boolean isIdentifier(String identifier) {
		return IDENTIFIER.matcher(identifier).matches();
	}

	/** A numeric pre-release identifier has no leading zero. */
	private static boolean isPreReleaseIdentifier(String identifier) {
		return isIdentifier(identifier)
				&& !(identifier.length() > 1 && identifier.startsWith("0") && isNumber(identifier));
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
