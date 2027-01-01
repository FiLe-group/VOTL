package dev.fileeditor.votl.utils;

import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import dev.fileeditor.votl.utils.database.managers.TicketManager.TicketTimes;
import dev.fileeditor.votl.utils.file.lang.LocaleUtil;
import net.dv8tion.jda.api.interactions.DiscordLocale;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Summary of a set of tickets. Times are medians in seconds - one ticket left over a weekend would
 * otherwise outweigh every quick reply. {@code null} when no ticket got that far.
 */
public record TicketStats(int opened, int replied, @Nullable Long replyTime, int closed, @Nullable Long closeTime,
						  int rated, @Nullable Double rating) {

	@NotNull
	public static TicketStats of(@NotNull Collection<TicketTimes> tickets) {
		List<Long> replies = tickets.stream().filter(t -> t.repliedAt() != null).map(t -> t.repliedAt() - t.createdAt()).toList();
		List<Long> closes = tickets.stream().filter(t -> t.closedAt() != null).map(t -> t.closedAt() - t.createdAt()).toList();
		List<Integer> ratings = tickets.stream().map(TicketTimes::rating).filter(Objects::nonNull).toList();
		return new TicketStats(
			tickets.size(), replies.size(), median(replies), closes.size(), median(closes),
			ratings.size(), ratings.isEmpty() ? null : ratings.stream().mapToInt(Integer::intValue).average().orElseThrow()
		);
	}

	/** Only what this member did: tickets they replied to first, and ratings given to them. */
	@NotNull
	public static TicketStats ofStaff(@NotNull Collection<TicketTimes> tickets, long staffId) {
		TicketStats replies = of(tickets.stream().filter(t -> Objects.equals(t.repliedBy(), staffId)).toList());
		TicketStats ratings = of(tickets.stream().filter(t -> Objects.equals(ratedStaff(t), staffId)).toList());
		return new TicketStats(replies.opened, replies.replied, replies.replyTime, replies.closed, replies.closeTime, ratings.rated, ratings.rating);
	}

	/** Same choice as {@code RatedTicket#staffId}. */
	@Nullable
	public static Long ratedStaff(@NotNull TicketTimes ticket) {
		return ticket.modId() != null ? ticket.modId() : ticket.repliedBy();
	}

	/** Everyone who replied first or was rated, most replies first. */
	@NotNull
	public static Map<Long, TicketStats> byStaff(@NotNull Collection<TicketTimes> tickets) {
		return tickets.stream()
			.flatMap(t -> Stream.of(Optional.ofNullable(t.repliedBy()), Optional.ofNullable(t.rating() == null ? null : ratedStaff(t))))
			.flatMap(Optional::stream)
			.distinct()
			.map(id -> Map.entry(id, ofStaff(tickets, id)))
			.sorted(Comparator.comparingInt((Map.Entry<Long, TicketStats> entry) -> entry.getValue().replied()).reversed())
			.collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (a, _) -> a, LinkedHashMap::new));
	}

	public boolean isEmpty() {
		return replied == 0 && rated == 0;
	}

	/** For example {@code 4.6 (12)}, or a dash. */
	@NotNull
	public String formatRating() {
		return rating == null ? "-" : String.format(Locale.ROOT, "%.1f (%d)", rating, rated);
	}

	@NotNull
	public String formatReplyTime(@NotNull LocaleUtil lu, @NotNull DiscordLocale locale) {
		return formatTime(lu, locale, replyTime);
	}

	@NotNull
	public String formatCloseTime(@NotNull LocaleUtil lu, @NotNull DiscordLocale locale) {
		return formatTime(lu, locale, closeTime);
	}

	private static String formatTime(LocaleUtil lu, DiscordLocale locale, @Nullable Long seconds) {
		return seconds == null ? "-" : formatTime(seconds,
			lu.getLocalized(locale, "misc.time.d"), lu.getLocalized(locale, "misc.time.h"), lu.getLocalized(locale, "misc.time.m"));
	}

	// The two largest units are precise enough here
	static String formatTime(long seconds, String d, String h, String m) {
		long minutes = Math.max(1, seconds / 60);
		long hours = minutes / 60;
		long days = hours / 24;
		if (days > 0) return hours % 24 == 0 ? days + d : "%d%s %d%s".formatted(days, d, hours % 24, h);
		if (hours > 0) return minutes % 60 == 0 ? hours + h : "%d%s %d%s".formatted(hours, h, minutes % 60, m);
		return minutes + m;
	}

	@Nullable
	public static Long median(List<Long> values) {
		if (values.isEmpty()) return null;
		List<Long> sorted = values.stream().sorted().toList();
		int middle = sorted.size() / 2;
		return sorted.size() % 2 == 1 ? sorted.get(middle) : (sorted.get(middle - 1) + sorted.get(middle)) / 2;
	}

}
