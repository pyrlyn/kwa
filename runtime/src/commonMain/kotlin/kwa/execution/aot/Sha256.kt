package kwa.execution.aot

// SHA-256 (FIPS 180-4), for the module hash in artifact headers. The runtime has no dependencies,
// so it carries its own; it hashes a module once per compile and once per load.

private const val BLOCK_BYTES = 64
private const val DIGEST_BYTES = 32
private const val ROUNDS = 64
private const val MESSAGE_WORDS = 16
private const val LENGTH_BYTES = 8
private const val PADDING_MARKER = 0x80
private const val BYTE_MASK = 0xFF
private const val BITS_PER_BYTE = 8
private const val WORD_BYTES = 4

// The positions of the working variables a to h in the state.
private const val A = 0
private const val B = 1
private const val C = 2
private const val E = 4
private const val F = 5
private const val G = 6
private const val H = 7

private val INITIAL =
    intArrayOf(
        0x6a09e667, -0x4498517b, 0x3c6ef372, -0x5ab00ac6, 0x510e527f, -0x64fa9774, 0x1f83d9ab, 0x5be0cd19,
    )

private val K =
    longArrayOf(
        0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
        0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
        0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
        0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
        0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
        0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
    ).let { words -> IntArray(words.size) { words[it].toInt() } }

// The rotation amounts of the specification's Σ and σ functions.
private const val S0_A = 2
private const val S0_B = 13
private const val S0_C = 22
private const val S1_A = 6
private const val S1_B = 11
private const val S1_C = 25
private const val L0_A = 7
private const val L0_B = 18
private const val L0_C = 3
private const val L1_A = 17
private const val L1_B = 19
private const val L1_C = 10

// The schedule reads the words 2, 7, 15 and 16 positions back.
private const val BACK_2 = 2
private const val BACK_7 = 7
private const val BACK_15 = 15
private const val BACK_16 = 16

/** The SHA-256 digest of [data]: 32 bytes. */
internal fun sha256(data: ByteArray): ByteArray {
    val paddedSize = ((data.size + LENGTH_BYTES) / BLOCK_BYTES + 1) * BLOCK_BYTES
    val padded = data.copyOf(paddedSize)
    padded[data.size] = PADDING_MARKER.toByte()
    val bitLength = data.size.toLong() * BITS_PER_BYTE
    for (at in 0 until LENGTH_BYTES) {
        padded[paddedSize - 1 - at] = (bitLength ushr (at * BITS_PER_BYTE)).toInt().toByte()
    }
    val state = INITIAL.copyOf()
    val w = IntArray(ROUNDS)
    for (block in 0 until paddedSize / BLOCK_BYTES) {
        for (t in 0 until MESSAGE_WORDS) {
            var word = 0
            for (b in 0 until WORD_BYTES) {
                word = (word shl BITS_PER_BYTE) or (padded[block * BLOCK_BYTES + t * WORD_BYTES + b].toInt() and BYTE_MASK)
            }
            w[t] = word
        }
        for (t in MESSAGE_WORDS until ROUNDS) {
            val x = w[t - BACK_15]
            val y = w[t - BACK_2]
            val s0 = x.rotateRight(L0_A) xor x.rotateRight(L0_B) xor (x ushr L0_C)
            val s1 = y.rotateRight(L1_A) xor y.rotateRight(L1_B) xor (y ushr L1_C)
            w[t] = w[t - BACK_16] + s0 + w[t - BACK_7] + s1
        }
        val v = state.copyOf()
        for (t in 0 until ROUNDS) {
            val e = v[E]
            val a = v[A]
            val t1 = v[H] + (e.rotateRight(S1_A) xor e.rotateRight(S1_B) xor e.rotateRight(S1_C)) +
                ((e and v[F]) xor (e.inv() and v[G])) + K[t] + w[t]
            val t2 = (a.rotateRight(S0_A) xor a.rotateRight(S0_B) xor a.rotateRight(S0_C)) +
                ((a and v[B]) xor (a and v[C]) xor (v[B] and v[C]))
            // h = g, g = f, f = e, e = d + t1, d = c, c = b, b = a, a = t1 + t2
            v.copyInto(v, B, A, H)
            v[E] += t1
            v[A] = t1 + t2
        }
        for (at in state.indices) state[at] += v[at]
    }
    return ByteArray(DIGEST_BYTES) { (state[it / WORD_BYTES] ushr ((WORD_BYTES - 1 - it % WORD_BYTES) * BITS_PER_BYTE)).toByte() }
}
