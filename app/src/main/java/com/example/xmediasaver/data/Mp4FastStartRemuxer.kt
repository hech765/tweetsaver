package com.example.xmediasaver.data

import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure Kotlin/Java implementation of the classic qt-faststart algorithm.
 * Moves the MP4 movie metadata (moov atom) from the end of the file to the beginning
 * (directly following the ftyp atom and preceding mdat).
 *
 * This enables instant playback and full compatibility with WhatsApp, Instagram,
 * web browsers, and media players that require streamable FastStart MP4s.
 */
object Mp4FastStartRemuxer {

    const val TAG = "TweetSaver/convert"

    private val ATOM_FTYP = fourCCToInt("ftyp")
    private val ATOM_MOOV = fourCCToInt("moov")
    private val ATOM_MDAT = fourCCToInt("mdat")
    private val ATOM_FREE = fourCCToInt("free")
    private val ATOM_SKIP = fourCCToInt("skip")
    private val ATOM_WIDE = fourCCToInt("wide")

    private val ATOM_TRAK = fourCCToInt("trak")
    private val ATOM_EDTS = fourCCToInt("edts")
    private val ATOM_MDIA = fourCCToInt("mdia")
    private val ATOM_MINF = fourCCToInt("minf")
    private val ATOM_DINF = fourCCToInt("dinf")
    private val ATOM_STBL = fourCCToInt("stbl")
    private val ATOM_STCO = fourCCToInt("stco")
    private val ATOM_CO64 = fourCCToInt("co64")
    private val ATOM_MVEX = fourCCToInt("mvex")
    private val ATOM_MOOF = fourCCToInt("moof")
    private val ATOM_TRAF = fourCCToInt("traf")
    private val ATOM_MFRA = fourCCToInt("mfra")
    private val ATOM_UDTA = fourCCToInt("udta")

    private val CONTAINER_ATOMS = setOf(
        ATOM_MOOV,
        ATOM_TRAK,
        ATOM_EDTS,
        ATOM_MDIA,
        ATOM_MINF,
        ATOM_DINF,
        ATOM_STBL,
        ATOM_MVEX,
        ATOM_MOOF,
        ATOM_TRAF,
        ATOM_MFRA,
        ATOM_UDTA
    )

    fun intToFourCC(type: Int): String {
        val b = byteArrayOf(
            ((type ushr 24) and 0xFF).toByte(),
            ((type ushr 16) and 0xFF).toByte(),
            ((type ushr 8) and 0xFF).toByte(),
            (type and 0xFF).toByte()
        )
        return String(b, Charsets.US_ASCII)
    }

    private fun logAtomLayout(filename: String, atoms: List<AtomInfo>) {
        val layout = atoms.joinToString(", ") { "${intToFourCC(it.type)}[${it.offset}..${it.offset + it.size}]" }
        try {
            Log.d(TAG, "Atom layout for $filename: $layout")
        } catch (_: Throwable) {
            println("$TAG: Atom layout for $filename: $layout")
        }
    }

    private fun fourCCToInt(fourCC: String): Int {
        val b = fourCC.toByteArray(Charsets.US_ASCII)
        return ((b[0].toInt() and 0xFF) shl 24) or
                ((b[1].toInt() and 0xFF) shl 16) or
                ((b[2].toInt() and 0xFF) shl 8) or
                (b[3].toInt() and 0xFF)
    }

    data class AtomInfo(
        val type: Int,
        val offset: Long,
        val size: Long,
        val headerSize: Int
    )

    /**
     * Checks if the MP4 file requires FastStart optimization and applies it if needed.
     *
     * @param inputFile The source MP4 file.
     * @param outputFile The destination MP4 file (must be distinct from inputFile).
     * @return true if the file was optimized (moov moved to front), false if already FastStart.
     */
    fun process(inputFile: File, outputFile: File): Boolean {
        if (!inputFile.exists() || inputFile.length() < 32) {
            throw IOException("Input file does not exist or is too small to be an MP4: ${inputFile.name}")
        }

        val atoms = parseTopLevelAtoms(inputFile)
        logAtomLayout(inputFile.name, atoms)

        val isFragmented = atoms.any { it.type == ATOM_MOOF }
        if (isFragmented) {
            try {
                Log.w(TAG, "File ${inputFile.name} is Fragmented MP4 (contains moof atoms). Relocation skipped.")
            } catch (_: Throwable) {
                println("$TAG: File ${inputFile.name} is Fragmented MP4 (contains moof atoms). Relocation skipped.")
            }
            if (inputFile.absolutePath != outputFile.absolutePath) {
                copyFile(inputFile, outputFile)
            }
            return false
        }

        val moovAtom = atoms.firstOrNull { it.type == ATOM_MOOV }
            ?: throw IOException("No 'moov' atom found in MP4 file: ${inputFile.name}")
        val mdatAtom = atoms.firstOrNull { it.type == ATOM_MDAT }
            ?: throw IOException("No 'mdat' atom found in MP4 file: ${inputFile.name}")

        // If moov is already before mdat, the file is already FastStart compliant!
        if (moovAtom.offset < mdatAtom.offset) {
            if (inputFile.absolutePath != outputFile.absolutePath) {
                copyFile(inputFile, outputFile)
            }
            return false
        }

        // moov is AFTER mdat -> relocation is needed!
        relocateMoovToFront(inputFile, outputFile, atoms, moovAtom, mdatAtom)
        return true
    }

    /**
     * Parses the top-level atom boxes of the MP4 file.
     */
    private fun parseTopLevelAtoms(file: File): List<AtomInfo> {
        val atoms = mutableListOf<AtomInfo>()
        val fileLength = file.length()

        RandomAccessFile(file, "r").use { raf ->
            var offset = 0L
            val headerBuffer = ByteArray(16)

            while (offset + 8 <= fileLength) {
                raf.seek(offset)
                raf.readFully(headerBuffer, 0, 8)

                val size32 = ((headerBuffer[0].toInt() and 0xFF).toLong() shl 24) or
                        ((headerBuffer[1].toInt() and 0xFF).toLong() shl 16) or
                        ((headerBuffer[2].toInt() and 0xFF).toLong() shl 8) or
                        (headerBuffer[3].toInt() and 0xFF).toLong()

                val type = ((headerBuffer[4].toInt() and 0xFF) shl 24) or
                        ((headerBuffer[5].toInt() and 0xFF) shl 16) or
                        ((headerBuffer[6].toInt() and 0xFF) shl 8) or
                        (headerBuffer[7].toInt() and 0xFF)

                var atomSize = size32
                var headerSize = 8

                if (size32 == 1L) {
                    // 64-bit extended size
                    if (offset + 16 > fileLength) break
                    raf.readFully(headerBuffer, 8, 8)
                    var size64 = 0L
                    for (i in 8 until 16) {
                        size64 = (size64 shl 8) or (headerBuffer[i].toLong() and 0xFF)
                    }
                    atomSize = size64
                    headerSize = 16
                } else if (size32 == 0L) {
                    // Size 0 indicates atom extends to end of file
                    atomSize = fileLength - offset
                }

                if (atomSize < headerSize) break

                atoms.add(AtomInfo(type, offset, atomSize, headerSize))
                offset += atomSize
                if (offset > fileLength) break
            }
        }
        return atoms
    }

    /**
     * Moves moov atom before mdat and adjusts chunk offset tables (stco and co64).
     */
    private fun relocateMoovToFront(
        inputFile: File,
        outputFile: File,
        atoms: List<AtomInfo>,
        moovAtom: AtomInfo,
        mdatAtom: AtomInfo
    ) {
        val moovSize = moovAtom.size
        if (moovSize > 64 * 1024 * 1024) {
            throw IOException("moov atom exceeds 64MB limit: $moovSize bytes")
        }

        // Read moov atom completely into memory
        val moovBytes = ByteArray(moovSize.toInt())
        RandomAccessFile(inputFile, "r").use { raf ->
            raf.seek(moovAtom.offset)
            raf.readFully(moovBytes)
        }

        val moovBuffer = ByteBuffer.wrap(moovBytes).order(ByteOrder.BIG_ENDIAN)

        // Patch all stco (32-bit) and co64 (64-bit) chunk offsets by +moovSize
        patchChunkOffsets(moovBuffer, 0, moovSize.toInt(), moovSize)

        // Write destination file:
        // 1. All atoms that precede mdat (e.g. ftyp)
        // 2. Patched moov atom
        // 3. mdat and any trailing atoms up to moov (and after moov if any)
        if (outputFile.exists()) {
            outputFile.delete()
        }

        FileInputStream(inputFile).use { inStream ->
            val inChannel = inStream.channel
            FileOutputStream(outputFile).use { outStream ->
                val outChannel = outStream.channel

                // 1. Write atoms before mdat
                val preMdatBytes = mdatAtom.offset
                if (preMdatBytes > 0) {
                    var transferred = 0L
                    while (transferred < preMdatBytes) {
                        val count = inChannel.transferTo(transferred, preMdatBytes - transferred, outChannel)
                        if (count <= 0) break
                        transferred += count
                    }
                }

                // 2. Write patched moov atom
                moovBuffer.position(0)
                while (moovBuffer.hasRemaining()) {
                    outChannel.write(moovBuffer)
                }

                // 3. Write mdat atom and everything else up to moov
                var mdatReadPos = mdatAtom.offset
                val bytesToMoov = moovAtom.offset - mdatAtom.offset
                var transferred = 0L
                while (transferred < bytesToMoov) {
                    val count = inChannel.transferTo(mdatReadPos + transferred, bytesToMoov - transferred, outChannel)
                    if (count <= 0) break
                    transferred += count
                }

                // 4. If there was data after moov, transfer it as well
                val postMoovOffset = moovAtom.offset + moovAtom.size
                val fileLength = inputFile.length()
                if (postMoovOffset < fileLength) {
                    val postMoovBytes = fileLength - postMoovOffset
                    transferred = 0L
                    while (transferred < postMoovBytes) {
                        val count = inChannel.transferTo(postMoovOffset + transferred, postMoovBytes - transferred, outChannel)
                        if (count <= 0) break
                        transferred += count
                    }
                }
            }
        }
    }

    /**
     * Recursively traverses atoms within moov to patch stco and co64 tables.
     */
    private fun patchChunkOffsets(buffer: ByteBuffer, startOffset: Int, endOffset: Int, shift: Long) {
        var offset = startOffset
        while (offset + 8 <= endOffset) {
            val size32 = buffer.getInt(offset).toLong() and 0xFFFFFFFFL
            val type = buffer.getInt(offset + 4)

            var atomSize = size32
            var headerSize = 8

            if (size32 == 1L) {
                if (offset + 16 > endOffset) break
                atomSize = buffer.getLong(offset + 8)
                headerSize = 16
            } else if (size32 == 0L) {
                atomSize = (endOffset - offset).toLong()
            }

            if (atomSize < headerSize) break
            val atomEnd = (offset + atomSize).toInt()
            if (atomEnd > endOffset) break

            if (type in CONTAINER_ATOMS) {
                // Recursively traverse container atom payload
                patchChunkOffsets(buffer, offset + headerSize, atomEnd, shift)
            } else if (type == ATOM_STCO) {
                // stco: 4 bytes size, 4 bytes type, 1 byte version, 3 bytes flags, 4 bytes entry count
                val stcoPos = offset + headerSize
                if (stcoPos + 8 <= atomEnd) {
                    val entryCount = buffer.getInt(stcoPos + 4).toLong() and 0xFFFFFFFFL
                    var entryPos = stcoPos + 8
                    for (i in 0 until entryCount) {
                        if (entryPos + 4 > atomEnd) break
                        val oldOffset = buffer.getInt(entryPos).toLong() and 0xFFFFFFFFL
                        val newOffset = oldOffset + shift
                        buffer.putInt(entryPos, newOffset.toInt())
                        entryPos += 4
                    }
                }
            } else if (type == ATOM_CO64) {
                // co64: 4 bytes size, 4 bytes type, 1 byte version, 3 bytes flags, 4 bytes entry count
                val co64Pos = offset + headerSize
                if (co64Pos + 8 <= atomEnd) {
                    val entryCount = buffer.getInt(co64Pos + 4).toLong() and 0xFFFFFFFFL
                    var entryPos = co64Pos + 8
                    for (i in 0 until entryCount) {
                        if (entryPos + 8 > atomEnd) break
                        val oldOffset = buffer.getLong(entryPos)
                        val newOffset = oldOffset + shift
                        buffer.putLong(entryPos, newOffset)
                        entryPos += 8
                    }
                }
            }

            offset = atomEnd
        }
    }

    private fun copyFile(src: File, dst: File) {
        FileInputStream(src).use { inStream ->
            FileOutputStream(dst).use { outStream ->
                inStream.channel.transferTo(0, src.length(), outStream.channel)
            }
        }
    }
}
