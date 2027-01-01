package dev.fileeditor.votl.commands.ticketing;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import dev.fileeditor.votl.base.command.SlashCommand;
import dev.fileeditor.votl.base.command.SlashCommandEvent;
import dev.fileeditor.votl.objects.AccessPermission;
import dev.fileeditor.votl.objects.CmdModule;
import dev.fileeditor.votl.objects.constants.CmdCategory;
import dev.fileeditor.votl.utils.TicketStats;
import dev.fileeditor.votl.utils.database.managers.TicketManager.TicketTimes;
import dev.fileeditor.votl.utils.exception.FormatterException;
import dev.fileeditor.votl.utils.message.MessageUtil;
import dev.fileeditor.votl.utils.message.TimeUtil;

import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.interactions.DiscordLocale;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;

public class TicketStatsCmd extends SlashCommand {

	private static final Duration DEFAULT_PERIOD = Duration.ofDays(30);
	private static final int MAX_TYPES = 15;
	private static final int MAX_STAFF = 10;

	public TicketStatsCmd() {
		this.name = "tstats";
		this.path = "bot.ticketing.tstats";
		this.options = List.of(
			new OptionData(OptionType.USER, "user", lu.getText(path+".user.help")),
			new OptionData(OptionType.STRING, "start_date", lu.getText(path+".start_date.help"))
				.setRequiredLength(10, 10),
			new OptionData(OptionType.STRING, "end_date", lu.getText(path+".end_date.help"))
				.setRequiredLength(10, 10)
		);
		this.module = CmdModule.TICKETING;
		this.category = CmdCategory.TICKETING;
		this.requiredPermission = AccessPermission.CMD_MOD_STATS;
		addMiddlewares(
			"throttle:user,1,10"
		);
	}

	@Override
	protected void execute(SlashCommandEvent event) {
		assert event.getGuild() != null;
		final long guildId = event.getGuild().getIdLong();

		Instant from, to;
		try {
			to = event.hasOption("end_date") ? TimeUtil.stringToDate(event.optString("end_date")) : Instant.now();
			from = event.hasOption("start_date") ? TimeUtil.stringToDate(event.optString("start_date")) : to.minus(DEFAULT_PERIOD);
		} catch (FormatterException ex) {
			editError(event, ex.getPath());
			return;
		}
		if (!from.isBefore(to)) {
			editError(event, path+".wrong_date");
			return;
		}

		final User user = event.optUser("user");
		final List<TicketTimes> tickets = bot.getDBUtil().tickets.getTicketTimes(guildId,
			user == null ? null : user.getIdLong(), from.getEpochSecond(), to.getEpochSecond());
		if (tickets.isEmpty()) {
			editError(event, path+".empty");
			return;
		}

		final DiscordLocale locale = lu.getLocale(event);
		StringBuilder builder = new StringBuilder("%s - %s\n\n".formatted(TimeUtil.formatTime(from, false), TimeUtil.formatTime(to, false)));
		if (user != null) {
			TicketStats stats = TicketStats.ofStaff(tickets, user.getIdLong());
			builder.append(user.getAsMention()).append("\n").append(staffLine(locale, stats));
		} else {
			builder.append("**").append(text(locale, "total")).append("**\n").append(ticketLine(locale, TicketStats.of(tickets)));
			appendTypes(builder, locale, tickets);
			appendStaff(builder, locale, tickets);
		}
		builder.append("\n\n-# ").append(text(locale, "note"));

		editEmbed(event, bot.getEmbedUtil().getEmbed()
			.setTitle(text(locale, "title"))
			.setDescription(MessageUtil.limitString(builder.toString(), MessageEmbed.DESCRIPTION_MAX_LENGTH))
			.build());
	}

	private void appendTypes(StringBuilder builder, DiscordLocale locale, List<TicketTimes> tickets) {
		Map<Integer, List<TicketTimes>> byType = tickets.stream().collect(Collectors.groupingBy(TicketTimes::tagId));
		if (byType.size() < 2) return; // Same as the total
		byType.entrySet().stream()
			.sorted(Comparator.comparingInt((Map.Entry<Integer, List<TicketTimes>> entry) -> entry.getValue().size()).reversed())
			.limit(MAX_TYPES)
			.forEach(entry -> builder.append("\n\n**").append(typeName(locale, entry.getKey())).append("**\n")
				.append(ticketLine(locale, TicketStats.of(entry.getValue()))));
	}

	private void appendStaff(StringBuilder builder, DiscordLocale locale, List<TicketTimes> tickets) {
		Map<Long, TicketStats> staff = TicketStats.byStaff(tickets);
		if (staff.isEmpty()) return;
		builder.append("\n\n**").append(text(locale, "staff")).append("**");
		staff.entrySet().stream().limit(MAX_STAFF)
			.forEach(s -> builder.append("\n<@").append(s.getKey()).append("> - ").append(staffLine(locale, s.getValue())));
	}

	private String typeName(DiscordLocale locale, int tagId) {
		if (tagId == 0) return text(locale, "roles");
		String name = bot.getDBUtil().ticketTags.getTagText(tagId);
		return name == null || name.isBlank() ? "#" + tagId : name;
	}

	private String ticketLine(DiscordLocale locale, TicketStats stats) {
		return text(locale, "ticket_line").formatted(stats.opened(),
			stats.formatReplyTime(lu, locale), stats.replied(), stats.formatCloseTime(lu, locale), stats.closed(), stats.formatRating());
	}

	private String staffLine(DiscordLocale locale, TicketStats stats) {
		return text(locale, "staff_line").formatted(stats.replied(), stats.formatReplyTime(lu, locale), stats.formatRating());
	}

	private String text(DiscordLocale locale, String key) {
		return lu.getLocalized(locale, path+"."+key);
	}

}
