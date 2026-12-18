package com.example.media

import android.content.Context
import com.example.data.model.MusicScoreBlueprint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh
import kotlin.random.Random

object PromptMusicSynthesizer {
    private const val SAMPLE_RATE = 44_100
    private const val CHANNELS = 2
    private const val BITS_PER_SAMPLE = 16

    suspend fun synthesizeToWavFile(
        context: Context,
        blueprint: MusicScoreBlueprint,
        durationMs: Long,
        outputName: String = "ai_soundtrack_${System.currentTimeMillis()}.wav",
    ): File = withContext(Dispatchers.IO) {
        val exportDir = File(context.cacheDir, "audio").apply { mkdirs() }
        val outFile = File(exportDir, outputName)
        val clampedDurationMs = durationMs.coerceIn(4_000L, 180_000L)
        val totalSamples = ((clampedDurationMs / 1000.0) * SAMPLE_RATE).toInt().coerceAtLeast(SAMPLE_RATE)

        val bpm = blueprint.bpm.coerceIn(60, 175)
        val stepSeconds = (60.0 / bpm) / 2.0 // Eighth-note grid
        val stepsPerBar = 8
        val scaleIntervals = scaleIntervalsFor(blueprint.scaleMode)
        val chords = blueprint.chordOffsets.ifEmpty { listOf(0, 5, 7, 3) }
        val melody = blueprint.melodyDegrees.ifEmpty { listOf(0, 2, 4, 2, 5, 4, 2, 1) }
        val rootMidi = blueprint.rootMidiNote.coerceIn(42, 72)

        val pcmBytes = ByteArray(totalSamples * CHANNELS * 2)
        val byteBuf = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        val rng = Random(blueprint.summary.hashCode() + bpm)

        // Precompute noise bursts for hi-hats & snares
        val noiseTable = FloatArray(4096) { rng.nextFloat() * 2f - 1f }

        val fadeInSamples = (SAMPLE_RATE * 0.45).toInt()
        val fadeOutSamples = (SAMPLE_RATE * 1.1).toInt()

        for (i in 0 until totalSamples) {
            val t = i.toDouble() / SAMPLE_RATE
            val stepFloat = t / stepSeconds
            val stepIndex = stepFloat.toInt()
            val stepPos = stepFloat - stepIndex // 0..1 within current eighth note
            val stepInBar = stepIndex % stepsPerBar
            val barIndex = stepIndex / stepsPerBar
            val chordOffset = chords[barIndex % chords.size]

            // 1. Chord pad (warm triad + octave)
            val chordRootFreq = midiToFreq(rootMidi + chordOffset)
            val thirdOffset = if (blueprint.scaleMode.contains("MINOR", ignoreCase = true) ||
                blueprint.scaleMode.contains("DORIAN", ignoreCase = true)
            ) 3 else 4
            val chordThirdFreq = midiToFreq(rootMidi + chordOffset + thirdOffset)
            val chordFifthFreq = midiToFreq(rootMidi + chordOffset + 7)
            val barPos = ((t / (stepSeconds * stepsPerBar)) % 1.0)
            val padEnv = smoothPadEnvelope(barPos)

            val padSample = when (blueprint.synthStyle) {
                "CINEMATIC_STRINGS" -> {
                    (sawApprox(t * chordRootFreq) * 0.45 +
                        sawApprox(t * chordThirdFreq) * 0.3 +
                        sawApprox(t * chordFifthFreq) * 0.3 +
                        sin(2.0 * PI * chordRootFreq * 0.5 * t) * 0.35) * padEnv * 0.16
                }
                "LOFI_KEYS" -> {
                    val keyDecay = exp(-barPos * 2.4)
                    (triangleWave(t * chordRootFreq) * 0.5 +
                        sin(2.0 * PI * chordThirdFreq * t) * 0.35 +
                        sin(2.0 * PI * chordFifthFreq * t) * 0.35) * keyDecay * 0.22
                }
                else -> {
                    (sin(2.0 * PI * chordRootFreq * t) * 0.45 +
                        sin(2.0 * PI * chordRootFreq * 1.003 * t) * 0.25 +
                        sin(2.0 * PI * chordThirdFreq * t) * 0.28 +
                        sin(2.0 * PI * chordFifthFreq * t) * 0.28) * padEnv * 0.18
                }
            }

            // 2. Sub-bass pulse on beats
            val bassFreq = midiToFreq(rootMidi - 12 + chordOffset)
            val bassTrigger = (stepInBar % 2 == 0) || (blueprint.drumEnergy == "DRIVING")
            val bassEnv = if (bassTrigger) exp(-stepPos * 4.5) else exp(-stepPos * 8.0) * 0.4
            val bassSample = (sin(2.0 * PI * bassFreq * t) * 0.75 +
                triangleWave(t * bassFreq * 2.0) * 0.25) * bassEnv * 0.24

            // 3. Melodic arpeggio / lead
            val degreeIdx = melody[stepIndex % melody.size]
            val interval = scaleIntervals[Math.floorMod(degreeIdx, scaleIntervals.size)]
            val octaveShift = if (degreeIdx >= scaleIntervals.size) 12 else 0
            val leadFreq = midiToFreq(rootMidi + 12 + interval + octaveShift)
            val leadDecay = if (blueprint.synthStyle == "ELECTRO_PULSE") 6.5 else 4.8
            val leadEnv = (1.0 - exp(-stepPos * 40.0)) * exp(-stepPos * leadDecay)
            val leadWave = when (blueprint.synthStyle) {
                "ELECTRO_PULSE" -> sawApprox(t * leadFreq) * 0.6 + sin(2.0 * PI * leadFreq * 2.0 * t) * 0.25
                "LOFI_KEYS" -> sin(2.0 * PI * leadFreq * t) + sin(2.0 * PI * leadFreq * 2.0 * t) * 0.18
                else -> triangleWave(t * leadFreq) * 0.7 + sin(2.0 * PI * leadFreq * t) * 0.4
            }
            val leadSample = leadWave * leadEnv * 0.18

            // 4. Drum groove (kick, snare, hat)
            var drumLeft = 0.0
            var drumRight = 0.0
            val localStepSec = stepPos * stepSeconds

            // Kick on 0, 4 (and 3 for driving/groove)
            val hasKick = stepInBar == 0 || stepInBar == 4 ||
                (blueprint.drumEnergy == "DRIVING" && (stepInBar == 3 || stepInBar == 6)) ||
                (blueprint.drumEnergy == "GROOVE" && stepInBar == 3)
            if (hasKick && localStepSec < 0.18) {
                val kickFreq = 48.0 + 95.0 * exp(-localStepSec * 38.0)
                val kickEnv = exp(-localStepSec * 16.0)
                val kick = sin(2.0 * PI * kickFreq * localStepSec) * kickEnv * 0.42
                drumLeft += kick
                drumRight += kick
            }

            // Snare / Clap on 2 and 6
            val hasSnare = (stepInBar == 2 || stepInBar == 6) && blueprint.drumEnergy != "CHILL"
            if (hasSnare && localStepSec < 0.16) {
                val snareEnv = exp(-localStepSec * 22.0)
                val body = sin(2.0 * PI * 185.0 * localStepSec) * 0.35
                val snap = noiseTable[i % noiseTable.size] * 0.65
                val snare = (body + snap) * snareEnv * 0.26
                drumLeft += snare
                drumRight += snare
            }

            // Hi-hat on eighth notes
            val hasHat = blueprint.drumEnergy == "DRIVING" ||
                (blueprint.drumEnergy == "GROOVE" && stepInBar % 2 == 1) ||
                (blueprint.drumEnergy == "CHILL" && stepInBar % 4 == 2)
            if (hasHat && localStepSec < 0.06) {
                val hatEnv = exp(-localStepSec * 55.0)
                val hat = noiseTable[(i * 3) % noiseTable.size] * hatEnv * 0.11
                drumLeft += hat * 0.85
                drumRight += hat * 1.15
            }

            // Stereo width between pad/lead & overall envelope
            val masterEnv = when {
                i < fadeInSamples -> i.toDouble() / fadeInSamples
                i > totalSamples - fadeOutSamples -> ((totalSamples - i).coerceAtLeast(0)).toDouble() / fadeOutSamples
                else -> 1.0
            }

            val rawL = (padSample * 1.06 + bassSample + leadSample * 0.92 + drumLeft) * masterEnv
            val rawR = (padSample * 0.94 + bassSample + leadSample * 1.08 + drumRight) * masterEnv

            val outL = (tanh(rawL * 1.15) * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            val outR = (tanh(rawR * 1.15) * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()

            byteBuf.putShort(outL)
            byteBuf.putShort(outR)
        }

        BufferedOutputStream(FileOutputStream(outFile)).use { bos ->
            writeWavHeader(bos, pcmBytes.size, SAMPLE_RATE, CHANNELS, BITS_PER_SAMPLE)
            bos.write(pcmBytes)
        }

        outFile
    }

    private fun scaleIntervalsFor(mode: String): List<Int> = when (mode.uppercase()) {
        "MINOR" -> listOf(0, 2, 3, 5, 7, 8, 10)
        "PENTATONIC" -> listOf(0, 2, 4, 7, 9)
        "SYNTHWAVE_DORIAN" -> listOf(0, 2, 3, 5, 7, 9, 10)
        else -> listOf(0, 2, 4, 5, 7, 9, 11)
    }

    private fun midiToFreq(midi: Int): Double = 440.0 * 2.0.pow((midi - 69) / 12.0)

    private fun smoothPadEnvelope(pos: Double): Double {
        val attack = (pos / 0.12).coerceIn(0.0, 1.0)
        val release = ((1.0 - pos) / 0.15).coerceIn(0.0, 1.0)
        return attack * release
    }

    private fun triangleWave(phase: Double): Double {
        val frac = phase - kotlin.math.floor(phase)
        return 1.0 - 4.0 * kotlin.math.abs(frac - 0.5)
    }

    private fun sawApprox(phase: Double): Double {
        val f = phase - kotlin.math.floor(phase)
        return 2.0 * f - 1.0 - 0.45 * sin(2.0 * PI * f)
    }

    private fun writeWavHeader(
        out: BufferedOutputStream,
        pcmDataSize: Int,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
    ) {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = (channels * bitsPerSample / 8).toShort()
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + pcmDataSize)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16) // PCM subchunk size
        header.putShort(1) // AudioFormat = PCM
        header.putShort(channels.toShort())
        header.putInt(sampleRate)
        header.putInt(byteRate)
        header.putShort(blockAlign)
        header.putShort(bitsPerSample.toShort())
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(pcmDataSize)
        out.write(header.array())
    }
}
