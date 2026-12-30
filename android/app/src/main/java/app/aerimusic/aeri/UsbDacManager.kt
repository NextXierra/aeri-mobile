package app.aerimusic.aeri

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.os.Handler
import android.os.Looper
import kotlin.math.abs

object UsbDacManager {
    private const val TAG = "AeriDac"

    const val AAUDIO_FORMAT_PCM_I16 = 1
    const val AAUDIO_FORMAT_PCM_FLOAT = 2
    const val AAUDIO_FORMAT_PCM_I24_PACKED = 3
    const val AAUDIO_FORMAT_PCM_I32 = 4

    private val mainHandler = Handler(Looper.getMainLooper())
    private val mediaAudioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    @Volatile private var currentDeviceId: Int = -1
    @Volatile private var currentProductName: String = ""
    private var activePreferredDevice: AudioDeviceInfo? = null
    private var callback: AudioDeviceCallback? = null

    fun start(context: Context) {
        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        synchronized(this) {
            if (callback != null) return
            val cb = object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                    refreshDevices(am)
                }

                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                    refreshDevices(am)
                }
            }
            callback = cb
            am.registerAudioDeviceCallback(cb, mainHandler)
        }
        refreshDevices(am)
    }

    fun stop(context: Context) {
        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        synchronized(this) {
            callback?.let {
                runCatching { am.unregisterAudioDeviceCallback(it) }
                callback = null
            }
            activePreferredDevice?.let { dev ->
                runCatching { am.clearPreferredMixerAttributes(mediaAudioAttributes, dev) }
            }
            activePreferredDevice = null
            currentDeviceId = -1
            currentProductName = ""
        }
    }

    private fun isUsbOutput(dev: AudioDeviceInfo): Boolean =
        dev.isSink && (
            dev.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                dev.type == AudioDeviceInfo.TYPE_USB_HEADSET
            )

    private fun findPreferredUsbSink(am: AudioManager): AudioDeviceInfo? {
        val usbSinks = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter(::isUsbOutput)
        return usbSinks.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_DEVICE }
            ?: usbSinks.firstOrNull()
    }

    private fun refreshDevices(am: AudioManager) {
        val chosen = findPreferredUsbSink(am)
        val newId = chosen?.id ?: -1
        val newName = chosen?.productName?.toString().orEmpty()
        val changed = synchronized(this) {
            if (newId == currentDeviceId) {
                false
            } else {
                val prevPreferred = activePreferredDevice
                if (prevPreferred != null && prevPreferred.id != newId) {
                    runCatching { am.clearPreferredMixerAttributes(mediaAudioAttributes, prevPreferred) }
                    activePreferredDevice = null
                }
                currentDeviceId = newId
                currentProductName = newName
                true
            }
        }
        if (changed) {
            if (chosen != null) {
                val typeName = if (chosen.type == AudioDeviceInfo.TYPE_USB_DEVICE) "USB_DEVICE" else "USB_HEADSET"
                AeriLog.i(
                    TAG,
                    "USB DAC detected: id=$newId type=$typeName name=$newName rates=[${chosen.sampleRates.joinToString()}] encodings=[${chosen.encodings.joinToString()}]",
                )
            } else {
                AeriLog.i(TAG, "USB DAC disconnected")
            }
            if (!MediaPlaybackService.shuttingDown) {
                runCatching { NativeBridge.nativeOnUsbDacChanged(newId, newName) }
            }
        }
    }

    private fun encodingPriority(encoding: Int): Int = when (encoding) {
        AudioFormat.ENCODING_PCM_32BIT -> 4
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
        AudioFormat.ENCODING_PCM_FLOAT -> 2
        AudioFormat.ENCODING_PCM_16BIT -> 1
        else -> 0
    }

    private fun encodingToAaudio(encoding: Int): Int = when (encoding) {
        AudioFormat.ENCODING_PCM_32BIT -> AAUDIO_FORMAT_PCM_I32
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> AAUDIO_FORMAT_PCM_I24_PACKED
        AudioFormat.ENCODING_PCM_FLOAT -> AAUDIO_FORMAT_PCM_FLOAT
        AudioFormat.ENCODING_PCM_16BIT -> AAUDIO_FORMAT_PCM_I16
        else -> AAUDIO_FORMAT_PCM_FLOAT
    }

    private fun pickBestRate(candidates: List<Int>, requested: Int): Int {
        val valid = candidates.filter { it > 0 }.distinct()
        if (valid.isEmpty()) return requested.coerceAtLeast(44100)
        if (requested in valid) return requested
        val multiples = valid.filter { it > requested && requested > 0 && it % requested == 0 }
        if (multiples.isNotEmpty()) return multiples.min()
        val divisors = valid.filter { requested > it && requested % it == 0 }
        if (divisors.isNotEmpty()) return divisors.max()
        return valid.minWith(compareBy<Int> { abs(it - requested) }.thenByDescending { it })
    }

    private fun packResult(rate: Int, aaudioFormat: Int, bitPerfect: Boolean): Long {
        val r = rate.toLong() and 0xFFFF_FFFFL
        val f = (aaudioFormat.toLong() and 0xFFL) shl 32
        val bp = if (bitPerfect) (1L shl 40) else 0L
        return r or f or bp
    }

    @Synchronized
    fun configureForRate(context: Context, deviceId: Int, requestedRate: Int): Long {
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val device = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.isSink && it.id == deviceId }
            ?: return 0L

        val safeReq = if (requestedRate > 0) requestedRate else 48000

        // Path A: Android 14+ native Bit-Perfect USB mixer attributes
        val allAttrs = runCatching { am.getSupportedMixerAttributes(device) }
            .onFailure { AeriLog.w(TAG, "getSupportedMixerAttributes failed for device=$deviceId: ${it.message}") }
            .getOrDefault(emptyList())
        AeriLog.i(TAG, "device=$deviceId supportedMixerAttributes count=${allAttrs.size} req=${safeReq}Hz")
        allAttrs.forEachIndexed { idx, attr ->
            val fmt = attr.format
            val beh = if (attr.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT) "BIT_PERFECT" else "DEFAULT(${attr.mixerBehavior})"
            AeriLog.i(TAG, "  mixerAttr[$idx]: behavior=$beh rate=${fmt.sampleRate}Hz enc=${fmt.encoding} ch=${fmt.channelCount} mask=${fmt.channelMask}")
        }
        val bitPerfectAttrs = allAttrs.filter { attr ->
            val fmt = attr.format
            attr.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT &&
                (fmt.channelMask == AudioFormat.CHANNEL_OUT_STEREO || fmt.channelCount == 2) &&
                fmt.sampleRate > 0 &&
                encodingPriority(fmt.encoding) > 0
        }

        if (bitPerfectAttrs.isNotEmpty()) {
            val bestRate = pickBestRate(bitPerfectAttrs.map { it.format.sampleRate }, safeReq)
            val best = bitPerfectAttrs
                .filter { it.format.sampleRate == bestRate }
                .maxByOrNull { encodingPriority(it.format.encoding) }
            if (best != null) {
                val prev = activePreferredDevice
                if (prev != null && prev.id != device.id) {
                    runCatching { am.clearPreferredMixerAttributes(mediaAudioAttributes, prev) }
                    activePreferredDevice = null
                }
                val ok = runCatching {
                    am.setPreferredMixerAttributes(mediaAudioAttributes, device, best)
                }.onFailure {
                    AeriLog.w(TAG, "setPreferredMixerAttributes threw for device=$deviceId: ${it.message}")
                }.getOrDefault(false)
                if (ok) {
                    activePreferredDevice = device
                    val aaudioFmt = encodingToAaudio(best.format.encoding)
                    AeriLog.i(
                        TAG,
                        "Bit-Perfect granted: device=$deviceId req=${safeReq}Hz negotiated=${bestRate}Hz enc=${best.format.encoding} aaudioFmt=$aaudioFmt",
                    )
                    return packResult(bestRate, aaudioFmt, true)
                }
                AeriLog.w(TAG, "setPreferredMixerAttributes returned false for device=$deviceId rate=${bestRate}Hz enc=${best.format.encoding}")
            }
        } else {
            AeriLog.i(TAG, "HAL exposes no stereo PCM BIT_PERFECT mixer attributes for device=$deviceId")
        }

        // Path B: HAL does not expose or grant Bit-Perfect; use native rate + best PCM for AAudio Exclusive fallback
        clearPreferred(context)
        val deviceRates = device.sampleRates.filter { it > 0 }
        val chosenRate = if (deviceRates.isNotEmpty()) pickBestRate(deviceRates, safeReq) else safeReq
        val bestEnc = device.encodings
            .filter { encodingPriority(it) > 0 }
            .maxByOrNull(::encodingPriority)
        val aaudioFmt = bestEnc?.let(::encodingToAaudio) ?: AAUDIO_FORMAT_PCM_FLOAT
        AeriLog.i(
            TAG,
            "Bit-Perfect unavailable, fallback config: device=$deviceId req=${safeReq}Hz chosen=${chosenRate}Hz enc=${bestEnc ?: -1} aaudioFmt=$aaudioFmt",
        )
        return packResult(chosenRate, aaudioFmt, false)
    }

    @Synchronized
    fun clearPreferred(context: Context) {
        val dev = activePreferredDevice ?: return
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        runCatching { am.clearPreferredMixerAttributes(mediaAudioAttributes, dev) }
        activePreferredDevice = null
        AeriLog.i(TAG, "Cleared preferred USB mixer attributes for device=${dev.id}")
    }
}
