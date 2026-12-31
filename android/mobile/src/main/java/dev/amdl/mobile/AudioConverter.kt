package dev.amdl.mobile

import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.LogRedirectionStrategy
import com.arthenica.ffmpegkit.MediaInformationSession
import com.arthenica.ffmpegkit.ReturnCode
import java.io.File
import kotlin.math.abs

internal data class AudioInfo(val codec: String, val rate: Int, val channels: Int, val bits: Int,
                              val duration: Double, val bitRate: Long, val tags: Map<String, String>) {
    val lossless get() = codec in setOf("flac", "alac", "wavpack") || codec.startsWith("pcm_s") || codec == "pcm_u8"
}

// Only local, complete audio files enter the converter. Never pass a URL or template to FFmpeg.
internal object AudioConverter {
    private val inputOptions = arrayOf("-protocol_whitelist", "file", "-format_whitelist",
        "wav,flac,mp3,mov,mp4,m4a,3gp,3g2,mj2,aac,ogg,aiff,matroska,webm,wv")

    fun probe(input: File): AudioInfo {
        FFmpegKitConfig.setLogRedirectionStrategy(LogRedirectionStrategy.NEVER_PRINT_LOGS)
        val session = MediaInformationSession.create(arrayOf("-v", "error", "-print_format", "json",
            "-show_streams", "-show_format", *inputOptions, "-i", input.absolutePath))
        FFmpegKitConfig.getMediaInformationExecute(session, 5000)
        val media = session.mediaInformation ?: throw TransferError("无法读取音频参数")
        val stream = media.streams.firstOrNull { it.type == "audio" } ?: throw TransferError("未找到音轨")
        val attrs = stream.allProperties
        val tags = mutableMapOf<String, String>()
        for (metadata in listOfNotNull(stream.tags, media.tags)) {
            for (key in metadata.keys()) {
                val field = when (val normalized = key.lowercase()) {
                    "track", "tracknumber" -> "tracknum"
                    "disc", "discnumber" -> "disk"
                    "date" -> "year"
                    else -> normalized
                }
                val value = metadata.optString(key).takeIf { it.isNotBlank() } ?: continue
                tags[field] = when (field) {
                    "tracknum", "disk" -> value.substringBefore('/')
                    "year" -> value.take(4)
                    else -> value
                }
            }
        }
        return AudioInfo(stream.codec.orEmpty(), attrs.optInt("sample_rate"), attrs.optInt("channels"),
            attrs.optInt("bits_per_raw_sample").takeIf { it > 0 } ?: attrs.optInt("bits_per_sample"),
            media.duration?.toDoubleOrNull() ?: 0.0, attrs.optLong("bit_rate"), tags)
    }

    fun convert(source: File, destination: File, quality: AudioQuality, original: AudioInfo = probe(source),
                fields: Map<String, String> = emptyMap(), cover: File? = null) {
        require(quality != AudioQuality.SOURCE && source != destination && !destination.exists())
        val lossless = quality == AudioQuality.FLAC || quality == AudioQuality.ALAC
        if (lossless && (!original.lossless || original.bits !in listOf(16, 24)))
            throw TransferError("无损转换需要 16 或 24 位无损音源，请选择原格式")
        if (original.channels !in 1..8 || original.rate <= 0 || original.duration <= 0)
            throw TransferError("音频参数不完整，无法转换")
        val estimated = (original.duration * when (quality) {
            AudioQuality.MP3 -> 40000
            AudioQuality.AAC -> 32000
            else -> original.channels * original.rate * (original.bits / 8)
        }).toLong()
        val space = destination.parentFile!!.usableSpace
        if (estimated > space - 8L * 1024 * 1024) throw TransferError("转换所需的可用空间不足")
        val options = when (quality) {
            AudioQuality.ALAC -> arrayOf("-c:a", "alac", "-f", "ipod")
            AudioQuality.FLAC -> arrayOf("-c:a", "flac", "-f", "flac")
            AudioQuality.MP3 -> arrayOf("-c:a", "libmp3lame", "-b:a", "320k", "-f", "mp3")
            AudioQuality.AAC -> arrayOf("-c:a", "aac", "-profile:a", "aac_low", "-b:a", "256k", "-f", "ipod")
            else -> error("Original needs no conversion")
        }
        val stereo = if (lossless) emptyArray() else arrayOf("-ac", "2", "-ar",
            if (original.rate == 48000) "48000" else "44100")
        val image = if (cover == null) emptyArray() else arrayOf("-protocol_whitelist", "file",
            "-f", "image2", "-pattern_type", "none", "-i", cover.absolutePath)
        val picture = if (cover == null) arrayOf("-vn") else arrayOf("-map", "1:v:0",
            "-c:v", "copy", "-disposition:v:0", "attached_pic")
        val session = FFmpegKit.executeWithArguments(arrayOf("-nostdin", "-n", "-v", "error", "-xerror",
            *inputOptions, "-i", source.absolutePath, *image, "-map", "0:a:0", "-map_metadata", "0", *picture,
            *TrackTags.arguments(fields),
            "-threads", "2", *stereo, *options, destination.absolutePath))
        if (!ReturnCode.isSuccess(session.returnCode)) throw TransferError("音频转换失败，请检查格式和可用空间")
        val result = probe(destination)
        if (result.codec != quality.codec || abs(result.duration - original.duration) > 0.25 ||
            (lossless && (result.rate != original.rate || result.channels != original.channels || result.bits != original.bits)) ||
            (quality == AudioQuality.MP3 && result.bitRate != 320000L))
            throw TransferError("转换后的音频参数不符，已保留原文件")
    }
}
