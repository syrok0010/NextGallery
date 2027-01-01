package com.syrok0010.nextgallery.feature.upload

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.hasRemoteCopy
import com.syrok0010.nextgallery.core.media.localCopy
import com.syrok0010.nextgallery.core.network.dav.MIN_OC_MTIME_SECONDS
import com.syrok0010.nextgallery.core.phone.PhoneFiles
import com.syrok0010.nextgallery.core.phone.PhoneVersion
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** The exact cloud object and version the user agreed to overwrite. */
@Serializable
internal data class ReplacementTarget(
    val fileId: Long,
    val path: List<String>,
    val expectedETag: String,
)

/** Phone copy of one object, fixed by [UploadQueue.submit] when the object is queued. */
@Serializable
internal data class UploadSelection(
    @Serializable(with = LocalContentSerializer::class) val local: MediaAssetRef.LocalContent,
    val displayName: String,
    val mimeType: String?,
    val stamp: PhoneVersion? = null,
    val mediaId: String = local.contentUri,
    val takenAtEpochSeconds: Long? = null,
    val replacement: ReplacementTarget? = null,
) {
    val contentUri: String get() = local.contentUri

    /** The URI the device-wide media index and identity links use for this file. */
    val identityUri: String get() = uploadedLocalIdentityUri(contentUri)

    /**
     * Timestamp for Nextcloud `X-OC-Mtime`. Memories falls back to file mtime when a video or photo
     * lacks embedded capture metadata, so prefer the object's timeline timestamp and fall back to
     * MediaStore `DATE_MODIFIED`.
     */
    fun uploadMtimeSeconds(): Long? =
        listOfNotNull(takenAtEpochSeconds, stamp?.modified, local.modifiedAtEpochSeconds)
            .firstOrNull { it > MIN_OC_MTIME_SECONDS }
}

/** Only the URI, modification time and size are persisted in the upload journal. */
private object LocalContentSerializer : KSerializer<MediaAssetRef.LocalContent> {
    @Serializable
    @SerialName("LocalContent")
    private class Stored(
        val contentUri: String,
        val modifiedAtEpochSeconds: Long?,
        val sizeBytes: Long,
    )

    override val descriptor = Stored.serializer().descriptor

    override fun serialize(encoder: Encoder, value: MediaAssetRef.LocalContent) =
        encoder.encodeSerializableValue(
            Stored.serializer(),
            Stored(value.contentUri, value.modifiedAtEpochSeconds, value.sizeBytes),
        )

    override fun deserialize(decoder: Decoder) =
        decoder.decodeSerializableValue(Stored.serializer()).let {
            MediaAssetRef.LocalContent(it.contentUri, it.modifiedAtEpochSeconds, it.sizeBytes)
        }
}

/** Only objects that exist just on the phone are uploaded; others already have a server copy. */
internal fun uploadSelection(item: MediaItem): UploadSelection? =
    item.localCopy?.takeUnless { item.hasRemoteCopy }?.let { local ->
        UploadSelection(
            local = local,
            displayName = item.displayName,
            mimeType = item.mimeType,
            mediaId = item.mediaId.value,
            takenAtEpochSeconds = item.takenAtEpochSeconds,
        )
    }

/** Exact-volume reads and aggregate device-index identities have different URI roles. */
internal fun uploadedLocalIdentityUri(uri: String): String {
    val match = Regex(
        "content://media/([^/]+)/(images|video)/media/([0-9]+)",
    ).matchEntire(uri) ?: return uri
    if (match.groupValues[1] == "internal") return uri
    return "content://media/external/${match.groupValues[2]}/media/${match.groupValues[3]}"
}

/** A queued upload requires readable original bytes even when some metadata is absent. */
internal fun PhoneFiles.snapshot(selection: UploadSelection): PhoneVersion {
    val version = version(selection.contentUri) ?: throw java.io.FileNotFoundException()
    openOriginal(selection.contentUri).close()
    return version
}
