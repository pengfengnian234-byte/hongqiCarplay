package com.shilapi.xcertplay

/**
 * Masking applied to log text before it is shown in the in-app log viewer or copied to the
 * clipboard (reference implementation `cr3.d`: payload / key / token / phone number / IP / MAC). Lines are
 * redacted in place and never dropped so the surrounding context stays readable.
 */
internal object DiagnosticLogScrubber {
    private val PAYLOAD_HEX = Regex("(?i)(payload(?:Head|Hex)?|bodyHex|wireHex|headerHex|plainHex)=([0-9a-f]{8,})")
    private val TOKEN_KV = Regex("(?i)\\b(token|secret|key|pass(?:word|phrase)?|authorization|bearer)=([^\\s]+)")
    private val IPV4 = Regex("\\b(?:[0-9]{1,3}\\.){3}[0-9]{1,3}\\b")
    private val IPV6 = Regex("\\b(?:[a-fA-F0-9]{0,4}:){2,}[a-fA-F0-9:]+\\b")
    private val MAC = Regex("(?i)\\b(?:[a-f0-9]{2}:){5}[a-f0-9]{2}\\b")
    private val PHONE = Regex("(?<![0-9])[0-9]{11,}(?![0-9])")
    private val HEAD_HEX = Regex("(?i)\\bhead=([0-9a-f]{8,})")
    private val TITLE_KV = Regex("(?i)\\b(title|lyric|phoneNumber|phone_number|certificate|private.?key)=([^\\s]+)")
    private val PEER_KV = Regex("(?i)\\b(src|dst|peer|address)=([^\\s]+)")

    fun scrub(line: String): String {
        var s = line
        s = PAYLOAD_HEX.replace(s) { m -> m.groupValues[1] + "=[payload]" }
        s = HEAD_HEX.replace(s) { "head=[payload]" }
        s = TOKEN_KV.replace(s) { m -> m.groupValues[1] + "=[redacted]" }
        s = TITLE_KV.replace(s) { m -> m.groupValues[1] + "=[redacted]" }
        s = MAC.replace(s, "[hardware]")
        s = IPV4.replace(s, "[address]")
        s = IPV6.replace(s, "[address]")
        s = PEER_KV.replace(s) { m -> m.groupValues[1] + "=[address]" }
        s = PHONE.replace(s, "[number]")
        return s
    }

    fun scrubAll(lines: List<String>): List<String> = lines.map(::scrub)
}
