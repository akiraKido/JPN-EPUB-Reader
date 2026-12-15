package com.jpnepub.reader.vrender

/**
 * Japanese automatic line-break constraints (JLReq §3.1.7–8). Explicit author
 * line/paragraph/page breaks are not changed by these rules.
 */
internal object Kinsoku {
    private val noLineEnd = "([｛{〔〈《「『【〘〖〝〚（［｟‘“«‹｢".toSet()
    private val noLineStart =
        (")]｝}〕〉》」』】〙〗〟〛）］｠’”»›｣" +
            "、。，．､｡・･：；？！‼⁇⁈⁉,.!?;:％%°′″‐゠–ーｰ" +
            "ヽヾゝゞ々〻゛゜ぁぃぅぇぉっゃゅょゎゕゖァィゥェォッャュョヮヵヶ" +
            "ㇰㇱㇲㇳㇴㇵㇶㇷㇸㇹㇺㇻㇼㇽㇾㇿｧｨｩｪｫｯｬｭｮ").toSet()

    fun isSpace(cp: Int): Boolean = Character.isSpaceChar(cp)

    fun skipTextControl(ch: Char): Boolean = ch == '\n' || ch == '\r' || ch == '\t'

    fun keepTogether(left: Int, right: Int): Boolean =
        (left in 0..0xffff && left.toChar() in noLineEnd) ||
            (right in 0..0xffff && right.toChar() in noLineStart) ||
            (left == right && (left == '…'.code || left == '‥'.code || left == '―'.code || left == '—'.code))
}
