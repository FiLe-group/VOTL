package dev.fileeditor.votl.utils.message;

import java.awt.Color;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import dev.fileeditor.votl.utils.CastUtil;
import dev.fileeditor.votl.utils.file.lang.LocaleUtil;
import net.dv8tion.jda.api.entities.User;
import org.jetbrains.annotations.Nullable;

public class MessageUtil {
	private static final DecimalFormat decimalFormat = new DecimalFormat("# ### ###");

	private static final Pattern rolePattern = Pattern.compile("<@&(\\d+)>", Pattern.CASE_INSENSITIVE);

	public static String capitalize(final String str) {
		if (str == null || str.isEmpty()) {
			return "";
		}

		return str.substring(0, 1).toUpperCase() + str.substring(1).toLowerCase();
	}

	public static List<Long> getRoleIdsFromString(String text) {
		final List<Long> ids = new ArrayList<>();
		if (text.contains("+")) ids.add(0L);

		Matcher roleMatcher = rolePattern.matcher(text);
		while (roleMatcher.find()) {
			ids.add(CastUtil.castLong(roleMatcher.group(1)));
		}
		
		return ids;
	}

	@Nullable
	public static Color getColor(String input) {
		input = input.toLowerCase();

		if (input.equals("random")) {
			int r = ThreadLocalRandom.current().nextInt(256);
			int g = ThreadLocalRandom.current().nextInt(256);
			int b = ThreadLocalRandom.current().nextInt(256);

			return new Color(r, g, b);
		}

		Color color;
		if (input.length() == 7 && input.startsWith("#")) {
			try {
				color = Color.decode(input);
			} catch (NumberFormatException ignored) {
				return null;
			}
		} else if (input.length() == 6) {
			try {
				color = Color.decode("#"+input);
			} catch (NumberFormatException ignored) {
				return null;
			}
		} else if (input.contains(",")) {
			String[] rgb = Arrays.copyOf(input.split(","), 3);
			try {
				color = new Color(Integer.parseInt(rgb[0]), Integer.parseInt(rgb[1]), Integer.parseInt(rgb[2]));
			} catch (IllegalArgumentException ignored) {
				return null;
			}
		} else {
			return null;
		}

		return color;
	}

	public static String getFormattedUsers(LocaleUtil lu, User... users) {
		return getFormattedUsers(lu, Stream.of(users)
			.map(User::getEffectiveName)
			.toArray(String[]::new));
	}

	public static String getFormattedUsers(LocaleUtil lu, String... names) {
		if (names.length == 1)
			return "**" + escapeAll(names[0]) + "**";

		StringBuilder builder = new StringBuilder();
		for (String name : names) {
			if (!builder.isEmpty())
				builder.append(", ");

			builder.append("**").append(escapeAll(name)).append("**");
		}

		return replaceLast(builder.toString(), ", ", " "+lu.getText("misc.and")+" ");
	}

	public static String replaceLast(String input, String target, String replacement) {
		if (!input.contains(target))
			return input;

		StringBuilder builder = new StringBuilder(input);
		builder.replace(input.lastIndexOf(target), input.lastIndexOf(target) + 1, replacement);

		return builder.toString();
	}

	public static String formatNumber(long number) {
		return decimalFormat.format(number);
	}

	private static String escapeAll(String name) {
		return name.replace("*", "\\*")
			.replace("_", "\\_")
			.replace("`", "\\`")
			.replace("~", "\\~");
	}

	public static String limitString(String text, int limit) {
		if (text == null) return "";
		if (text.length() > limit)
			return text.substring(0, limit-3) + "...";
		return text;
	}

	/** Same as {@link #limitString}, but the limit is the size in UTF-8. Never cuts a character in half. */
	public static String limitBytes(String text, int limit) {
		if (text == null) return "";
		if (text.getBytes(StandardCharsets.UTF_8).length <= limit) return text;
		ByteBuffer buffer = ByteBuffer.allocate(limit-3);
		StandardCharsets.UTF_8.newEncoder()
			.onMalformedInput(CodingErrorAction.REPLACE)
			.encode(CharBuffer.wrap(text), buffer, true);
		return new String(buffer.array(), 0, buffer.position(), StandardCharsets.UTF_8) + "...";
	}

	public static String formatKey(String text) {
		return capitalize(text).replace("_", " ");
	}

}
