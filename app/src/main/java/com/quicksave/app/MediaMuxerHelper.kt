package com.quicksave.app

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/**
 * Muxes separate H.264/MP4 video and AAC/M4A audio streams into a single playable MP4
 * using Android's built-in MediaExtractor + MediaMuxer (no ffmpeg dependency required).
 */
object MediaMuxerHelper {
    private const val MIN_BUFFER_SIZE = 1024 * 1024 // 1 MB

    fun mux(videoFile: File, audioFile: File, outputFile: File) {
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null

        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            audioExtractor.setDataSource(audioFile.absolutePath)

            val videoTrackSrc = selectTrack(videoExtractor, "video/")
                ?: throw IllegalStateException("No video track found in ${videoFile.name}")
            val audioTrackSrc = selectTrack(audioExtractor, "audio/")
                ?: throw IllegalStateException("No audio track found in ${audioFile.name}")

            videoExtractor.selectTrack(videoTrackSrc)
            audioExtractor.selectTrack(audioTrackSrc)

            val videoFormat = videoExtractor.getTrackFormat(videoTrackSrc)
            val audioFormat = audioExtractor.getTrackFormat(audioTrackSrc)

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            if (videoFormat.containsKey(MediaFormat.KEY_ROTATION)) {
                val rotation = videoFormat.getInteger(MediaFormat.KEY_ROTATION)
                if (rotation == 0 || rotation == 90 || rotation == 180 || rotation == 270) {
                    muxer.setOrientationHint(rotation)
                }
            }

            val muxVideoTrack = muxer.addTrack(videoFormat)
            val muxAudioTrack = muxer.addTrack(audioFormat)
            muxer.start()

            val videoMaxInput = if (videoFormat.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                videoFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
            } else 0
            val audioMaxInput = if (audioFormat.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                audioFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
            } else 0
            val bufferSize = maxOf(MIN_BUFFER_SIZE, videoMaxInput, audioMaxInput)

            val buffer = ByteBuffer.allocate(bufferSize)
            val bufferInfo = MediaCodec.BufferInfo()

            writeSamples(videoExtractor, muxer, muxVideoTrack, buffer, bufferInfo)
            writeSamples(audioExtractor, muxer, muxAudioTrack, buffer, bufferInfo)

            muxer.stop()
        } finally {
            try { muxer?.release() } catch (_: Exception) {}
            try { videoExtractor.release() } catch (_: Exception) {}
            try { audioExtractor.release() } catch (_: Exception) {}
        }
    }

    private fun selectTrack(extractor: MediaExtractor, mimePrefix: String): Int? {
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith(mimePrefix)) return i
        }
        return null
    }

    private fun mapExtractorFlagsToCodecFlags(sampleFlags: Int): Int {
        var flags = 0
        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
        }
        return flags
    }

    private fun writeSamples(
        extractor: MediaExtractor,
        muxer: MediaMuxer,
        muxTrackIndex: Int,
        buffer: ByteBuffer,
        bufferInfo: MediaCodec.BufferInfo
    ) {
        extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
        var lastPtsUs = -1L
        while (true) {
            buffer.clear()
            val sampleSize = extractor.readSampleData(buffer, 0)
            if (sampleSize < 0) {
                break
            }
            var ptsUs = extractor.sampleTime
            if (ptsUs < 0) {
                ptsUs = if (lastPtsUs >= 0) lastPtsUs else 0L
            } else if (lastPtsUs >= 0 && ptsUs < lastPtsUs) {
                ptsUs = lastPtsUs
            }
            lastPtsUs = ptsUs

            bufferInfo.offset = 0
            bufferInfo.size = sampleSize
            bufferInfo.presentationTimeUs = ptsUs
            bufferInfo.flags = mapExtractorFlagsToCodecFlags(extractor.sampleFlags)
            muxer.writeSampleData(muxTrackIndex, buffer, bufferInfo)
            extractor.advance()
        }
    }
}
