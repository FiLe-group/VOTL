package dev.fileeditor.votl.utils;

import java.sql.SQLException;
import java.time.Instant;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import dev.fileeditor.votl.App;
import dev.fileeditor.votl.objects.AccessPermission;
import dev.fileeditor.votl.objects.constants.Constants;
import dev.fileeditor.votl.utils.database.DBUtil;
import dev.fileeditor.votl.utils.database.managers.TicketManager;
import dev.fileeditor.votl.utils.message.MessageUtil;
import dev.fileeditor.votl.utils.database.managers.TicketSettingsManager;
import dev.fileeditor.votl.utils.database.managers.TicketTagManager;
import dev.fileeditor.votl.utils.transcripts.DiscordHtmlTranscripts;

import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.exceptions.ErrorHandler;
import net.dv8tion.jda.api.interactions.DiscordLocale;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.requests.ErrorResponse;
import net.dv8tion.jda.api.requests.Route;
import net.dv8tion.jda.api.utils.TimeFormat;
import net.dv8tion.jda.api.utils.data.DataObject;
import net.dv8tion.jda.internal.requests.RestActionImpl;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class TicketUtil {
	private final App bot;
	private final DBUtil db;

	public TicketUtil(App bot) {
		this.bot = bot;
		this.db = bot.getDBUtil();
	}

	public void closeTicket(long channelId, @Nullable User userClosed, @Nullable String reasonClosed, @NotNull Consumer<? super Throwable> failureHandler) {
		GuildMessageChannel channel = bot.JDA.getChannelById(GuildMessageChannel.class, channelId);
		if (channel == null) return; // already gone :(

		TicketSettingsManager.TicketSettings settings = bot.getDBUtil().getTicketSettings(channel.getGuild());
		TicketSettingsManager.TranscriptsMode transcriptsMode = settings.getTranscriptsMode();
		// Send the ticket author a link instead of the file. Enabled per server, and requires Zipline config
		final boolean useZipline = settings.ziplineEnabled() && bot.getZiplineUtil().isEnabled();
		if (db.tickets.isRoleTicket(channelId)) {
			// Role request ticket
			if (transcriptsMode.equals(TicketSettingsManager.TranscriptsMode.ALL)) {
				// With transcript
				// Role tickets have no author DM, so nothing to link
				createTranscript(channel, false,
					transcript -> closeTicketRole(channel, userClosed, reasonClosed, failureHandler, transcript),
					failureHandler
				);
			} else {
				// Without transcript
				closeTicketRole(channel, userClosed, reasonClosed, failureHandler, null);
			}
		} else {
			// Standard ticket
			if (transcriptsMode.equals(TicketSettingsManager.TranscriptsMode.NONE)) {
				// Without transcript
				closeTicketStandard(channel, userClosed, reasonClosed, failureHandler, null);
			} else {
				// With transcript
				createTranscript(channel, useZipline,
					transcript -> closeTicketStandard(channel, userClosed, reasonClosed, failureHandler, transcript),
					failureHandler
				);
			}
		}
	}

	/**
	 * Generated transcript.
	 * @param url Zipline link sent to the author, null if not uploaded - then the author receives the file
	 * @param expiresAt when the link stops working, null if unknown
	 */
	public record TicketTranscript(DiscordHtmlTranscripts.Transcript transcript, @Nullable String url, @Nullable Instant expiresAt) {}

	/**
	 * Generates the transcript.
	 * @param useZipline upload the transcript to Zipline, so the author receives a link instead of the file
	 * @param action receives the transcript, or null if there was nothing to transcribe
	 */
	private void createTranscript(GuildMessageChannel channel, boolean useZipline, Consumer<TicketTranscript> action, Consumer<? super Throwable> failureHandler) {
		final ZiplineUtil zipline = bot.getZiplineUtil();
		DiscordHtmlTranscripts.getInstance().queueCreateTranscript(channel, useZipline, transcript -> {
			if (transcript == null) {
				action.accept(null);
				return;
			}
			if (!useZipline) {
				action.accept(new TicketTranscript(transcript, null, null));
				return;
			}
			zipline.uploadTranscript(transcript.data())
				.thenAccept(url -> action.accept(new TicketTranscript(transcript, url, url == null ? null : zipline.getTranscriptExpiresAt())))
				.exceptionally(ex -> {
					failureHandler.accept(ex);
					return null;
				});
		}, failureHandler);
	}

	private void closeTicketRole(@NotNull GuildMessageChannel channel, @Nullable User userClosed, String reasonClosed, @NotNull Consumer<? super Throwable> failureHandler, @Nullable TicketTranscript transcript) {
		final Instant now = Instant.now();
		final Guild guild = channel.getGuild();
		final String finalReason = reasonClosed==null ? "-" : (
			reasonClosed.equals("activity") || reasonClosed.equals("time")
				? bot.getLocaleUtil().getLocalized(bot.getLocaleUtil().getGuildLocale(guild), "logger.ticket.autoclosed")
				: reasonClosed
		);

		try {
			channel.delete().reason(finalReason).queueAfter(4, TimeUnit.SECONDS, _ ->
				{
					try	{
						db.tickets.closeTicket(now, channel.getIdLong(), finalReason);
					} catch (SQLException ignored) {}
					// Card in the triage channel shows it closed
					refreshRoleTicket(channel.getIdLong());

					long authorId = db.tickets.getUserId(channel.getIdLong());

					bot.getGuildLogger().ticket.onClose(guild, channel, userClosed, authorId, finalReason, transcript);
				},
				failureHandler
			);
		} catch (Throwable t) {
			failureHandler.accept(t);
		}
	}

	private void closeTicketStandard(@NotNull GuildMessageChannel channel, @Nullable User userClosed, String reasonClosed, @NotNull Consumer<? super Throwable> failureHandler, @Nullable TicketTranscript transcript) {
		final Instant now = Instant.now();
		final Guild guild = channel.getGuild();
		final String finalReason = reasonClosed==null ? "-" : (
			reasonClosed.equals("activity") || reasonClosed.equals("time")
				? bot.getLocaleUtil().getLocalized(App.getInstance().getLocaleUtil().getGuildLocale(guild), "logger.ticket.autoclosed")
				: reasonClosed
		);

		try {
			channel.delete().reason(finalReason).queueAfter(4, TimeUnit.SECONDS, _ ->
				{
					try {
						db.tickets.closeTicket(now, channel.getIdLong(), finalReason);
					} catch (SQLException ignored) {}

					long authorId = db.tickets.getUserId(channel.getIdLong());

					bot.JDA.retrieveUserById(authorId).queue(user -> user.openPrivateChannel().queue(pm -> {
						MessageEmbed embed = bot.getLogEmbedUtil().ticketClosedPmEmbed(guild.getLocale(), channel, now, userClosed, finalReason, transcript);
						var action = pm.sendMessageEmbeds(embed);
						if (transcript != null && transcript.url() == null) {
							action = action.setFiles(transcript.transcript().toFileUpload());
						}
						if (shouldAskRating(guild, channel.getIdLong())) {
							action = action.setContent(bot.getLocaleUtil().getLocalized(bot.getLocaleUtil().getGuildLocale(guild), "ticket.rating.ask"))
								.setComponents(buildRatingRow(channel.getIdLong()));
						}
						action.queue(null, new ErrorHandler().ignore(ErrorResponse.CANNOT_SEND_TO_USER));
					}));

					bot.getGuildLogger().ticket.onClose(guild, channel, userClosed, authorId, finalReason, transcript);
				},
				failureHandler
			);
		} catch (Throwable t) {
			failureHandler.accept(t);
		}
	}

	// ---------- Ratings, first reply ----------

	public static final int MAX_RATING = 5;

	// Times support is pinged again about one unanswered ticket
	private static final int MAX_REPLY_REMINDERS = 3;

	private boolean shouldAskRating(Guild guild, long channelId) {
		if (!db.getTicketSettings(guild).ratingsEnabled()) return false;
		TicketManager.RatedTicket ticket = db.tickets.getRatedTicket(channelId);
		return ticket != null && ticket.canRate();
	}

	private ActionRow buildRatingRow(long channelId) {
		return ActionRow.of(IntStream.rangeClosed(1, MAX_RATING)
			.mapToObj(n -> Button.secondary("ticket:rate:%d:%d".formatted(channelId, n), String.valueOf(n)).withEmoji(Emoji.fromUnicode("⭐")))
			.toList());
	}

	/**
	 * Saves the author's rating. Pressing again, or on another copy of the message, keeps the first one.
	 * @return the saved rating, {@code null} if this is not the user's ticket
	 */
	@Nullable
	public Integer rateTicket(long channelId, @NotNull User user, int rating) throws SQLException {
		TicketManager.RatedTicket ticket = db.tickets.getRatedTicket(channelId);
		if (ticket == null || ticket.userId() != user.getIdLong() || rating < 1 || rating > MAX_RATING) return null;
		if (ticket.rating() != null) return ticket.rating();
		if (!ticket.canRate()) return null;

		db.tickets.setRating(channelId, user.getIdLong(), rating);
		Guild guild = bot.JDA.getGuildById(ticket.guildId());
		if (guild != null) {
			bot.getGuildLogger().ticket.onRated(guild, user, ticket, db.ticketTags.getTagText(ticket.tagId()), rating);
		}
		return rating;
	}

	/** Notes when staff first replied. Anyone else added to the ticket does not count. */
	public void onTicketMessage(@NotNull Member member, long channelId) {
		Long authorId = db.tickets.getUnansweredAuthor(channelId);
		if (authorId == null || authorId == member.getIdLong()) return;
		if (isTicketStaff(member, channelId)) db.tickets.setStaffReplied(channelId, member.getIdLong());
	}

	private boolean isTicketStaff(Member member, long channelId) {
		Integer tagId = db.tickets.getTag(channelId);
		if (tagId == null) return false;
		List<Long> supportRoleIds = tagId == 0 ? db.getTicketSettings(member.getGuild()).getRoleSupportIds() : getSupportRoleIds(tagId);
		return member.getRoles().stream().anyMatch(role -> supportRoleIds.contains(role.getIdLong()))
			|| bot.getCheckUtil().resolve(member).has(AccessPermission.TICKET_SUPPORT);
	}

	private List<Long> getSupportRoleIds(int tagId) {
		return Stream.of(db.ticketTags.getSupportRolesString(tagId).split(";"))
			.filter(v -> !v.isBlank())
			.map(Long::parseLong)
			.toList();
	}

	/** Pings support again about tickets nobody replied to - only the claimer, if there is one. Role requests have their own reminders. */
	public void checkUnansweredTickets() {
		long now = Instant.now().getEpochSecond();
		var lu = bot.getLocaleUtil();
		for (TicketManager.UnansweredTicket t : db.tickets.getUnansweredTickets(MAX_REPLY_REMINDERS)) {
			Guild guild = bot.JDA.getGuildById(t.guildId());
			if (guild == null) continue;
			int minutes = db.getTicketSettings(guild).getReplyReminderMinutes();
			if (minutes <= 0 || now - t.waitingSince() < minutes * 60L) continue;
			GuildMessageChannel channel = bot.JDA.getChannelById(GuildMessageChannel.class, t.channelId());
			if (channel == null || !channel.canTalk()) continue;

			String mentions = t.claimedBy() != null
				? "<@%d>".formatted(t.claimedBy())
				: getSupportRoleIds(t.tagId()).stream().map("<@&%d>"::formatted).collect(Collectors.joining(" "));
			if (mentions.isEmpty()) continue; // Nobody to remind

			db.tickets.addReplyReminder(t.channelId());
			channel.sendMessage(mentions + " " + lu.getLocalized(lu.getGuildLocale(guild), "ticket.reply_reminder")
					.formatted(TimeFormat.RELATIVE.atTimestamp(t.createdAt() * 1000)))
				.setAllowedMentions(EnumSet.of(Message.MentionType.ROLE, Message.MentionType.USER))
				.queue(null, new ErrorHandler().ignore(ErrorResponse.UNKNOWN_CHANNEL));
		}
	}

	/**
	 * Checks if a ticket, whose channel is missing from cache, can be treated as deleted.
	 * Archived threads are not cached by JDA, so thread tickets and tickets
	 * from unavailable guilds are never assumed to be deleted.
	 */
	public boolean isChannelDeleted(long channelId) {
		Long guildId = db.tickets.getGuildId(channelId);
		if (guildId == null || bot.JDA.getGuildById(guildId) == null) return false;
		return !isThreadTicket(channelId);
	}

	/**
	 * Handles an open ticket, whose channel is missing from cache.
	 * Deleted channel - ticket is closed in DB. Archived thread - it is unarchived,
	 * which puts it back into cache, so it is processed normally on the next run.
	 */
	public void handleMissingChannel(long channelId) {
		Long guildId = db.tickets.getGuildId(channelId);
		if (guildId == null || bot.JDA.getGuildById(guildId) == null) return; // Guild not loaded
		if (!isThreadTicket(channelId)) {
			db.tickets.forceCloseTicket(channelId);
			return;
		}
		unarchiveThread(channelId, () -> {}, () -> {
			db.tickets.forceCloseTicket(channelId);
			refreshRoleTicket(channelId);
		});
	}

	/**
	 * Closes a ticket, whose thread is archived and missing from cache.
	 * Thread is unarchived first, then closed normally once JDA caches it again.
	 * @param onDeleted Thread no longer exists
	 */
	public void closeArchivedTicket(long channelId, @Nullable User userClosed, @Nullable String reasonClosed, @NotNull Consumer<? super Throwable> failureHandler, @NotNull Runnable onDeleted) {
		unarchiveThread(channelId, () -> closeWhenCached(channelId, userClosed, reasonClosed, failureHandler, 5), onDeleted);
	}

	private void closeWhenCached(long channelId, @Nullable User userClosed, @Nullable String reasonClosed, @NotNull Consumer<? super Throwable> failureHandler, int attemptsLeft) {
		if (bot.JDA.getChannelById(GuildMessageChannel.class, channelId) != null) {
			closeTicket(channelId, userClosed, reasonClosed, failureHandler);
		} else if (attemptsLeft > 0) {
			// Thread is cached when gateway update arrives, which may come after the request's response
			CompletableFuture.delayedExecutor(2, TimeUnit.SECONDS)
				.execute(() -> closeWhenCached(channelId, userClosed, reasonClosed, failureHandler, attemptsLeft-1));
		} else {
			failureHandler.accept(new IllegalStateException("Ticket thread %s is not cached after unarchiving".formatted(channelId)));
		}
	}

	/**
	 * Unarchives ticket's thread, that is missing from cache - JDA does not cache archived threads,
	 * so it is done with a raw request. Deleted thread responds with Unknown Channel.
	 * @param onExists Thread exists - unarchived, or failed for another reason
	 * @param onDeleted Thread no longer exists
	 */
	public void unarchiveThread(long channelId, @NotNull Runnable onExists, @NotNull Runnable onDeleted) {
		Route.CompiledRoute route = Route.Channels.MODIFY_CHANNEL.compile(String.valueOf(channelId));
		new RestActionImpl<Void>(bot.JDA, route, DataObject.empty().put("archived", false))
			.queue(_ -> onExists.run(), failure -> {
				if (ErrorResponse.UNKNOWN_CHANNEL.test(failure)) {
					onDeleted.run();
				} else {
					App.getLogger().warn("Failed to unarchive ticket thread {}", channelId, failure);
					onExists.run();
				}
			});
	}

	private boolean isThreadTicket(long channelId) {
		Integer tagId = db.tickets.getTag(channelId);
		if (tagId == null || tagId == 0) return true; // Role request tickets are threads
		TicketTagManager.Tag tag = db.ticketTags.getTagInfo(tagId);
		return tag == null || tag.getTagType() == 1; // Unknown tag - can't tell, assume thread
	}

	/**
	 * Sends a ping message for a role-request ticket and auto-deletes it if configured to.
	 * Pass {@code null} requesterId or an empty {@code supportRoleIds} to ping only the other side -
	 * used to send the requester-only ping on ticket creation and the reviewers-only ping once they've replied,
	 * when the guild's "delay role ping" setting is enabled.
	 */
	public void sendRoleTicketPing(@NotNull GuildMessageChannel channel, @Nullable Long requesterId, @NotNull List<Long> supportRoleIds) {
		StringBuilder mentions = new StringBuilder();
		if (requesterId != null) mentions.append("<@").append(requesterId).append(">");
		if (!supportRoleIds.isEmpty()) {
			mentions.append("||");
			supportRoleIds.forEach(roleId -> mentions.append(" <@&").append(roleId).append(">"));
			mentions.append("||");
		}
		if (mentions.isEmpty()) return;

		channel.sendMessage(mentions.toString()).queue(msg -> {
			if (db.getTicketSettings(channel.getGuild()).deletePingsEnabled())
				msg.delete().queueAfter(5, TimeUnit.SECONDS, null, new ErrorHandler().ignore(ErrorResponse.UNKNOWN_CHANNEL));
		});
	}

	public void createTicket(@NotNull ButtonInteractionEvent event, @NotNull GuildMessageChannel channel, @NotNull String mentions, @Nullable String message) {
		channel.sendMessage(mentions).queue(msg -> {
			if (db.getTicketSettings(channel.getGuild()).deletePingsEnabled())
				msg.delete().queueAfter(5, TimeUnit.SECONDS, null, new ErrorHandler().ignore(ErrorResponse.UNKNOWN_CHANNEL));
		});
		Guild guild = event.getGuild();
		assert guild != null;

		MessageEmbed embed = new EmbedBuilder().setColor(db.getGuildSettings(guild).getColor())
			.setDescription(message)
			.build();
		Button close = Button.danger("ticket:close", bot.getLocaleUtil().getGuildText(event, "ticket.close")).withEmoji(Emoji.fromUnicode("🔒")).asDisabled();
		Button claim = Button.primary("ticket:claim", bot.getLocaleUtil().getGuildText(event, "ticket.claim"));
		channel.sendMessageEmbeds(embed)
			.setAllowedMentions(Collections.emptyList())
			.setComponents(
				ActionRow.of(close, claim)
			)
			.queue(msg -> msg
				.editMessageComponents(ActionRow.of(close.asEnabled(), claim))
				.queueAfter(15, TimeUnit.SECONDS, null, new ErrorHandler().ignore(ErrorResponse.UNKNOWN_CHANNEL))
			);

		// Send reply
		event.getHook().sendMessageEmbeds(new EmbedBuilder().setColor(Constants.COLOR_SUCCESS)
			.setDescription(bot.getLocaleUtil().getGuildText(event, "bot.ticketing.listener.created", channel.getAsMention()))
			.build()
		).setEphemeral(true).queue();
		// Log
		bot.getGuildLogger().ticket.onCreate(guild, channel, event.getUser());
	}

	// ---------- Role request review: triage card, claims, reminders ----------

	// Reminders sent for one request before reviewers are left alone
	private static final int MAX_REMINDERS = 3;

	// A request the claimer is waiting on the requester for is given back after this long
	private static final long REQUESTER_WAIT_LIMIT_SECONDS = TimeUnit.HOURS.toSeconds(24);

	/** Channel where role requests are announced, {@code null} when not set up or not usable. */
	@Nullable
	public TextChannel getTriageChannel(@NotNull Guild guild) {
		Long channelId = db.getTicketSettings(guild).getTriageChannelId();
		if (channelId == null) return null;
		TextChannel channel = guild.getTextChannelById(channelId);
		return channel != null && channel.canTalk() ? channel : null;
	}

	/**
	 * Tells the reviewers about a role request: with a card in the triage channel when there is one,
	 * otherwise by pinging them in the ticket. Does nothing twice for one ticket.
	 */
	public void notifyRoleReviewers(@NotNull GuildMessageChannel thread) {
		Guild guild = thread.getGuild();
		TextChannel triage = getTriageChannel(guild);
		if (triage == null) {
			sendRoleTicketPing(thread, null, db.getTicketSettings(guild).getRoleSupportIds());
			return;
		}
		TicketManager.RoleTicket ticket = db.tickets.getRoleTicket(thread.getIdLong());
		if (ticket == null || ticket.cardMessageId() != null || ticket.closed()) return;

		List<Long> supportRoleIds = db.getTicketSettings(guild).getRoleSupportIds();
		var action = triage.sendMessageEmbeds(buildCardEmbed(guild, ticket))
			.setComponents(buildCardRows(guild, ticket))
			.setAllowedMentions(EnumSet.of(Message.MentionType.ROLE));
		if (!supportRoleIds.isEmpty()) {
			action = action.setContent(supportRoleIds.stream().map("<@&%s>"::formatted).collect(Collectors.joining(" ")));
		}
		action.queue(
			msg -> db.tickets.setRoleCard(ticket.channelId(), triage.getIdLong(), msg.getIdLong()),
			failure -> {
				// The reviewers must still hear about it
				App.getLogger().warn("Failed to post role request card in guild {}", guild.getId(), failure);
				sendRoleTicketPing(thread, null, supportRoleIds);
			}
		);
	}

	// Rendering

	@NotNull
	private String roleMentions(List<String> roleIds, DiscordLocale locale) {
		return roleIds.stream()
			.filter(v -> !v.isBlank())
			.map(v -> {
				if (v.equals(TicketManager.OTHER_ROLE)) return "+" + bot.getLocaleUtil().getLocalized(locale, "bot.ticketing.embeds.other");
				return v.charAt(0) == 't' ? "<@&%s>*".formatted(v.substring(1)) : "<@&%s>".formatted(v);
			})
			.collect(Collectors.joining(" "));
	}

	@NotNull
	private MessageEmbed buildCardEmbed(@NotNull Guild guild, @NotNull TicketManager.RoleTicket t) {
		var lu = bot.getLocaleUtil();
		DiscordLocale locale = lu.getGuildLocale(guild);

		StringBuilder status = new StringBuilder();
		Integer color; // null leaves the embed without a color stripe
		if (t.isApproved()) {
			status.append(lu.getLocalized(locale, "ticket.triage.approved").formatted("<@%s>".formatted(t.modId())));
			color = Constants.COLOR_SUCCESS;
		} else if (t.claimedBy() != null) {
			status.append(lu.getLocalized(locale, t.waitingOnRequester() ? "ticket.triage.waiting_requester" : "ticket.triage.taken")
					.formatted("<@%s>".formatted(t.claimedBy())))
				.append(" <t:%d:R>".formatted(t.claimTime()));
			color = db.getGuildSettings(guild).getColor();
		} else if (t.reminders() > 0) {
			status.append(lu.getLocalized(locale, "ticket.triage.overdue"));
			color = Constants.COLOR_FAILURE;
		} else {
			status.append(lu.getLocalized(locale, "ticket.triage.waiting"));
			color = Constants.COLOR_WARNING;
		}
		if (t.closed()) {
			status.append("\n").append(lu.getLocalized(locale, "ticket.triage.closed"));
			color = null;
		}

		// The thread is deleted once closed, its mention would show as unknown - use the name it was given instead
		String ticketChannel = t.closed()
			? "`#%s-%d`".formatted(lu.getLocalized(locale, "ticket.role"), t.ticketId())
			: "<#%s>".formatted(t.channelId());

		return new EmbedBuilder()
			.setColor(color == null ? null : new java.awt.Color(color))
			.setTitle(lu.getLocalized(locale, "ticket.triage.title").formatted(t.ticketId()))
			.setDescription("**%s**: <@%s>\n**%s**: %s\n**%s**: %s\n\n%s".formatted(
				lu.getLocalized(locale, "ticket.triage.requester"), t.userId(),
				lu.getLocalized(locale, "ticket.triage.roles"), roleMentions(t.roleIds(), locale),
				lu.getLocalized(locale, "ticket.triage.ticket"), ticketChannel,
				status
			))
			.build();
	}

	/** Take, or release once taken - nothing when the request is approved or closed. */
	@NotNull
	private List<ActionRow> buildCardRows(@NotNull Guild guild, @NotNull TicketManager.RoleTicket t) {
		if (t.closed() || t.isApproved()) return List.of();
		var lu = bot.getLocaleUtil();
		DiscordLocale locale = lu.getGuildLocale(guild);
		Button button = t.claimedBy() == null
			? Button.primary("ticket:take:" + t.channelId(), lu.getLocalized(locale, "ticket.triage.take")).withEmoji(Emoji.fromUnicode("✋"))
			: Button.secondary("ticket:release:" + t.channelId(), lu.getLocalized(locale, "ticket.triage.release"));
		return List.of(ActionRow.of(button));
	}

	/** Buttons under the request in the ticket: approve, close, and the claim state. */
	@NotNull
	public ActionRow buildRoleControls(@NotNull Guild guild, @NotNull TicketManager.RoleTicket t, boolean closeEnabled) {
		var lu = bot.getLocaleUtil();
		DiscordLocale locale = lu.getGuildLocale(guild);
		Button approve = Button.success("ticket:role_approve", lu.getLocalized(locale, "ticket.role_approve")).withDisabled(t.isApproved());
		Button close = Button.danger("ticket:close", lu.getLocalized(locale, "ticket.close")).withEmoji(Emoji.fromUnicode("🔒")).withDisabled(!closeEnabled);
		if (t.isApproved()) return ActionRow.of(approve, close);
		if (t.claimedBy() == null) {
			return ActionRow.of(approve, close, Button.primary("ticket:claim", lu.getLocalized(locale, "ticket.claim")));
		}
		Member claimer = guild.getMemberById(t.claimedBy());
		String name = claimer == null ? String.valueOf(t.claimedBy()) : claimer.getEffectiveName();
		return ActionRow.of(
			approve, close,
			Button.primary("ticket:claimed", MessageUtil.limitString(lu.getLocalized(locale, "ticket.claimed").formatted(name), 80)).asDisabled(),
			Button.secondary("ticket:unclaim", lu.getLocalized(locale, "ticket.unclaim"))
		);
	}

	/** Brings the triage card and the buttons in the ticket in line with the stored state. */
	public void refreshRoleTicket(long channelId) {
		TicketManager.RoleTicket t = db.tickets.getRoleTicket(channelId);
		if (t == null) return;
		Guild guild = bot.JDA.getGuildById(t.guildId());
		if (guild == null) return;
		ErrorHandler ignore = new ErrorHandler().ignore(ErrorResponse.UNKNOWN_MESSAGE, ErrorResponse.UNKNOWN_CHANNEL, ErrorResponse.MISSING_ACCESS);

		if (t.cardChannelId() != null && t.cardMessageId() != null) {
			TextChannel card = guild.getTextChannelById(t.cardChannelId());
			if (card != null) {
				var edit = card.editMessageEmbedsById(t.cardMessageId(), buildCardEmbed(guild, t))
					.setComponents(buildCardRows(guild, t));
				// Reviewers' ping is dropped from a closed request
				if (t.closed()) edit = edit.setContent("");
				edit.queue(null, ignore);
			}
		}
		if (t.controlMessageId() != null && !t.closed()) {
			GuildMessageChannel thread = bot.JDA.getChannelById(GuildMessageChannel.class, channelId);
			if (thread != null) {
				thread.editMessageComponentsById(t.controlMessageId(), buildRoleControls(guild, t, true)).queue(null, ignore);
			}
		}
	}

	// Claims

	/** Puts the reviewer into the private ticket - they were not pulled in by a ping. */
	private void addToThread(Guild guild, long threadId, User user) {
		ThreadChannel thread = guild.getThreadChannelById(threadId);
		if (thread != null) {
			thread.addThreadMember(user).queue(null, _ -> {});
			return;
		}
		// Archived - JDA does not cache those
		unarchiveThread(threadId, () -> CompletableFuture.delayedExecutor(3, TimeUnit.SECONDS).execute(() -> {
			ThreadChannel unarchived = guild.getThreadChannelById(threadId);
			if (unarchived != null) unarchived.addThreadMember(user).queue(null, _ -> {});
		}), () -> {});
	}

	private void sendThreadNotice(Guild guild, long threadId, String text) {
		GuildMessageChannel thread = bot.JDA.getChannelById(GuildMessageChannel.class, threadId);
		if (thread == null) return;
		thread.sendMessageEmbeds(new EmbedBuilder().setColor(db.getGuildSettings(guild).getColor()).setDescription(text).build())
			.setAllowedMentions(Collections.emptyList())
			.queue(null, new ErrorHandler().ignore(ErrorResponse.UNKNOWN_CHANNEL));
	}

	/** Reply under the triage card that pings the reviewers. */
	private void pingFromCard(Guild guild, TicketManager.RoleTicket t, String text) {
		if (t.cardChannelId() == null || t.cardMessageId() == null) return;
		TextChannel card = guild.getTextChannelById(t.cardChannelId());
		if (card == null || !card.canTalk()) return;
		String roles = db.getTicketSettings(guild).getRoleSupportIds().stream().map("<@&%s>"::formatted).collect(Collectors.joining(" "));
		card.sendMessage((roles.isEmpty() ? "" : roles + " ") + text)
			.setMessageReference(t.cardMessageId())
			.failOnInvalidReply(false)
			.setAllowedMentions(EnumSet.of(Message.MentionType.ROLE))
			.queue(null, new ErrorHandler().ignore(ErrorResponse.UNKNOWN_MESSAGE, ErrorResponse.MISSING_ACCESS, ErrorResponse.MISSING_PERMISSIONS));
	}

	/** The reviewer holds the claim now - let them into the ticket and update what everybody sees. */
	public void onRoleClaimed(@NotNull Guild guild, long threadId, @NotNull User claimer) {
		var lu = bot.getLocaleUtil();
		addToThread(guild, threadId, claimer);
		sendThreadNotice(guild, threadId, lu.getLocalized(lu.getGuildLocale(guild), "ticket.triage.taken_notice").formatted(claimer.getAsMention()));
		refreshRoleTicket(threadId);
	}

	/** The claim was given up, by the reviewer, an admin or after idling. Reviewers are pinged to take over. */
	public void onRoleReleased(@NotNull Guild guild, long threadId, @NotNull String noticeKey, @NotNull String pingKey, @NotNull String who) {
		var lu = bot.getLocaleUtil();
		DiscordLocale locale = lu.getGuildLocale(guild);
		sendThreadNotice(guild, threadId, lu.getLocalized(locale, noticeKey).formatted(who));
		refreshRoleTicket(threadId);
		TicketManager.RoleTicket t = db.tickets.getRoleTicket(threadId);
		if (t != null) pingFromCard(guild, t, lu.getLocalized(locale, pingKey).formatted("<#%s>".formatted(threadId)));
	}

	// Approved request with nothing left to discuss is closed after this long
	private static final long APPROVED_CLOSE_DELAY_SECONDS = 60;

	/**
	 * Approval changes the card and the buttons for everyone.
	 * Unless the requester also asked for a role not on the list, the ticket is closed shortly after.
	 */
	public void onRoleApproved(long threadId) {
		refreshRoleTicket(threadId);

		TicketManager.RoleTicket t = db.tickets.getRoleTicket(threadId);
		// Approving without a word is an answer too
		if (t != null && t.modId() != null) db.tickets.setStaffReplied(threadId, t.modId());
		if (t == null || t.closed() || t.roleIds().contains(TicketManager.OTHER_ROLE)) return;
		Guild guild = bot.JDA.getGuildById(t.guildId());
		if (guild == null) return;

		var lu = bot.getLocaleUtil();
		DiscordLocale locale = lu.getGuildLocale(guild);
		long closeAt = Instant.now().getEpochSecond() + APPROVED_CLOSE_DELAY_SECONDS;
		sendThreadNotice(guild, threadId, lu.getLocalized(locale, "ticket.triage.approved_closing").formatted("<t:%d:R>".formatted(closeAt)));

		CompletableFuture.delayedExecutor(APPROVED_CLOSE_DELAY_SECONDS, TimeUnit.SECONDS).execute(() -> {
			// Closed by hand in the meantime
			if (db.tickets.isClosed(threadId)) return;
			closeTicket(threadId, null, lu.getLocalized(locale, "ticket.triage.approved_closed"),
				failure -> App.getLogger().warn("Failed to auto-close approved role request {}", threadId, failure));
		});
	}

	/**
	 * Follows whose turn it is on a held request. Once the claimer writes, the request waits for the requester and the
	 * short timeout does not apply; when the requester answers, the claimer is on the clock again.
	 */
	public void onRoleTicketMessage(long channelId, long authorId) {
		TicketManager.RoleTicket t = db.tickets.getRoleTicket(channelId);
		if (t == null || t.closed() || t.isApproved() || t.claimedBy() == null) return;

		if (authorId == t.claimedBy()) {
			db.tickets.setRoleTurn(channelId, true);
			// The card only changes when the turn does
			if (!t.waitingOnRequester()) refreshRoleTicket(channelId);
		} else if (authorId == t.userId() && t.waitingOnRequester()) {
			db.tickets.setRoleTurn(channelId, false);
			refreshRoleTicket(channelId);
		}
	}

	// Reminders

	/**
	 * Requests nobody took get a reminder, and requests whose reviewer went quiet are given back.
	 * Both are decided by the guild's timeout, see {@link TicketSettingsManager.TicketSettings#getClaimTimeoutMinutes()}.
	 */
	public void checkRoleTickets() {
		long now = Instant.now().getEpochSecond();
		var lu = bot.getLocaleUtil();
		for (TicketManager.RoleTicket t : db.tickets.getOpenRoleTicketsWithCard()) {
			Guild guild = bot.JDA.getGuildById(t.guildId());
			if (guild == null) continue;
			int timeout = db.getTicketSettings(guild).getClaimTimeoutMinutes();
			if (timeout <= 0) continue;
			// A claimer waiting for the requester gets a day, one that is expected to answer only the guild's timeout
			long limit = t.claimedBy() != null && t.waitingOnRequester() ? REQUESTER_WAIT_LIMIT_SECONDS : timeout * 60L;
			if (now - t.claimTime() < limit) continue;

			if (t.claimedBy() != null) {
				db.tickets.releaseRole(t.channelId());
				onRoleReleased(guild, t.channelId(),
					t.waitingOnRequester() ? "ticket.triage.released_waiting" : "ticket.triage.released_idle",
					"ticket.triage.available", "<@%s>".formatted(t.claimedBy()));
			} else if (t.reminders() < MAX_REMINDERS) {
				db.tickets.addRoleReminder(t.channelId());
				refreshRoleTicket(t.channelId());
				TicketManager.RoleTicket updated = db.tickets.getRoleTicket(t.channelId());
				if (updated != null) {
					pingFromCard(guild, updated, lu.getLocalized(lu.getGuildLocale(guild), "ticket.triage.reminder").formatted("<#%s>".formatted(t.channelId())));
				}
			}
		}
	}
}
