package com.nous.camera.engine.quality

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException

/** Standalone adapter to the exact production P1 photometric metrics, not the Android validator.
 * Binary protocol: width, height, source RGB bytes, candidate RGB bytes; 13 big-endian floats,
 * then structure/texture/color flags. No file paths or arbitrary execution in the protocol.
 */
fun main() {
    val input = DataInputStream(BufferedInputStream(System.`in`))
    val output = DataOutputStream(BufferedOutputStream(System.out))
    while (true) {
        val w = try { input.readInt() } catch (_: EOFException) { break }
        val h = input.readInt()
        require(w in 1..512 && h in 1..512)
        fun readImage(): IntArray = IntArray(w * h) {
            (0xff shl 24) or (input.readUnsignedByte() shl 16) or
                (input.readUnsignedByte() shl 8) or input.readUnsignedByte()
        }
        val a = readImage()
        val b = readImage()
        val m = PhotometricQuality.measure(a, b, w, h)
        listOf(m.structure, m.edgeRetention, m.detailRatio, m.flatNoiseExcess,
            m.flatCorruptionFraction, m.colorDrift, m.colorDriftFraction, m.sourceMean,
            m.candidateMean, m.sourceChroma, m.candidateChroma, m.shadowClipDelta,
            m.channelClipDelta).forEach(output::writeFloat)
        output.writeBoolean(m.structureOk)
        output.writeBoolean(m.textureOk)
        output.writeBoolean(m.colorOk)
        output.flush()
    }
}
