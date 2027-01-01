package dev.fileeditor.votl.utils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import dev.fileeditor.votl.App;
import dev.fileeditor.votl.objects.AccessPermission;
import dev.fileeditor.votl.objects.constants.Constants;
import dev.fileeditor.votl.objects.constants.Limits;
import dev.fileeditor.votl.utils.message.MessageUtil;
import dev.fileeditor.votl.objects.CaseType;
import dev.fileeditor.votl.objects.PunishAction;
import dev.fileeditor.votl.utils.database.managers.CaseManager.CaseData;
import dev.fileeditor.votl.utils.database.managers.GuildSettingsManager;
import dev.fileeditor.votl.utils.file.lang.LocaleUtil;
import dev.fileeditor.votl.utils.message.TimeUtil;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.label.Label;
import net.dv8tion.jda.api.components.selections.SelectOption;
import net.dv8tion.jda.api.components.selections.StringSelectMenu;
import net.dv8tion.jda.api.components.textinput.TextInput;
import net.dv8tion.jda.api.components.textinput.TextInputStyle;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.exceptions.InsufficientPermissionException;
import net.dv8tion.jda.api.interactions.modals.ModalMapping;
import net.dv8tion.jda.api.modals.Modal;
import net.dv8tion.jda.api.utils.FileUpload;
import net.dv8tion.jda.api.utils.TimeFormat;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.MessageEmbed.Field;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;
import net.dv8tion.jda.api.exceptions.ErrorHandler;
import net.dv8tion.jda.api.interactions.DiscordLocale;
import net.dv8tion.jda.api.requests.ErrorResponse;
import net.dv8tion.jda.internal.utils.tuple.Pair;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Shared strike flow, used by the {@code /strike} command and by striking a message from its context menu.
 */
public class StrikeUtil {

	private static final String PATH = "bot.moderation.strike";

	private final App bot;
	private final LocaleUtil lu;

	public StrikeUtil(@NotNull App bot) {
		this.bot = bot;
		this.lu = bot.getLocaleUtil();
	}

	/**
	 * @return when the target may be struck again, or null if no strike cooldown applies.
	 */
	@Nullable
	public Instant getCooldownEnd(@NotNull Guild guild, @NotNull Member target) {
		Duration strikeCooldown = bot.getDBUtil().getGuildSettings(guild).getStrikeCooldown();
		if (!strikeCooldown.isPositive()) return null;
		Instant lastUpdate = bot.getDBUtil().strikes.getLastAddition(guild.getIdLong(), target.getIdLong());
		if (lastUpdate == null) return null;
		Instant end = lastUpdate.plus(strikeCooldown);
		return end.isAfter(Instant.now()) ? end : null;
	}

	/**
	 * Sends the strike to the user's DMs, and to the drama channel according to the guild's drama level.
	 */
	public void informTarget(@NotNull Guild guild, @NotNull Member target, @NotNull User mod, @NotNull CaseType type,
							 @NotNull String reason, @NotNull DiscordLocale locale) {
		final GuildSettingsManager.DramaLevel dramaLevel = bot.getDBUtil().getGuildSettings(guild).getDramaLevel();
		target.getUser().openPrivateChannel().queue(pm -> {
			Button button = Button.secondary("strikes:"+guild.getId(), lu.getLocalized(locale, "logger_embed.pm.button_strikes"));
			final String text = bot.getModerationUtil().getDmText(type, guild, reason, null, mod, false);
			if (text == null) return;
			pm.sendMessage(text).setSuppressEmbeds(true)
				.setComponents(ActionRow.of(button))
				.queue(null, new ErrorHandler().handle(ErrorResponse.CANNOT_SEND_TO_USER, _ -> {
					if (dramaLevel.equals(GuildSettingsManager.DramaLevel.ONLY_BAD_DM)) {
						TextChannel dramaChannel = Optional.ofNullable(bot.getDBUtil().getGuildSettings(guild).getDramaChannelId())
							.map(guild.getJDA()::getTextChannelById)
							.orElse(null);
						if (dramaChannel != null) {
							final MessageEmbed dramaEmbed = bot.getModerationUtil().getDramaEmbed(CaseType.KICK, guild, target, reason, null);
							if (dramaEmbed == null) return;
							dramaChannel.sendMessage("||%s||".formatted(target.getAsMention()))
								.addEmbeds(dramaEmbed)
								.queue();
						}
					}
				}));
		});
		if (dramaLevel.equals(GuildSettingsManager.DramaLevel.ALL)) {
			TextChannel dramaChannel = Optional.ofNullable(bot.getDBUtil().getGuildSettings(guild).getDramaChannelId())
				.map(guild.getJDA()::getTextChannelById)
				.orElse(null);
			if (dramaChannel != null) {
				final MessageEmbed dramaEmbed = bot.getModerationUtil().getDramaEmbed(type, guild, target, reason, null);
				if (dramaEmbed != null) {
					dramaChannel.sendMessageEmbeds(dramaEmbed).queue();
				}
			}
		}
	}

	@Nullable
	public Field executeStrike(@NotNull DiscordLocale locale, @NotNull Guild guild, @NotNull Member target, int addAmount, int caseRowId) throws Exception {
		// Add strike(-s) to DB
		try {
			bot.getDBUtil().strikes.addStrikes(guild.getIdLong(), target.getIdLong(),
				Instant.now().plus(bot.getDBUtil().getGuildSettings(guild).getStrikeExpires()),
				addAmount, caseRowId+"-"+addAmount);
		} catch (SQLException ex) {
			throw new Exception("Case was created, but strike information was not added to the database (internal error)!");
		}
		// Get strike new strike amount
		Integer strikes = bot.getDBUtil().strikes.getStrikeCount(guild.getIdLong(), target.getIdLong());
		// failsafe
		if (strikes == null) return null;
		// Get actions for strike amount
		Pair<Integer, String> punishActions = bot.getDBUtil().autopunish.getTopAction(guild.getIdLong(), strikes);
		if (punishActions == null) return null;

		List<PunishAction> actions = PunishAction.decodeActions(punishActions.getLeft());
		if (actions.isEmpty()) return null;
		String data = punishActions.getRight();

		// Check if user can interact and target is not automod exception or higher
		if (!guild.getSelfMember().canInteract(target)) return new Field(
			lu.getLocalized(locale, PATH+".autopunish_error"),
			lu.getLocalized(locale, PATH+".autopunish_higher"),
			false
		);
		boolean kickBanExempt = bot.getCheckUtil().resolve(target).has(AccessPermission.AUTO_KICK_EXEMPT);

		final String reason = strikes>1 ? strikes>=5 ?
			lu.getLocalized(locale, PATH+".autopunish_reason_5").formatted(strikes) :
			lu.getLocalized(locale, PATH+".autopunish_reason_2").formatted(strikes) :
			lu.getLocalized(locale, PATH+".autopunish_reason_1");

		// Execute
		StringBuilder builder = new StringBuilder();
		if (actions.contains(PunishAction.KICK)) {
			if (kickBanExempt) {
				builder.append(":warning: Not kicked, user is exempt from kick.")
					.append("\n");
			} else {
				// Send PM to user
				target.getUser().openPrivateChannel().queue(pm -> {
					final String text = bot.getModerationUtil().getDmText(CaseType.KICK, guild, reason, null, null, false);
					if (text == null) return;
					pm.sendMessage(text).setSuppressEmbeds(true)
						.queue(null, new ErrorHandler().ignore(ErrorResponse.CANNOT_SEND_TO_USER));
				});

				guild.kick(target).reason(reason).queueAfter(3, TimeUnit.SECONDS, _ -> {
					// add case to DB
					try {
						CaseData caseData = bot.getDBUtil().cases.add(
							CaseType.KICK, target.getIdLong(), target.getUser().getName(),
							0, "Autopunish",
							guild.getIdLong(), reason, null
						);
						// log case
						bot.getGuildLogger().mod.onNewCase(guild, target.getUser(), caseData)
							.thenAccept(logUrl -> bot.getDBUtil().cases.setLogUrl(caseData.getRowId(), logUrl));
					} catch (SQLException ignored) {}
				}, failure ->
					App.getLogger().error("Strike punishment execution, Kick member", failure)
				);
				builder.append(lu.getLocalized(locale, PunishAction.KICK.getPath()))
					.append("\n");
			}
		}
		if (actions.contains(PunishAction.BAN)) {
			if (kickBanExempt) {
				builder.append(":warning: Not banned, user is exempt from bans.")
					.append("\n");
			} else {
				try {
					var matched = PunishAction.BAN.getMatchedValue(data);
					if (matched == null) throw new NumberFormatException("Matched value not found");
					Duration duration = Duration.ofSeconds(Long.parseLong(matched));

					// Send PM to user
					target.getUser().openPrivateChannel().queue(pm -> {
						final String text = bot.getModerationUtil().getDmText(CaseType.BAN, guild, reason, duration, null, true);
						if (text == null) return;
						pm.sendMessage(text).setSuppressEmbeds(true)
							.queue(null, new ErrorHandler().ignore(ErrorResponse.CANNOT_SEND_TO_USER));
					});

					guild.ban(target, 0, TimeUnit.SECONDS).reason(reason).queue(_ -> {
						// add case to DB
						try {
							CaseData caseData = bot.getDBUtil().cases.add(
								CaseType.BAN, target.getIdLong(), target.getUser().getName(),
								0, "Autopunish",
								guild.getIdLong(), reason, duration
							);
							// log case
							bot.getGuildLogger().mod.onNewCase(guild, target.getUser(), caseData)
								.thenAccept(logUrl -> bot.getDBUtil().cases.setLogUrl(caseData.getRowId(), logUrl));
						} catch (SQLException ignored) {}
					}, failure ->
						App.getLogger().error("Strike punishment execution, Ban member", failure)
					);
					builder.append(lu.getLocalized(locale, PunishAction.BAN.getPath()))
						.append(" ").append(lu.getLocalized(locale, PATH+".for")).append(" ")
						.append(TimeUtil.durationToLocalizedString(lu, locale, duration))
						.append("\n");
				} catch (NumberFormatException ignored) {}
			}
		}
		if (actions.contains(PunishAction.REMOVE_ROLE)) {
			Long roleId = null;
			try {
				var matched = PunishAction.REMOVE_ROLE.getMatchedValue(data);
				if (matched == null) throw new NumberFormatException("Matched value not found");
				roleId = Long.valueOf(matched);
			} catch (NumberFormatException ignored) {}
			if (roleId != null) {
				Role role = guild.getRoleById(roleId);
				if (role != null && guild.getSelfMember().canInteract(role)) {
					// Apply action, result will be in logs
					guild.removeRoleFromMember(target, role).reason(reason).queueAfter(5, TimeUnit.SECONDS, _ -> {
							// log action
							bot.getGuildLogger().role.onRoleRemoved(guild, bot.JDA.getSelfUser(), target.getUser(), role);
						},
						failure -> App.getLogger().error("Strike punishment execution, Remove role", failure));
					builder.append(lu.getLocalized(locale, PunishAction.REMOVE_ROLE.getPath()))
						.append(" ").append(role.getName())
						.append("\n");
				}
			}
		}
		if (actions.contains(PunishAction.ADD_ROLE)) {
			Long roleId = null;
			try {
				var matched = PunishAction.ADD_ROLE.getMatchedValue(data);
				if (matched == null) throw new NumberFormatException("Matched value not found");
				roleId = Long.valueOf(matched);
			} catch (NumberFormatException ignored) {}
			if (roleId != null) {
				Role role = guild.getRoleById(roleId);
				if (role != null && guild.getSelfMember().canInteract(role)) {
					// Apply action, result will be in logs
					guild.addRoleToMember(target, role).reason(reason).queueAfter(5, TimeUnit.SECONDS, _ -> {
							// log action
							bot.getGuildLogger().role.onRoleAdded(guild, bot.JDA.getSelfUser(), target.getUser(), role);
						},
						failure -> App.getLogger().error("Strike punishment execution, Add role", failure));
					builder.append(lu.getLocalized(locale, PunishAction.ADD_ROLE.getPath()))
						.append(" ").append(role.getName())
						.append("\n");
				}
			}
		}
		if (actions.contains(PunishAction.TEMP_ROLE)) {
			try {
				var matched = PunishAction.TEMP_ROLE.getMatchedValue(data, 1);
				if (matched == null) throw new NumberFormatException("Matched value not found");
				final long roleId = Long.parseLong(matched);
				matched = PunishAction.TEMP_ROLE.getMatchedValue(data, 2);
				if (matched == null) throw new NumberFormatException("Matched value not found");
				final Duration duration = Duration.ofSeconds(Long.parseLong(matched));

				Role role = guild.getRoleById(roleId);
				if (role != null && guild.getSelfMember().canInteract(role)) {
					// Apply action, result will be in logs
					guild.addRoleToMember(target, role).reason(reason).queueAfter(5, TimeUnit.SECONDS, _ -> {
						// Add temp
						try {
							bot.getDBUtil().tempRoles.add(guild.getIdLong(), roleId, target.getIdLong(), false, Instant.now().plus(duration));
							// log action
							bot.getGuildLogger().role.onTempRoleAdded(guild, bot.JDA.getSelfUser(), target.getUser(), roleId, duration, false);
						} catch (SQLException ignored) {}
					}, failure ->
						App.getLogger().error("Strike punishment execution, Add temp role", failure)
					);
					builder.append(lu.getLocalized(locale, PunishAction.TEMP_ROLE.getPath()))
						.append(" ").append(role.getName())
						.append(" (").append(TimeUtil.durationToLocalizedString(lu, locale, duration))
						.append(")\n");
				}
			} catch (NumberFormatException ignored) {}
		}
		if (actions.contains(PunishAction.MUTE)) {
			try {
				var matched = PunishAction.MUTE.getMatchedValue(data);
				if (matched == null) throw new NumberFormatException("Matched value not found");
				final Duration duration = Optional.of(Duration.ofSeconds(Long.parseLong(matched)))
					.filter(d -> d.toDaysPart() <= 28)
					.orElse(Duration.ofDays(28));
				if (!duration.isZero()) {
					// Send PM to user
					target.getUser().openPrivateChannel().queue(pm -> {
						final String text = bot.getModerationUtil().getDmText(CaseType.MUTE, guild, reason, duration, null, false);
						if (text == null) return;
						pm.sendMessage(text).setSuppressEmbeds(true)
							.queue(null, new ErrorHandler().ignore(ErrorResponse.CANNOT_SEND_TO_USER));
					});

					guild.timeoutFor(target, duration).reason(reason).queue(_ -> {
						try {
							// add case to DB
							CaseData caseData = bot.getDBUtil().cases.add(
								CaseType.MUTE, target.getIdLong(), target.getUser().getName(),
								0, "Autopunish",
								guild.getIdLong(), reason, duration
							);
							// log case
							bot.getGuildLogger().mod.onNewCase(guild, target.getUser(), caseData)
								.thenAccept(logUrl -> bot.getDBUtil().cases.setLogUrl(caseData.getRowId(), logUrl));
						} catch (SQLException ignored) {}
					}, failure ->
						App.getLogger().error("Strike punishment execution, Mute member", failure)
					);
					builder.append(lu.getLocalized(locale, PunishAction.MUTE.getPath()))
						.append(" ").append(lu.getLocalized(locale, PATH+".for")).append(" ")
						.append(TimeUtil.durationToLocalizedString(lu, locale, duration))
						.append("\n");
				}
			} catch (NumberFormatException ignored) {}
		}

		if (builder.isEmpty()) return null;

		return new Field(
			lu.getLocalized(locale, PATH+".autopunish_title").formatted(strikes),
			builder.toString(),
			false
		);
	}

	// ---- Shared by the commands and the message menus ----

	/**
	 * @return path of the error to show if the target can't be struck by the moderator, or null if it can.
	 */
	@Nullable
	public String validateTarget(@NotNull Guild guild, @NotNull Member mod, @NotNull Member target) {
		if (target.getUser().isBot() || target.equals(guild.getSelfMember()) || target.equals(mod))
			return "errors.option.user_self";
		if (!guild.getSelfMember().canInteract(target) || !mod.canInteract(target))
			return "errors.option.member_interact";
		return null;
	}

	/**
	 * @return when the target may be game struck in the channel again, or null if no strike cooldown applies.
	 */
	@Nullable
	public Instant getGameCooldownEnd(@NotNull Guild guild, long channelId, @NotNull Member target) {
		Duration strikeCooldown = bot.getDBUtil().getGuildSettings(guild).getStrikeCooldown();
		if (!strikeCooldown.isPositive()) return null;
		Instant lastUpdate = bot.getDBUtil().games.getLastUpdate(channelId, target.getIdLong());
		if (lastUpdate == null) return null;
		Instant end = lastUpdate.plus(strikeCooldown);
		return end.isAfter(Instant.now()) ? end : null;
	}

	/** Embed telling that the target was struck recently and when the next strike is possible. */
	@NotNull
	public MessageEmbed cooldownEmbed(@NotNull DiscordLocale locale, @NotNull Instant end) {
		return bot.getEmbedUtil().getEmbed(Constants.COLOR_FAILURE)
			.setDescription(lu.getLocalized(locale, PATH+".cooldown").formatted(TimeFormat.RELATIVE.format(end)))
			.build();
	}

	public record StrikeResult(@NotNull CaseType type, @NotNull CaseData caseData, @Nullable Field action) {}

	/**
	 * Informs the target, saves the case and applies the strikes with their punishments.
	 * Saving the case throws {@link SQLException}.
	 */
	@NotNull
	public StrikeResult issueStrike(@NotNull Guild guild, @NotNull Member mod, @NotNull Member target, int amount,
									@NotNull String reason, @NotNull DiscordLocale locale) throws Exception {
		final CaseType type = CaseType.byType(20 + amount);
		informTarget(guild, target, mod.getUser(), type, reason, locale);

		final CaseData caseData = bot.getDBUtil().cases.add(
			type, target.getIdLong(), target.getUser().getName(),
			mod.getIdLong(), mod.getUser().getName(),
			guild.getIdLong(), reason, null
		);
		return new StrikeResult(type, caseData, executeStrike(locale, guild, target, amount, caseData.getRowId()));
	}

	public record GameStrikeResult(@NotNull CaseData caseData, int strikeCount, boolean banned) {}

	/**
	 * Saves the game strike and its case, bans the target from the channel when the limit is reached,
	 * and informs the target (DM and drama channel).
	 */
	@NotNull
	public GameStrikeResult issueGameStrike(@NotNull Guild guild, @NotNull GuildChannel channel, @NotNull Member mod,
											@NotNull Member target, @Nullable String reason, int maxStrikes) throws SQLException {
		bot.getDBUtil().games.addStrike(guild.getIdLong(), channel.getIdLong(), target.getIdLong());
		final CaseData caseData = bot.getDBUtil().cases.add(
			CaseType.GAME_STRIKE, target.getIdLong(), target.getUser().getName(),
			mod.getIdLong(), mod.getUser().getName(),
			guild.getIdLong(), reason, null
		);
		final int strikeCount = bot.getDBUtil().games.countStrikes(channel.getIdLong(), target.getIdLong());

		final boolean banned = strikeCount >= maxStrikes;
		if (banned) {
			// Persist first, so the ban is not lost when the channel permissions can not be changed right now
			try {
				bot.getDBUtil().games.setBanned(channel.getIdLong(), target.getIdLong(), true);
			} catch (SQLException ex) {
				App.getLogger().error("Game ban, failed to save the state for {} in {}", target.getId(), channel.getId(), ex);
			}
			applyGameBan(channel, target);
		}

		final GuildSettingsManager.DramaLevel dramaLevel = bot.getDBUtil().getGuildSettings(guild).getDramaLevel();
		target.getUser().openPrivateChannel().queue(pm -> {
			final String text = bot.getModerationUtil().getGamestrikeDmText(CaseType.GAME_STRIKE, guild, reason, mod.getUser(), channel, strikeCount, maxStrikes);
			if (text == null) return;
			pm.sendMessage(text).setSuppressEmbeds(true)
				.queue(null, new ErrorHandler().handle(ErrorResponse.CANNOT_SEND_TO_USER, _ -> {
					if (dramaLevel.equals(GuildSettingsManager.DramaLevel.ONLY_BAD_DM)) {
						sendGameDrama(guild, target, reason, channel, true);
					}
				}));
		});
		if (dramaLevel.equals(GuildSettingsManager.DramaLevel.ALL)) {
			sendGameDrama(guild, target, reason, channel, false);
		}
		return new GameStrikeResult(caseData, strikeCount, banned);
	}

	/**
	 * Restricts the member in the game channel with a permission override, keeping the other bits of the override.
	 * The persisted ban flag is the source of truth, this only brings the channel in line with it.
	 * @return future with true when the override is in place, false when it could not be applied (logged).
	 */
	@NotNull
	public CompletableFuture<Boolean> applyGameBan(@NotNull GuildChannel channel, @NotNull Member target) {
		try {
			return channel.getPermissionContainer().upsertPermissionOverride(target)
				.deny(GAME_DENY_PERMS).reason("Game ban")
				.submit()
				.handle((_, failure) -> {
					if (failure != null) {
						App.getLogger().warn("Game ban, failed to restrict {} in {}: {}", target.getId(), channel.getId(), failure.getMessage());
					}
					return failure == null;
				});
		} catch (InsufficientPermissionException ex) {
			App.getLogger().warn("Game ban, failed to restrict {} in {}: {}", target.getId(), channel.getId(), ex.getMessage());
			return CompletableFuture.completedFuture(false);
		}
	}

	/**
	 * Removes only the game restriction from the user's override in the channel, other bits stay.
	 * The override is deleted when nothing else is left in it. Works for users who left the guild.
	 * @return future with true when the channel has no restriction left, false when it could not be lifted (logged).
	 */
	@NotNull
	public CompletableFuture<Boolean> liftGameBan(@NotNull GuildChannel channel, long userId) {
		final var override = channel.getPermissionContainer().getMemberPermissionOverrides().stream()
			.filter(ov -> ov.getIdLong() == userId)
			.findFirst().orElse(null);
		if (override == null) return CompletableFuture.completedFuture(true);

		try {
			final boolean empty = override.getAllowedRaw() == 0 && (override.getDeniedRaw() & ~GAME_DENY_PERMS) == 0;
			final CompletableFuture<?> action = empty
				? override.delete().reason("Game ban lifted").submit()
				: override.getManager().clear(GAME_DENY_PERMS).reason("Game ban lifted").submit();
			return action.handle((_, failure) -> {
				if (failure != null) {
					App.getLogger().warn("Game ban, failed to lift for {} in {}: {}", userId, channel.getId(), failure.getMessage());
				}
				return failure == null;
			});
		} catch (InsufficientPermissionException ex) {
			App.getLogger().warn("Game ban, failed to lift for {} in {}: {}", userId, channel.getId(), ex.getMessage());
			return CompletableFuture.completedFuture(false);
		}
	}

	/**
	 * Clears the ban flag and lifts the channel restriction, if the user is banned there.
	 * The flag is only cleared once the override is gone, so a failed lift stays recorded.
	 * @return false when the user is still banned.
	 */
	@NotNull
	public CompletableFuture<Boolean> unbanGame(@NotNull GuildChannel channel, long userId) {
		final var games = bot.getDBUtil().games;
		if (!games.isBanned(channel.getIdLong(), userId)) return CompletableFuture.completedFuture(true);
		return liftGameBan(channel, userId).thenApply(lifted -> {
			if (!lifted) return false;
			try {
				games.setBanned(channel.getIdLong(), userId, false);
			} catch (SQLException ex) {
				App.getLogger().error("Game ban, failed to clear the state for {} in {}", userId, channel.getId(), ex);
				return false;
			}
			return true;
		});
	}

	private void sendGameDrama(Guild guild, Member target, String reason, GuildChannel channel, boolean ping) {
		TextChannel dramaChannel = Optional.ofNullable(bot.getDBUtil().getGuildSettings(guild).getDramaChannelId())
			.map(guild.getJDA()::getTextChannelById)
			.orElse(null);
		if (dramaChannel == null) return;
		final MessageEmbed dramaEmbed = bot.getModerationUtil().getDramaEmbed(CaseType.GAME_STRIKE, guild, target, reason, null, channel);
		if (dramaEmbed == null) return;
		if (ping)
			dramaChannel.sendMessage("||%s||".formatted(target.getAsMention())).addEmbeds(dramaEmbed).queue();
		else
			dramaChannel.sendMessageEmbeds(dramaEmbed).queue();
	}

	// ---- Striking a message ----

	private static final String MSG_PATH = "menus.strike_message";
	public static final String MESSAGE_MODAL_ID = "strike_msg";
	/** Same form without the amount, the strike is a game strike in the channel of the message. */
	public static final String GAME_MESSAGE_MODAL_ID = "gstrike_msg";
	private static final int CHANNEL_MAX_CHARS = 40;
	/** The case reason also holds the channel, see {@link #buildReason}. */
	public static final int REASON_MAX_CHARS = Limits.REASON_CHARS - CHANNEL_MAX_CHARS - " | #".length();
	private static final int FILE_MAX_BYTES = 8 * 1024 * 1024;
	private static final int FILES_MAX_BYTES = 20 * 1024 * 1024;
	private static final int FILES_MAX = 10;
	/** Permissions taken away from a user banned in a game channel. */
	public static final long GAME_DENY_PERMS = Permission.getRaw(Permission.MESSAGE_SEND, Permission.MESSAGE_SEND_IN_THREADS, Permission.MESSAGE_ADD_REACTION, Permission.CREATE_PUBLIC_THREADS);

	// The modal answer carries ids only, the message itself is kept for when the moderator submits
	private final Cache<Long, Message> messageCache = Caffeine.newBuilder()
		.expireAfterWrite(15, TimeUnit.MINUTES)
		.maximumSize(500)
		.build();

	public void cacheMessage(@NotNull Message message) {
		messageCache.put(message.getIdLong(), message);
	}

	/**
	 * Form asking for the reason and the amount of strikes.
	 */
	@NotNull
	public Modal buildMessageModal(@NotNull DiscordLocale locale, @NotNull Message target) {
		StringSelectMenu amountSelect = StringSelectMenu.create("amount").setRequiredRange(1, 1)
			.addOptions(
				SelectOption.of(lu.getLocalized(locale, PATH+".severity.minor"), "1").withDefault(true),
				SelectOption.of(lu.getLocalized(locale, PATH+".severity.severe"), "2"),
				SelectOption.of(lu.getLocalized(locale, PATH+".severity.extreme"), "3")
			)
			.build();

		return Modal.create("%s:%s:%s".formatted(MESSAGE_MODAL_ID, target.getChannelId(), target.getId()),
				lu.getLocalized(locale, MSG_PATH+".modal_title"))
			.addComponents(
				reasonField(locale, REASON_MAX_CHARS),
				Label.of(lu.getLocalized(locale, MSG_PATH+".amount"), amountSelect)
			)
			.build();
	}

	/**
	 * Form asking for the reason of a game strike, which has no amount.
	 */
	@NotNull
	public Modal buildGameMessageModal(@NotNull DiscordLocale locale, @NotNull Message target) {
		return Modal.create("%s:%s:%s".formatted(GAME_MESSAGE_MODAL_ID, target.getChannelId(), target.getId()),
				lu.getLocalized(locale, MSG_PATH+".game_modal_title"))
			.addComponents(reasonField(locale, Limits.REASON_CHARS))
			.build();
	}

	private Label reasonField(DiscordLocale locale, int maxLength) {
		return Label.of(lu.getLocalized(locale, MSG_PATH+".reason"),
			TextInput.create("reason", TextInputStyle.PARAGRAPH)
				.setRequired(true)
				.setMaxLength(maxLength)
				.build());
	}

	/**
	 * Handles the submitted form. The interaction has to be deferred (ephemeral) already.
	 * <p>
	 * Order matters: the message is read and its attachments downloaded first, because the files are gone from
	 * Discord once the message is deleted; the message is deleted before the strike is issued, so a failed delete
	 * doesn't leave a strike for a message that is still there.
	 * @param game whether it is a game strike in the channel of the message; the amount is then 0 down the flow.
	 */
	public void handleMessageModal(@NotNull ModalInteractionEvent event, long channelId, long messageId, boolean game) {
		final Guild guild = event.getGuild();
		final Member mod = event.getMember();
		if (guild == null || mod == null) return;

		if (!bot.getCheckUtil().hasAccess(mod, game ? AccessPermission.CMD_GAME_STRIKE : AccessPermission.CMD_STRIKE)) {
			fail(event, "errors.interaction.no_access", null);
			return;
		}

		// A required field still accepts only spaces
		final String reason = Optional.ofNullable(event.getValue("reason"))
			.map(ModalMapping::getAsString).map(String::strip).orElse("");
		if (reason.isEmpty()) {
			fail(event, MSG_PATH+".no_reason", null);
			return;
		}
		final int amount;
		if (game) {
			amount = 0;
		} else {
			ModalMapping amountValue = event.getValue("amount");
			if (amountValue == null || amountValue.getAsStringList().isEmpty()) {
				fail(event, "errors.error", null);
				return;
			}
			try {
				amount = Math.clamp(Integer.parseInt(amountValue.getAsStringList().getFirst()), 1, 3);
			} catch (NumberFormatException ex) {
				fail(event, "errors.error", null);
				return;
			}
		}

		GuildMessageChannel channel = guild.getChannelById(GuildMessageChannel.class, channelId);
		if (channel == null) {
			fail(event, MSG_PATH+".message_gone", null);
			return;
		}
		if (!guild.getSelfMember().hasPermission(channel, Permission.VIEW_CHANNEL, Permission.MESSAGE_MANAGE)) {
			fail(event, MSG_PATH+".no_delete", null);
			return;
		}

		if (game && bot.getDBUtil().games.getMaxStrikes(channelId) == null) {
			fail(event, MSG_PATH+".not_game_channel", null);
			return;
		}

		Message cached = messageCache.getIfPresent(messageId);
		if (cached != null) {
			checkAuthor(event, guild, mod, channel, cached, amount, reason);
		} else {
			channel.retrieveMessageById(messageId).queue(
				message -> checkAuthor(event, guild, mod, channel, message, amount, reason),
				_ -> fail(event, MSG_PATH+".message_gone", null)
			);
		}
	}

	private void checkAuthor(ModalInteractionEvent event, Guild guild, Member mod, GuildMessageChannel channel,
							 Message message, int amount, String reason) {
		if (message.getAuthor().isBot() || message.isWebhookMessage() || message.getAuthor().isSystem()
			|| message.getAuthor().equals(mod.getUser())) {
			fail(event, "errors.option.user_self", null);
			return;
		}
		guild.retrieveMemberById(message.getAuthor().getIdLong()).queue(target -> {
			final String error = validateTarget(guild, mod, target);
			if (error != null) {
				fail(event, error, null);
				return;
			}
			Instant cooldown = amount == 0 ? getGameCooldownEnd(guild, channel.getIdLong(), target) : getCooldownEnd(guild, target);
			if (cooldown != null) {
				event.getHook().editOriginalEmbeds(cooldownEmbed(lu.getLocale(event), cooldown)).queue();
				return;
			}
			collectEvidence(event, guild, mod, target, channel, message, amount, reason);
		}, _ -> fail(event, MSG_PATH+".author_left", null));
	}

	private void collectEvidence(ModalInteractionEvent event, Guild guild, Member mod, Member target, GuildMessageChannel channel,
								 Message message, int amount, String reason) {
		final List<String> skipped = new CopyOnWriteArrayList<>();
		final List<CompletableFuture<FileUpload>> downloads = new ArrayList<>();
		long total = 0;
		for (Message.Attachment attachment : message.getAttachments()) {
			if (downloads.size() >= FILES_MAX) {
				skipped.add("%s (limit of %d files)".formatted(attachment.getFileName(), FILES_MAX));
			} else if (attachment.getSize() > FILE_MAX_BYTES || total + attachment.getSize() > FILES_MAX_BYTES) {
				skipped.add("%s (%.1f MiB, too large)".formatted(attachment.getFileName(), attachment.getSize() / 1_048_576d));
			} else {
				total += attachment.getSize();
				// the id keeps files with the same name apart
				final String fileName = attachment.getId() + "_" + attachment.getFileName();
				downloads.add(attachment.getProxy().download().thenApply(stream -> {
					try (stream) {
						return FileUpload.fromData(stream.readAllBytes(), fileName);
					} catch (IOException e) {
						throw new UncheckedIOException(e);
					}
				}).exceptionally(_ -> {
					skipped.add("%s (download failed)".formatted(attachment.getFileName()));
					return null;
				}));
			}
		}

		CompletableFuture.allOf(downloads.toArray(CompletableFuture[]::new)).whenComplete((_, _) -> {
			final List<FileUpload> files = downloads.stream()
				.map(CompletableFuture::join)
				.filter(Objects::nonNull)
				.toList();
			final Runnable issue = () -> issueMessageStrike(event, guild, mod, target, channel, message, amount, reason, files, skipped);
			channel.deleteMessageById(message.getIdLong()).reason("Strike by "+mod.getUser().getName()).queue(
				_ -> issue.run(),
				failure -> {
					// already gone, the strike can still be given for the saved copy
					if (failure instanceof ErrorResponseException ere && ere.getErrorResponse() == ErrorResponse.UNKNOWN_MESSAGE)
						issue.run();
					else
						fail(event, MSG_PATH+".no_delete", failure.getMessage());
				}
			);
		});
	}

	private void issueGameMessageStrike(ModalInteractionEvent event, Guild guild, Member mod, Member target, GuildMessageChannel channel,
										Message message, String reason, List<FileUpload> files, List<String> skipped) {
		final Integer maxStrikes = bot.getDBUtil().games.getMaxStrikes(channel.getIdLong());
		if (maxStrikes == null) {
			fail(event, MSG_PATH+".not_game_channel", null);
			return;
		}

		final GameStrikeResult result;
		try {
			result = issueGameStrike(guild, channel, mod, target, reason, maxStrikes);
		} catch (SQLException ex) {
			fail(event, "errors.database", ex.getMessage());
			return;
		}
		final CaseData caseData = result.caseData();

		bot.getGuildLogger().mod.onNewCase(guild, target.getUser(), caseData, result.strikeCount()+"/"+maxStrikes).thenAccept(logUrl -> {
			bot.getDBUtil().cases.setLogUrl(caseData.getRowId(), logUrl);
			bot.getGuildLogger().mod.onStrikeMessage(guild, caseData, message, files, skipped);

			event.getHook().editOriginalEmbeds(bot.getEmbedUtil().getEmbed(Constants.COLOR_SUCCESS)
				.setDescription(lu.getText(event, "bot.games.gamestrike.done").formatted(target.getAsMention(), channel.getAsMention()))
				.setFooter("#"+caseData.getLocalId())
				.build()).queue();
		});
	}

	private void issueMessageStrike(ModalInteractionEvent event, Guild guild, Member mod, Member target, GuildMessageChannel channel,
									Message message, int amount, String enteredReason, List<FileUpload> files, List<String> skipped) {
		final DiscordLocale locale = lu.getLocale(event);
		if (amount == 0) {
			issueGameMessageStrike(event, guild, mod, target, channel, message, enteredReason, files, skipped);
			return;
		}
		final String reason = buildReason(enteredReason, channel.getName());
		final StrikeResult result;
		try {
			result = issueStrike(guild, mod, target, amount, reason, locale);
		} catch (SQLException ex) {
			fail(event, "errors.database", ex.getMessage());
			return;
		} catch (Exception e) {
			fail(event, "errors.error", e.getMessage());
			return;
		}
		final CaseData caseData = result.caseData();
		final CaseType type = result.type();
		final Field action = result.action();

		bot.getGuildLogger().mod.onNewCase(guild, target.getUser(), caseData).thenAccept(logUrl -> {
			bot.getDBUtil().cases.setLogUrl(caseData.getRowId(), logUrl);
			// what was said goes right after the case
			bot.getGuildLogger().mod.onStrikeMessage(guild, caseData, message, files, skipped);

			EmbedBuilder builder = bot.getModerationUtil().actionEmbed(locale, caseData.getLocalIdInt(),
				PATH+".success", type.getPath(), target.getUser(), mod.getUser(), reason, logUrl);
			if (action != null) builder.addField(action);
			event.getHook().editOriginalEmbeds(builder.build()).queue();
		});
	}

	/** {@code Reason | #channel} on one line, shortened to fit the case reason. */
	@NotNull
	public static String buildReason(@NotNull String reason, @NotNull String channelName) {
		return MessageUtil.limitString(reason.strip().replaceAll("\\s+", " "), REASON_MAX_CHARS)
			+ " | #" + MessageUtil.limitString(channelName, CHANNEL_MAX_CHARS);
	}

	private void fail(ModalInteractionEvent event, String path, @Nullable String details) {
		event.getHook().editOriginalEmbeds(bot.getEmbedUtil().getError(event, path, details)).queue();
	}

}
