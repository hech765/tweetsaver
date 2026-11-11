package com.example.xmediasaver.data

import kotlin.math.PI
import kotlin.math.floor

object SyndicationTokenGenerator {
    /**
     * Generates the syndication request token derived from the numeric Tweet ID
     * ported from react-tweet / x-video-download:
     * ((Number(id) / 1e15) * Math.PI).toString(36).replace(/(0+|\.)/g, '')
     */
    fun generateToken(tweetId: String): String {
        val num = tweetId.toDoubleOrNull() ?: return "x"
        val value = (num / 1e15) * PI
        val intPart = floor(value).toLong()
        var fracPart = value - intPart

        val sb = StringBuilder()
        sb.append(intPart.toString(36))
        for (i in 0 until 12) {
            fracPart *= 36.0
            val digit = floor(fracPart).toInt()
            sb.append(digit.toString(36))
            fracPart -= digit
            if (fracPart <= 0.0) break
        }
        return sb.toString().replace(Regex("[0.]"), "")
    }
}
