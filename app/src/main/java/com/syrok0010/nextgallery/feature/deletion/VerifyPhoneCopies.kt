package com.syrok0010.nextgallery.feature.deletion

import com.syrok0010.nextgallery.core.network.dav.ContentMatch
import com.syrok0010.nextgallery.core.network.dav.FilesDavClient
import com.syrok0010.nextgallery.core.network.dav.compareSha256
import com.syrok0010.nextgallery.core.phone.PhoneFiles
import com.syrok0010.nextgallery.core.phone.PhoneVersion
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Check the exact fileId retained by the user, never a neighbour with the same name. */
internal class VerifyPhoneCopies(private val dav: FilesDavClient, private val phone: PhoneFiles) :
    PhoneCopyVerification {
    override suspend fun verify(
        targets: List<DeletionTarget>,
        onProgress: (Int) -> Unit,
    ): VerificationResult =
        withContext(Dispatchers.IO) {
            try {
                val backups = targets.filter { it.requiresVerification }
                val before = dav.findFiles(backups.mapNotNull { it.identity.fileId })
                val matches = mutableMapOf<DeletionTarget, PhoneVersion>()
                var redacted = 0
                var different = 0
                var unreadable = 0
                for ((index, target) in backups.withIndex()) {
                    ensureActive()
                    onProgress(index + 1)
                    val file = before[target.identity.fileId] ?: continue
                    val uri = checkNotNull(target.requestUri)
                    val version = localVersion(uri)
                    if (version == null) {
                        unreadable++
                        continue
                    }
                    val result = dav.compareSha256(file, version.size) { phone.openOriginal(uri) }
                    when (result) {
                        ContentMatch.Same -> matches[target] = version

                        ContentMatch.DifferentSize -> different++

                        ContentMatch.LocalReadFailed -> unreadable++

                        ContentMatch.Changed, ContentMatch.Unavailable -> Unit

                        is ContentMatch.DifferentDigest -> {
                            val openRedacted = { phone.openRedacted(uri) }
                            if (!target.isVideo && result.matches(openRedacted)) {
                                redacted++
                            } else {
                                different++
                            }
                        }
                    }
                }

                // If-Match covers the PATCH only. Early matches may change while later files are read.
                val after = dav.findFiles(matches.keys.mapNotNull { it.identity.fileId })
                val accepted = targets.filter { target ->
                    ensureActive()
                    if (!target.requiresVerification) return@filter true
                    val version = matches[target] ?: return@filter false
                    val fileId = target.identity.fileId
                    val uri = checkNotNull(target.requestUri)
                    before[fileId] == after[fileId] && localVersion(uri) == version
                }
                VerificationResult.Completed(
                    accepted,
                    SkippedCopies(targets.size - accepted.size, redacted, different, unreadable),
                )
            } catch (_: IOException) {
                currentCoroutineContext().ensureActive()
                VerificationResult.Unavailable
            }
        }

    private fun localVersion(uri: String): PhoneVersion? =
        try {
            phone
                .version(
                    uri,
                )?.takeIf { it.size >= 0 && it.modified != null && it.generation != null }
        } catch (_: SecurityException) {
            null
        } catch (_: IOException) {
            null
        }
}
