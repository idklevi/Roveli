package org.koitharu.kotatsu.core.github

import org.koitharu.kotatsu.parsers.util.digits

data class VersionId(
	val major: Int,
	val minor: Int,
	val build: Int,
	val variantType: String,
	val variantNumber: Int,
	internal val prereleaseIdentifiers: List<String> = emptyList(),
) : Comparable<VersionId> {

	override fun compareTo(other: VersionId): Int {
		var diff = major.compareTo(other.major)
		if (diff != 0) {
			return diff
		}
		diff = minor.compareTo(other.minor)
		if (diff != 0) {
			return diff
		}
		diff = build.compareTo(other.build)
		if (diff != 0) {
			return diff
		}
		if (isStable || other.isStable) {
			return isStable.compareTo(other.isStable)
		}
		val left = prereleaseIdentifiers.ifEmpty { listOf(variantType, variantNumber.toString()) }
		val right = other.prereleaseIdentifiers.ifEmpty { listOf(other.variantType, other.variantNumber.toString()) }
		for (index in 0 until minOf(left.size, right.size)) {
			val leftPart = left[index]
			val rightPart = right[index]
			val leftNumber = leftPart.toLongOrNull()
			val rightNumber = rightPart.toLongOrNull()
			diff = when {
				leftNumber != null && rightNumber != null -> leftNumber.compareTo(rightNumber)
				leftNumber != null -> -1
				rightNumber != null -> 1
				else -> leftPart.compareTo(rightPart)
			}
			if (diff != 0) return diff
		}
		return left.size.compareTo(right.size)
	}
}

val VersionId.isStable: Boolean
	get() = variantType.isEmpty() && prereleaseIdentifiers.isEmpty()

fun VersionId(versionName: String): VersionId {
	if (versionName.startsWith('n', ignoreCase = true)) {
		// Nightly build
		return VersionId(
			major = 0,
			minor = 0,
			build = versionName.digits().toIntOrNull() ?: 0,
			variantType = "n",
			variantNumber = 0,
		)
	}
	val normalized = versionName.removePrefix("v").substringBefore('+')
	val parts = normalized.substringBefore('-').split('.')
	val variant = normalized.substringAfter('-', "")
	val identifiers = variant.split('.', '-').filter(String::isNotEmpty)
	return VersionId(
		major = parts.getOrNull(0)?.toIntOrNull() ?: 0,
		minor = parts.getOrNull(1)?.toIntOrNull() ?: 0,
		build = parts.getOrNull(2)?.toIntOrNull() ?: 0,
		variantType = identifiers.firstOrNull()?.filter(Char::isLetter).orEmpty(),
		variantNumber = identifiers.lastOrNull()?.filter(Char::isDigit)?.toIntOrNull() ?: 0,
		prereleaseIdentifiers = identifiers,
	)
}

private val releaseVersionPattern = Regex(
	"^v?(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)(?:-([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?(?:\\+[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?$",
)

fun parseReleaseVersion(versionName: String): VersionId? =
	if (releaseVersionPattern.matches(versionName)) VersionId(versionName) else null
