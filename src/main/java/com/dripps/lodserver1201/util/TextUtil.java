package com.dripps.lodserver1201.util;

import net.minecraft.text.MutableText;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

// shared helpers for building command output as styled Text instead of plain strings, so
// colors render consistently everywhere: true in green (a), false in red (c), player names
// in aqua (b), plain/other text in gray (7), command literals in gold (6), and anything left
// without a more specific color in blue (9) as the fallback
public final class TextUtil {
    private TextUtil() {
    }

    // Style.EMPTY only means "nothing set on this component" - unset fields (bold, color,
    // ...) still inherit from whatever ancestor component they're appended under. every style
    // here sets bold explicitly to false so nothing accidentally inherits the bold title.
    private static final Style TRUE_STYLE = Style.EMPTY.withBold(false).withColor(Formatting.GREEN);
    private static final Style FALSE_STYLE = Style.EMPTY.withBold(false).withColor(Formatting.RED);
    private static final Style PLAIN_STYLE = Style.EMPTY.withBold(false).withColor(Formatting.GRAY);
    private static final Style PLAYER_NAME_STYLE = Style.EMPTY.withBold(false).withColor(Formatting.AQUA);
    private static final Style COMMAND_LITERAL_STYLE = Style.EMPTY.withBold(false).withColor(Formatting.GOLD);
    private static final Style VARIABLE_STYLE = Style.EMPTY.withBold(false).withColor(Formatting.BLUE);

    public static MutableText bool(boolean value) {
        return value
                ? Text.literal("true").setStyle(TRUE_STYLE)
                : Text.literal("false").setStyle(FALSE_STYLE);
    }

    public static MutableText line(String label, boolean value) {
        return Text.literal(label + ": ").setStyle(PLAIN_STYLE).append(bool(value));
    }

    public static MutableText line(String label, Object value) {
        return Text.literal(label + ": ").setStyle(PLAIN_STYLE).append(variable(value));
    }

    // width every "label:" is padded to in a status block, so the colored values that follow
    // line up underneath each other - widest label across both status commands is
    // "Session LOD Generated:" (22 chars) plus a 1-char buffer
    private static final int STATUS_LABEL_WIDTH = 23;

    public static MutableText alignedLine(String label, boolean value) {
        return Text.literal(String.format("%-" + STATUS_LABEL_WIDTH + "s", label + ":")).setStyle(PLAIN_STYLE).append(bool(value));
    }

    public static MutableText alignedLine(String label, Object value) {
        return Text.literal(String.format("%-" + STATUS_LABEL_WIDTH + "s", label + ":")).setStyle(PLAIN_STYLE).append(variable(value));
    }

    public static MutableText plain(String text) {
        return Text.literal(text).setStyle(PLAIN_STYLE);
    }

    public static MutableText playerName(String name) {
        return Text.literal(name).setStyle(PLAYER_NAME_STYLE);
    }

    // static/literal part of a command title, e.g. "status" or "import all "
    public static MutableText commandLiteral(String text) {
        return Text.literal(text).setStyle(COMMAND_LITERAL_STYLE);
    }

    // fallback color for a variable command part with no more specific color of its own
    // (e.g. a debug level number or a dimension id) - player names use playerName() instead
    public static MutableText variable(Object value) {
        return Text.literal(String.valueOf(value)).setStyle(VARIABLE_STYLE);
    }

    // command name as shown in a /help listing - same blue as variable(), named separately
    // since it's a distinct use case (a title's command name uses commandLiteral()/gold instead)
    public static MutableText helpCommand(String text) {
        return Text.literal(text).setStyle(VARIABLE_STYLE);
    }

    // one /help entry: "<command> - <description>" with the command colored, description plain
    public static MutableText helpEntry(String command, String description) {
        return helpCommand(command).append(plain(" - " + description));
    }

    // "current debug level: <level> (<label>)" plus the 0-3 legend, level numbers colored
    public static MutableText debugQueryBody(int level) {
        MutableText header = Text.literal("current debug level: ").setStyle(PLAIN_STYLE)
                .append(variable(level))
                .append(plain(" (" + DebugLevel.fromLevel(level).label + ")"));

        DebugLevel[] all = DebugLevel.values();
        MutableText[] lines = new MutableText[1 + all.length];
        lines[0] = header;
        for (int i = 0; i < all.length; i++) {
            lines[i + 1] = variable(all[i].level).append(plain(": " + all[i].label));
        }
        return joinLines(lines);
    }

    // "debug level set to <level> (<label>)", level colored
    public static MutableText debugSetBody(int level) {
        return plain("debug level set to ").append(variable(level)).append(plain(" (" + DebugLevel.fromLevel(level).label + ")"));
    }

    public static MutableText joinLines(MutableText... lines) {
        MutableText result = Text.literal("").setStyle(PLAIN_STYLE);
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) {
                result.append(Text.literal("\n"));
            }
            result.append(lines[i]);
        }
        return result;
    }
}
