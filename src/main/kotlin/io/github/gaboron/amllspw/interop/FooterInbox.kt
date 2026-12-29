package io.github.gaboron.amllspw.interop

import io.github.gaboron.amllspw.footer.FooterContribution
import java.text.Collator
import java.util.Locale

/** Current-song contributions, independently replaceable by each provider. No disk cache. */
internal class FooterInbox(currentTrack: () -> PlaybackIdentity?) : TrackInbox(currentTrack) {
    private val entries = mutableMapOf<String, FooterContribution>()
    private val names = Collator.getInstance(Locale.CHINA).apply { strength = Collator.PRIMARY }

    fun submit(providerId: String?, providerName: String?, requested: PlaybackIdentity,
        keys: Array<out String?>?, values: Array<out String?>?): Boolean {
        val contribution = validate(providerId, providerName, keys, values) ?: return false
        return withTrack(requested, false) {
            if (contribution.providerId !in entries && entries.size >= MAX_PROVIDERS) return@withTrack false
            entries[contribution.providerId] = contribution
            true
        }
    }

    fun clear(providerId: String?, requested: PlaybackIdentity): Boolean = withTrack(requested, false) {
        entries.remove(providerId) != null
    }

    fun current(requested: PlaybackIdentity?): List<FooterContribution> =
        withTrack(requested, emptyList()) {
            entries.values.sortedWith { a, b ->
                names.compare(a.providerName, b.providerName).takeIf { it != 0 }
                    ?: a.providerId.compareTo(b.providerId)
            }
        }

    private fun validate(providerId: String?, providerName: String?, keys: Array<out String?>?,
        values: Array<out String?>?): FooterContribution? {
        if (providerId == null || !PROVIDER_ID.matches(providerId) ||
            providerName == null || providerName.length > 128 || providerName.isBlank() ||
            providerName.any { it == '\n' || it == '\r' || it == '\t' } ||
            keys == null || values == null || keys.size !in 1..MAX_FIELDS || keys.size != values.size) return null
        var length = 0
        val fields = keys.indices.map { index ->
            val key = keys[index] ?: return null
            val value = values[index] ?: return null
            if (key.length > 128 || key.isBlank() || key.any { it == '\n' || it == '\r' || it == '\t' } ||
                value.length > 4_096 || value.isBlank()) return null
            length += key.length + value.length
            if (length > 32_768) return null
            key.trim() to value.trim()
        }
        return FooterContribution(providerId, providerName.trim(), fields)
    }

    override fun clearEntries() {
        entries.clear()
    }

    private companion object {
        const val MAX_PROVIDERS = 16
        const val MAX_FIELDS = 64
    }
}
