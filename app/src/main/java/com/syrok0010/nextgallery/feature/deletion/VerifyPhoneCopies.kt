package com.syrok0010.nextgallery.feature.deletion

import com.syrok0010.nextgallery.core.network.dav.ContentMatch
import com.syrok0010.nextgallery.core.network.dav.DavFile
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
        verified: Map<DeletionTarget, CopyVersion>,
        onCheck: (CopyCheck) -> Unit,
    ): VerificationResult = withContext(Dispatchers.IO) {
        try {
            val unchecked = targets.filter { it.requiresVerification && it !in verified }
            val files = dav.findFiles(unchecked.mapNotNull { it.identity.fileId })
            val checks = unchecked.map { target ->
                ensureActive()
                onCheck(CopyCheck.Checking(target))
                checkCopy(target, files[target.identity.fileId]).also(onCheck)
            }
            val matches = verified + checks.filterIsInstance<CopyCheck.Match>().associate { it.target to it.version }
            val issues = checks.filterIsInstance<CopyCheck.Failed>().map { it.issue } + revalidate(matches)
            val rejected = issues.associateBy { it.target }
            VerificationResult.Completed(
                targets.filterNot(rejected::containsKey),
                targets.mapNotNull(rejected::get),
                matches - rejected.keys,
            )
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            VerificationResult.Unavailable
        }
    }

    private suspend fun checkCopy(target: DeletionTarget, file: DavFile?): CopyCheck {
        fun failed(problem: CopyProblem, version: CopyVersion? = null) =
            CopyCheck.Failed(CopyIssue(target, problem, version))

        if (file == null) return failed(CopyProblem.Unverified)
        val uri = checkNotNull(target.requestUri)
        val local = phone.localVersion(uri) ?: return failed(CopyProblem.Unreadable)
        val version = CopyVersion(local, file)
        return when (val result = dav.compareSha256(file, local.size) { phone.openOriginal(uri) }) {
            ContentMatch.Same -> CopyCheck.Match(target, version)
            ContentMatch.DifferentSize -> failed(CopyProblem.Different, version)
            ContentMatch.LocalReadFailed -> failed(CopyProblem.Unreadable)
            ContentMatch.Changed, ContentMatch.Unavailable -> failed(CopyProblem.Unverified)
            is ContentMatch.DifferentDigest -> {
                val redacted = !target.isVideo && result.matches { phone.openRedacted(uri) }
                failed(if (redacted) CopyProblem.Redacted else CopyProblem.Different, version)
            }
        }
    }

    // If-Match covers the PATCH only. Early matches may change while later files are read.
    private suspend fun revalidate(matches: Map<DeletionTarget, CopyVersion>): List<CopyIssue> {
        val files = dav.findFiles(matches.keys.mapNotNull { it.identity.fileId })
        return matches.mapNotNull { (target, version) ->
            currentCoroutineContext().ensureActive()
            val unchanged = version.cloud == files[target.identity.fileId] &&
                version.phone == phone.localVersion(checkNotNull(target.requestUri))
            if (unchanged) null else CopyIssue(target, CopyProblem.Unverified)
        }
    }
}

internal fun PhoneFiles.localVersion(uri: String): PhoneVersion? =
    try {
        version(uri)?.takeIf { it.size >= 0 && it.modified != null && it.generation != null }
    } catch (_: SecurityException) {
        null
    } catch (_: IOException) {
        null
    }
