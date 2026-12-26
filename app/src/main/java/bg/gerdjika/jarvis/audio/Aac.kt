package bg.gerdjika.jarvis.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import java.io.OutputStream
import java.nio.ByteOrder

/** Writes speech as AAC in the plain streamed form, which stays readable even when the recording is cut off. */
class Aac(private val to: OutputStream) {
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
        configure(
            MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 16_000, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 32_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 8192)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE
        )
        start()
    }
    private val info = MediaCodec.BufferInfo()
    private var samples = 0L

    fun feed(pcm: ShortArray) {
        var i = 0
        while (i < pcm.size) {
            val ix = codec.dequeueInputBuffer(20_000)
            if (ix >= 0) {
                val b = codec.getInputBuffer(ix)!!.order(ByteOrder.nativeOrder())
                b.clear()
                val n = minOf(pcm.size - i, b.remaining() / 2)
                b.asShortBuffer().put(pcm, i, n)
                codec.queueInputBuffer(ix, 0, n * 2, samples * 1_000_000 / 16_000, 0)
                samples += n
                i += n
            }
            drain(false)
        }
    }

    private fun drain(last: Boolean) {
        var idle = 0
        while (true) {
            val ix = codec.dequeueOutputBuffer(info, if (last) 20_000 else 0)
            if (ix == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!last || ++idle > 40) return
                continue
            }
            if (ix < 0) continue
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                val len = info.size + 7
                val a = ByteArray(len)
                a[0] = 0xFF.toByte()
                a[1] = 0xF1.toByte()
                a[2] = ((1 shl 6) or (8 shl 2)).toByte()                      // AAC LC, 16 kHz
                a[3] = ((1 shl 6) or (len shr 11)).toByte()                   // one channel
                a[4] = ((len and 0x7FF) shr 3).toByte()
                a[5] = (((len and 7) shl 5) or 0x1F).toByte()
                a[6] = 0xFC.toByte()
                val b = codec.getOutputBuffer(ix)!!
                b.position(info.offset)
                b.get(a, 7, info.size)
                to.write(a)
            }
            codec.releaseOutputBuffer(ix, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
        }
    }

    fun close() {
        runCatching {
            val ix = codec.dequeueInputBuffer(200_000)
            if (ix >= 0) codec.queueInputBuffer(ix, 0, 0, samples * 1_000_000 / 16_000, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drain(true)
            codec.stop()
        }
        codec.release()
        to.close()
    }
}
