package com.dripps.lodserver1201.util;

import net.minecraft.text.MutableText;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

// shared title header prepended to every /lodserver(-c) command's feedback: a bold single
// letter mark (S in red for server commands, C in green for client commands), a gray dash,
// then the full invocable command ("/lodserver status" etc) in gold - with any embedded
// variables (player names, debug levels, dimension ids, ...) in their own specific color,
// or blue as the generic fallback
public final class CommandTitles {
    private CommandTitles() {
    }

    private static final String SERVER_COMMAND_PREFIX = "/lodserver ";
    private static final String CLIENT_COMMAND_PREFIX = "/lodserver-c ";

    private static final Style SERVER_MARK_STYLE = Style.EMPTY.withBold(true).withColor(Formatting.RED);
    private static final Style CLIENT_MARK_STYLE = Style.EMPTY.withBold(true).withColor(Formatting.GREEN);
    private static final Style DASH_STYLE = Style.EMPTY.withBold(false).withColor(Formatting.GRAY);
    private static final Style DEFAULT_STYLE = Style.EMPTY.withBold(false).withColor(Formatting.BLUE);
    private static final Style BODY_STYLE = Style.EMPTY.withBold(false).withColor(Formatting.GRAY);

    public static Text server(Text command, String body) {
        return build(SERVER_MARK_STYLE, "S", SERVER_COMMAND_PREFIX, command, wrapBody(body));
    }

    public static Text server(Text command, Text body) {
        return build(SERVER_MARK_STYLE, "S", SERVER_COMMAND_PREFIX, command, body);
    }

    public static Text client(Text command, String body) {
        return build(CLIENT_MARK_STYLE, "C", CLIENT_COMMAND_PREFIX, command, wrapBody(body));
    }

    public static Text client(Text command, Text body) {
        return build(CLIENT_MARK_STYLE, "C", CLIENT_COMMAND_PREFIX, command, body);
    }

    private static Text wrapBody(String body) {
        return body == null || body.isEmpty() ? null : Text.literal(body).setStyle(BODY_STYLE);
    }

    private static Text build(Style markStyle, String mark, String commandPrefix, Text command, Text body) {
        MutableText title = Text.literal(mark).setStyle(markStyle)
                .append(Text.literal(" - ").setStyle(DASH_STYLE))
                .append(TextUtil.commandLiteral(commandPrefix))
                .append(command);
        if (body == null) {
            return title;
        }
        return title.append(Text.literal("\n").setStyle(DEFAULT_STYLE)).append(body);
    }
}
