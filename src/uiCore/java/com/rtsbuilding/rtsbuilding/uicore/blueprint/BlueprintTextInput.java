package com.rtsbuilding.rtsbuilding.uicore.blueprint;

/** 蓝图命名和搜索共用的单行输入规则。长度沿用 UTF-16 上限，不能截断扩展汉字。 */
public final class BlueprintTextInput {
    private char pendingHigh;

    /** Minecraft 分两次发送非 BMP 字符，等两个代理项都到达再更新草稿。 */
    public String typed(char value) {
        char high = pendingHigh;
        pendingHigh = 0;
        if (Character.isHighSurrogate(value)) {
            pendingHigh = value;
            return "";
        }
        if (Character.isLowSurrogate(value)) {
            return high == 0 ? "" : new String(new char[] {high, value});
        }
        return printable(value) ? String.valueOf(value) : "";
    }

    public static String singleLine(String text, int maxLength) {
        if (text == null || text.isEmpty() || maxLength <= 0) return "";
        StringBuilder line = new StringBuilder(Math.min(text.length(), maxLength));
        for (int i = 0; i < text.length() && line.length() < maxLength; ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (!printable(cp) || Character.getType(cp) == Character.SURROGATE) continue;
            if (line.length() + Character.charCount(cp) > maxLength) break;
            line.appendCodePoint(cp);
        }
        return line.toString();
    }

    private static boolean printable(int cp) {
        return !Character.isISOControl(cp) && cp != '\u00a7' && cp != '\u2028' && cp != '\u2029';
    }

    public static String backspace(String text) {
        return text.isEmpty() ? "" : text.substring(0, text.offsetByCodePoints(text.length(), -1));
    }
}
