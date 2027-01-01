package dev.fileeditor.votl.utils.logs;

import static dev.fileeditor.votl.utils.CastUtil.castLong;
import static dev.fileeditor.votl.utils.message.TimeUtil.formatTime;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.stream.Collectors;

import dev.fileeditor.votl.App;
import dev.fileeditor.votl.objects.CmdModule;
import dev.fileeditor.votl.objects.ExpType;
import dev.fileeditor.votl.objects.RoleType;
import dev.fileeditor.votl.objects.constants.Constants;
import dev.fileeditor.votl.objects.logs.LogEvent;
import dev.fileeditor.votl.objects.logs.MessageData;
import dev.fileeditor.votl.utils.TicketUtil.TicketTranscript;
import dev.fileeditor.votl.utils.database.managers.CaseManager.CaseData;
import dev.fileeditor.votl.utils.database.managers.TicketManager.RatedTicket;
import dev.fileeditor.votl.utils.file.lang.LocaleUtil;
import dev.fileeditor.votl.utils.invite.InviteInfo;
import dev.fileeditor.votl.utils.message.MessageUtil;
import dev.fileeditor.votl.utils.message.TimeUtil;

import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.audit.AuditLogChange;
import net.dv8tion.jda.api.audit.AuditLogEntry;
import net.dv8tion.jda.api.audit.AuditLogOption;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.Guild.ExplicitContentLevel;
import net.dv8tion.jda.api.entities.Guild.MFALevel;
import net.dv8tion.jda.api.entities.Guild.NotificationLevel;
import net.dv8tion.jda.api.entities.channel.ChannelType;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;
import net.dv8tion.jda.api.interactions.DiscordLocale;
import net.dv8tion.jda.api.utils.TimeFormat;
import net.dv8tion.jda.internal.utils.tuple.Pair;

import com.jayway.jsonpath.JsonPath;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

@SuppressWarnings({"FieldCanBeLocal", "UnusedReturnValue"})
public class LogEmbedUtil {

	private final @NotNull LocaleUtil lu;

	private final int GREEN_DARK = 0x277236;
	private final int GREEN_LIGHT = 0x67CB7B;
	private final int AMBER_DARK = 0xCA8B02;
	private final int AMBER_LIGHT = 0xFDBE35;
	private final int RED_DARK = 0xB31E22;
	private final int RED_LIGHT = 0xCC6666;
	private final int WHITE = 0xFFFFFF;
	private final int DEFAULT = Constants.COLOR_DEFAULT;

	public LogEmbedUtil() {
		this.lu = App.getInstance().getLocaleUtil();
	}

	private String localized(DiscordLocale locale, String pathFooter) {
		return lu.getLocalized(locale, "logger."+pathFooter);
	}

	private class LogEmbedBuilder {

		private final DiscordLocale locale;
		private final EmbedBuilder builder;

		public LogEmbedBuilder(DiscordLocale locale) {
			this.locale = locale;
			this.builder = new EmbedBuilder().setColor(DEFAULT).setTimestamp(Instant.now());
		}

		public LogEmbedBuilder(DiscordLocale locale, int color) {
			this.locale = locale;
			this.builder = new EmbedBuilder().setColor(color).setTimestamp(Instant.now());
		}

		public LogEmbedBuilder(DiscordLocale locale, Instant timestamp) {
			this.locale = locale;
			this.builder = new EmbedBuilder().setColor(DEFAULT).setTimestamp(timestamp);
		}

		public LogEmbedBuilder setId(Object id) {
			builder.setFooter("ID: "+id);
			return this;
		}

		public LogEmbedBuilder setHeader(String path) {
			builder.setAuthor(localized(locale, path));
			return this;
		}

		public LogEmbedBuilder setHeader(String path, Object... args) {
			builder.setAuthor(localized(locale, path).formatted(args));
			return this;
		}

		public LogEmbedBuilder setHeaderIcon(String path, String iconUrl, Object... args) {
			try {
				builder.setAuthor(localized(locale, path).formatted(args), null, iconUrl);
			} catch(IllegalArgumentException ex) {
				if (ex.getMessage() != null && ex.getMessage().contains("URL must be a valid"))
					builder.setAuthor(localized(locale, path).formatted(args));
				else
					throw ex;
			}
			return this;
		}

		public LogEmbedBuilder setHeader(LogEvent logEvent, Object... args) {
			builder.setAuthor(lu.getLocalized(locale, logEvent.getPath()).formatted(args));
			return this;
		}

		public LogEmbedBuilder setHeaderIcon(LogEvent logEvent, String iconUrl, Object... args) {
			try {
				builder.setAuthor(lu.getLocalized(locale, logEvent.getPath()).formatted(args), null, iconUrl);
			} catch(IllegalArgumentException ex) {
				if (ex.getMessage() != null && ex.getMessage().contains("URL must be a valid"))
					builder.setAuthor(lu.getLocalized(locale, logEvent.getPath()).formatted(args));
				else
					throw ex;
			}
			return this;
		}

		public LogEmbedBuilder addEmptyField(String value) {
			builder.addField("", value, false);
			return this;
		}

		public LogEmbedBuilder addField(String path, String value) {
			return addField(path, value, true);
		}

		public LogEmbedBuilder addField(String path, String value, boolean inline) {
			if (value != null)
				builder.addField(localized(locale, path), value, inline);
			return this;
		}

		public LogEmbedBuilder setUser(Long userId) {
			return addField("user", userId == null ? "-" : "<@"+userId+">");
		}

		public LogEmbedBuilder setMod(Long modId) {
			return addField("moderation.mod", modId == null ? "-" : "<@"+modId+">");
		}

		public LogEmbedBuilder setEnforcer(Long userId) {
			return setEnforcer(userId == null ? "-" : "<@"+userId+">");
		}

		public LogEmbedBuilder setEnforcer(String userMention) {
			return addField("enforcer", userMention);
		}

		public LogEmbedBuilder setReason(String reason) {
			return addField("reason", reason == null ? "-" : reason);
		}

		public LogEmbedBuilder setReasonNull(String reason) {
			return addField("reason", reason);
		}

		public LogEmbedBuilder setColor(int color) {
			builder.setColor(color);
			return this;
		}

		public LogEmbedBuilder setFooter(String text) {
			builder.setFooter(text);
			return this;
		}

		public LogEmbedBuilder setTitle(String path) {
			builder.setTitle(localized(locale, path));
			return this;
		}

		public LogEmbedBuilder setDescription(String text) {
			builder.setDescription(text);
			return this;
		}

		public LogEmbedBuilder appendDescription(String text) {
			builder.appendDescription(text);
			return this;
		}

		public LogEmbedBuilder setThumbnail(@Nullable String url) {
			builder.setThumbnail(url);
			return this;
		}

		public LogEmbedBuilder setImage(String url) {
			builder.setImage(url);
			return this;
		}

		public LogEmbedBuilder addProof(String fileName) {
			if (fileName!=null) builder.setImage("attachment://"+fileName);
			return this;
		}

		public MessageEmbed build() {
			return builder.build();
		}
	}

	// Moderation
	@NotNull
	private LogEmbedBuilder moderationEmbedBuilder(DiscordLocale locale, CaseData caseData) {
		return moderationEmbedBuilder(locale, caseData, null);
	}

	@NotNull
	private LogEmbedBuilder moderationEmbedBuilder(DiscordLocale locale, CaseData caseData, String userIcon) {
		LogEmbedBuilder builder = new LogEmbedBuilder(locale, caseData.getTimeStart())
			.setHeaderIcon("moderation.case", userIcon, caseData.getLocalId(), lu.getLocalized(locale, caseData.getType().getPath()), caseData.getTargetTag())
			.setUser(caseData.getTargetId())
			.setMod(caseData.getModId()>0 ? caseData.getModId() : null)
			.setReason(caseData.getReason())
			.setId(caseData.getTargetId());
		if (!caseData.getDuration().isNegative())
			builder.addField("duration", TimeUtil.formatDuration(lu, locale, caseData.getTimeStart(), caseData.getDuration()));
		return builder;
	}

	public MessageEmbed getCaseEmbed(DiscordLocale locale, CaseData caseData) {
		LogEmbedBuilder embedBuilder = moderationEmbedBuilder(locale, caseData);
		if (caseData.getLogUrl() != null)
			embedBuilder.addEmptyField(lu.getLocalized(locale, "logger.moderation.log_url").formatted(caseData.getLogUrl()));
		return embedBuilder.build();
	}

	//  Ban
	@NotNull
	public MessageEmbed banEmbed(DiscordLocale locale, CaseData caseData, String userIcon, String proofFileName) {
		return moderationEmbedBuilder(locale, caseData, userIcon)
			.setColor(RED_DARK)
			.addProof(proofFileName)
			.build();
	}

	@NotNull
	public MessageEmbed helperBanEmbed(DiscordLocale locale, int groupId, User target, String reason, int success, int max) {
		return new LogEmbedBuilder(locale, RED_DARK)
			.setHeaderIcon("moderation.ban.sync", target.getEffectiveAvatarUrl(), target.getName())
			.setUser(target.getIdLong())
			.setReason(reason)
			.addField("moderation.success", success+"/"+max)
			.setFooter("Group ID: "+groupId)
			.build();
	}

	@NotNull
	public MessageEmbed userBanEmbed(DiscordLocale locale, User target, String reason, long modId) {
		return new LogEmbedBuilder(locale, RED_DARK)
			.setHeaderIcon(LogEvent.BAN, target.getEffectiveAvatarUrl(), target.getName())
			.setUser(target.getIdLong())
			.setReason(reason)
			.setMod(modId)
			.setId(target.getId())
			.build();
	} 

	//  Unban
	@NotNull
	public MessageEmbed unbanEmbed(DiscordLocale locale, CaseData caseData, String banReason) {
		return moderationEmbedBuilder(locale, caseData)
			.setColor(AMBER_DARK)
			.addField("moderation.unban.ban_reason", banReason)
			.build();
	}

	@NotNull
	public MessageEmbed helperUnbanEmbed(DiscordLocale locale, int groupId, User target, String reason, int success, int max) {
		return new LogEmbedBuilder(locale, AMBER_DARK)
			.setHeaderIcon("moderation.unban.sync", target.getEffectiveAvatarUrl(), target.getName())
			.setUser(target.getIdLong())
			.setReason(reason)
			.addField("moderation.success", success+"/"+max)
			.setFooter("Group ID: "+groupId)
			.build();
	}

	@NotNull
	public MessageEmbed autoUnbanEmbed(DiscordLocale locale, CaseData caseData) {
		return new LogEmbedBuilder(locale, AMBER_DARK)
			.setHeader("moderation.unban.title_expired", caseData.getTargetTag())
			.setUser(caseData.getTargetId())
			.addField("moderation.unban.ban_reason", caseData.getReason())
			.addField("duration", TimeUtil.durationToLocalizedString(lu, locale, caseData.getDuration()))
			.setId(caseData.getTargetId())
			.build();
	}

	@NotNull
	public MessageEmbed userUnbanEmbed(DiscordLocale locale, User target, String reason, long modId) {
		return new LogEmbedBuilder(locale, AMBER_DARK)
			.setHeaderIcon(LogEvent.UNBAN, target.getEffectiveAvatarUrl(), target.getName())
			.setUser(target.getIdLong())
			.setReason(reason)
			.setMod(modId)
			.setId(target.getId())
			.build();
	} 

	//  Kick
	@NotNull
	public MessageEmbed kickEmbed(DiscordLocale locale, CaseData caseData, String userIcon, String proofFileName) {
		return moderationEmbedBuilder(locale, caseData, userIcon)
			.setColor(RED_DARK)
			.addProof(proofFileName)
			.build();
	}

	@NotNull
	public MessageEmbed helperKickEmbed(DiscordLocale locale, Integer groupId, User target, String reason, int success, int max) {
		return new LogEmbedBuilder(locale, RED_DARK)
			.setHeaderIcon("moderation.kick.sync", target.getEffectiveAvatarUrl(), target.getName())
			.setUser(target.getIdLong())
			.setReason(reason)
			.addField("moderation.success", success+"/"+max)
			.setFooter("Group ID: "+groupId)
			.build();
	}

	@NotNull
	public MessageEmbed userKickEmbed(DiscordLocale locale, User target, String reason, long modId) {
		return new LogEmbedBuilder(locale, RED_DARK)
			.setHeaderIcon(LogEvent.KICK, target.getEffectiveAvatarUrl(), target.getName())
			.setUser(target.getIdLong())
			.setReason(reason)
			.setMod(modId)
			.setId(target.getId())
			.build();
	}

	//  Mute
	@NotNull
	public MessageEmbed muteEmbed(DiscordLocale locale, CaseData caseData, String userIcon, String proofFileName) {
		return moderationEmbedBuilder(locale, caseData, userIcon)
			.setColor(RED_DARK)
			.addProof(proofFileName)
			.build();
	}

	@NotNull
	public MessageEmbed unmuteEmbed(DiscordLocale locale, CaseData caseData, String userIcon, String muteReason) {
		return moderationEmbedBuilder(locale, caseData, userIcon)
			.setColor(AMBER_DARK)
			.addField("moderation.unmute.mute_reason", muteReason)
			.build();
	}

	@NotNull
	public MessageEmbed userTimeoutUpdateEmbed(DiscordLocale locale, User target, String reason, long modId, OffsetDateTime until) {
		return new LogEmbedBuilder(locale, RED_DARK)
			.setHeaderIcon(LogEvent.TIMEOUT, target.getEffectiveAvatarUrl(), target.getName())
			.setUser(target.getIdLong())
			.setReason(reason)
			.setMod(modId)
			.addField("duration", lu.getLocalized(locale, "misc.temporary").formatted(formatTime(until, false)))
			.setId(target.getId())
			.build();
	}
	@NotNull
	public MessageEmbed userTimeoutRemoveEmbed(DiscordLocale locale, User target, String reason, long modId) {
		return new LogEmbedBuilder(locale, AMBER_DARK)
			.setHeaderIcon(LogEvent.REMOVE_TIMEOUT, target.getEffectiveAvatarUrl(), target.getName())
			.setUser(target.getIdLong())
			.setReason(reason)
			.setMod(modId)
			.setId(target.getId())
			.build();
	}

	//  Strike
	public MessageEmbed strikeEmbed(DiscordLocale locale, CaseData caseData, String userIcon, String proofFileName) {
		return moderationEmbedBuilder(locale, caseData, userIcon)
			.setColor(AMBER_LIGHT)
			.addProof(proofFileName)
			.build();
	}

	/**
	 * The removed message of a strike, so the case keeps what was actually said.
	 * Content, attachments and original embeds are sent next to this embed.
	 */
	public MessageEmbed strikeMessageEmbed(DiscordLocale locale, CaseData caseData, Message message, List<String> skippedFiles) {
		LogEmbedBuilder builder = new LogEmbedBuilder(locale, AMBER_LIGHT)
			.setHeader("moderation.strike.message", caseData.getTargetTag())
			.addField("message.author", "<@%s>".formatted(caseData.getTargetId()))
			.addField("message.channel", "<#%s>".formatted(message.getChannelId()))
			.addField("moderation.strike.case", String.valueOf(caseData.getLocalIdInt()))
			.setUser(caseData.getTargetId())
			.setMod(caseData.getModId())
			.setFooter("Message ID: %s\nUser ID: %s".formatted(message.getId(), caseData.getTargetId()));
		if (!message.getContentRaw().isBlank()) {
			builder.appendDescription("**"+localized(locale, "message.content")+"**:\n")
				.appendDescription(MessageUtil.limitString(message.getContentRaw().replace("`", "'"), 3500));
		}
		if (!skippedFiles.isEmpty()) {
			builder.addField("moderation.strike.skipped", MessageUtil.limitString(String.join("\n", skippedFiles), 1000), false);
		}
		return builder.build();
	}

	public MessageEmbed strikesClearedEmbed(DiscordLocale locale, String userTag, long userId, long modId) {
		return new LogEmbedBuilder(locale, AMBER_LIGHT)
			.setHeader("moderation.strike.cleared", userTag)
			.setUser(userId)
			.setMod(modId)
			.setId(userId)
			.build();
	}

	public MessageEmbed strikeDeletedEmbed(DiscordLocale locale, String userTag, long userId, long modId, int caseLocalId, int deletedAmount, int maxAmount) {
		return new LogEmbedBuilder(locale, AMBER_LIGHT)
			.setHeader("moderation.strike.deleted", userTag)
			.addField("moderation.strike.case", String.valueOf(caseLocalId))
			.addField("moderation.strike.amount", deletedAmount+"/"+maxAmount)
			.setUser(userId)
			.setMod(modId)
			.setId(userId)
			.build();
	}

	//  Reason
	@NotNull
	public MessageEmbed reasonChangedEmbed(DiscordLocale locale, CaseData caseData, long modId, String newReason) {
		return new LogEmbedBuilder(locale)
			.setHeader("moderation.change.reason", caseData.getLocalId(), caseData.getTargetTag())
			.setDescription("> %s\n\n🔴 ~~%s~~\n🟢 %s".formatted(lu.getLocalized(locale, caseData.getType().getPath()), caseData.getReason(), newReason))
			.setUser(caseData.getTargetId())
			.setMod(modId)
			.setId(caseData.getTargetId())
			.build();
	}

	//  Duration
	@NotNull
	public MessageEmbed durationChangedEmbed(DiscordLocale locale, CaseData caseData, long modId, String newTime) {
		String oldTime = TimeUtil.formatDuration(lu, locale, caseData.getTimeStart(), caseData.getDuration());
		return new LogEmbedBuilder(locale)
			.setHeader("moderation.change.duration", caseData.getLocalId(), caseData.getTargetTag())
			.setDescription("> %s\n\n🔴 ~~%s~~\n🟢 %s".formatted(lu.getLocalized(locale, caseData.getType().getPath()), oldTime, newTime))
			.setUser(caseData.getTargetId())
			.setMod(modId)
			.setId(caseData.getTargetId())
			.build();
	}

	//  Blacklist
	@NotNull
	public MessageEmbed blacklistAddedEmbed(DiscordLocale locale, User enforcer, User target, String groupInfo) {
		return new LogEmbedBuilder(locale, RED_DARK)
			.setHeaderIcon("moderation.blacklist.added", target.getEffectiveAvatarUrl(), target.getName())
			.setUser(target.getIdLong())
			.addField("moderation.blacklist.group", groupInfo)
			.setEnforcer(enforcer.getIdLong())
			.setId(target.getId())
			.build();
	}

	@NotNull
	public MessageEmbed blacklistRemovedEmbed(DiscordLocale locale, User enforcer, User target, String groupInfo) {
		return new LogEmbedBuilder(locale, GREEN_DARK)
			.setHeaderIcon("moderation.blacklist.removed", target.getEffectiveAvatarUrl(), target.getName())
			.setUser(target.getIdLong())
			.addField("moderation.blacklist.group", groupInfo)
			.setEnforcer(enforcer.getIdLong())
			.setId(target.getId())
			.build();
	}

	//  Game
	@NotNull
	public MessageEmbed gameStrikeEmbed(DiscordLocale locale, CaseData caseData, String userIcon, String proofFileName, String text) {
		return moderationEmbedBuilder(locale, caseData, userIcon)
			.setColor(RED_LIGHT)
			.addProof(proofFileName)
			.addField("moderation.game.strikes", text)
			.build();
	}

	//  Purge
	@NotNull
	public MessageEmbed messagePurge(DiscordLocale locale, User enforcer, User target, int messageCount, GuildChannel channel) {
		return new LogEmbedBuilder(locale, RED_LIGHT)
			.setHeader("moderation.purge")
			.setUser(target==null?null:target.getIdLong())
			.addField("message.count", String.valueOf(messageCount))
			.addField("message.channel", channel.getAsMention())
			.setEnforcer(enforcer.getIdLong())
			.build();
	}


	// Roles
	@NotNull
	public MessageEmbed rolesApprovedEmbed(DiscordLocale locale, int ticketId, long memberId, String mentions, long modId) {
		return new LogEmbedBuilder(locale, GREEN_DARK)
			.setHeader("ticket.roles_title", "role-"+ticketId)
			.setUser(memberId)
			.addField("ticket.roles", mentions)
			.setEnforcer(modId)
			.setId(memberId)
			.build();
	}

	@NotNull
	public MessageEmbed roleAddedEmbed(DiscordLocale locale, long modId, long userId, String userUrl, String roleMention) {
		return new LogEmbedBuilder(locale, GREEN_LIGHT)
			.setHeaderIcon("role.added", userUrl)
			.setUser(userId)
			.addField("role.role", roleMention)
			.setMod(modId)
			.setId(userId)
			.build();
	}

	@NotNull
	public MessageEmbed rolesAddedEmbed(DiscordLocale locale, long modId, long userId, String userUrl, String rolesAdded) {
		return new LogEmbedBuilder(locale, GREEN_LIGHT)
			.setHeaderIcon("role.added_m", userUrl)
			.setUser(userId)
			.addField("role.role", rolesAdded)
			.setMod(modId)
			.setId(userId)
			.build();
	}

	@NotNull
	public MessageEmbed roleRemovedEmbed(DiscordLocale locale, long modId, long userId, String userUrl, String roleMention) {
		return new LogEmbedBuilder(locale, RED_LIGHT)
			.setHeaderIcon("role.removed", userUrl)
			.setUser(userId)
			.addField("role.role", roleMention)
			.setMod(modId)
			.setId(userId)
			.build();
	}

	@NotNull
	public MessageEmbed rolesRemovedEmbed(DiscordLocale locale, long modId, long userId, String userUrl, String rolesRemoved) {
		return new LogEmbedBuilder(locale, RED_LIGHT)
			.setHeaderIcon("role.removed_m", userUrl)
			.setUser(userId)
			.addField("role.role", rolesRemoved)
			.setMod(modId)
			.setId(userId)
			.build();
	}

	@NotNull
	public MessageEmbed roleRemovedAllEmbed(DiscordLocale locale, long modId, long roleId) {
		return new LogEmbedBuilder(locale, RED_DARK)
			.setHeader("role.removed_all")
			.addField("role.role", "<@&"+roleId+">")
			.setEnforcer(modId)
			.build();
	}

	@NotNull
	public MessageEmbed rolesModifiedEmbed(DiscordLocale locale, long modId, long userId, String userUrl, String rolesModified) {
		return new LogEmbedBuilder(locale, RED_LIGHT)
			.setHeaderIcon("role.modified", userUrl)
			.setUser(userId)
			.addField("role.role", rolesModified)
			.setMod(modId)
			.setId(userId)
			.build();
	}

	@NotNull
	public MessageEmbed tempRoleAddedEmbed(DiscordLocale locale, User mod, User user, Role role, Duration duration) {
		return new LogEmbedBuilder(locale, GREEN_LIGHT)
			.setHeaderIcon("role.temp_added", user.getEffectiveAvatarUrl())
			.setUser(user.getIdLong())
			.addField("role.role", role.getAsMention())
			.addField("duration", TimeUtil.durationToLocalizedString(lu, locale, duration))
			.setMod(mod.getIdLong())
			.setId(user.getIdLong())
			.build();
	}

	@NotNull
	public MessageEmbed tempRoleAddedEmbed(DiscordLocale locale, User mod, User user, long roleId, Duration duration, boolean deleteAfter) {
		return new LogEmbedBuilder(locale, GREEN_LIGHT)
			.setHeaderIcon("role.temp_added", user.getEffectiveAvatarUrl())
			.setUser(user.getIdLong())
			.addField("role.role", "<@&"+roleId+">")
			.addField("duration", TimeUtil.durationToLocalizedString(lu, locale, duration))
			.addField("role.temp_delete", deleteAfter?Constants.SUCCESS:Constants.FAILURE)
			.setMod(mod.getIdLong())
			.setId(user.getIdLong())
			.build();
	}

	@NotNull
	public MessageEmbed tempRoleRemovedEmbed(DiscordLocale locale, User mod, User user, Role role) {
		return new LogEmbedBuilder(locale, RED_LIGHT)
			.setHeaderIcon("role.temp_removed", user.getEffectiveAvatarUrl())
			.setUser(user.getIdLong())
			.addField("role.role", role.getAsMention())
			.setMod(mod.getIdLong())
			.setId(user.getIdLong())
			.build();
	}

	@NotNull
	public MessageEmbed tempRoleUpdatedEmbed(DiscordLocale locale, User mod, User user, Role role, Instant until) {
		return new LogEmbedBuilder(locale, AMBER_LIGHT)
			.setHeaderIcon("role.temp_updated", user.getEffectiveAvatarUrl())
			.setUser(user.getIdLong())
			.addField("role.role", role.getAsMention())
			.addField("duration", formatTime(until, false))
			.setMod(mod.getIdLong())
			.setId(user.getIdLong())
			.build();
	}

	@NotNull
	public MessageEmbed tempRoleAutoRemovedEmbed(DiscordLocale locale, long targetId, Role role) {
		return new LogEmbedBuilder(locale, RED_LIGHT)
			.setHeader("role.temp_removed")
			.setUser(targetId)
			.addField("role.role", role.getAsMention())
			.setId(targetId)
			.build();
	}

	@NotNull
	public MessageEmbed autoRoleAddedEmbed(DiscordLocale locale, User target, Role trigger, Role secondary) {
		return new LogEmbedBuilder(locale, GREEN_LIGHT)
			.setHeaderIcon("role.auto_added", target.getEffectiveAvatarUrl())
			.setUser(target.getIdLong())
			.addField("role.auto_trigger", trigger.getAsMention())
			.addField("role.role", secondary.getAsMention())
			.setId(target.getIdLong())
			.build();
	}

	@NotNull
	public MessageEmbed autoRoleRemovedEmbed(DiscordLocale locale, User target, Role trigger, Role secondary) {
		return new LogEmbedBuilder(locale, RED_LIGHT)
			.setHeaderIcon("role.auto_removed", target.getEffectiveAvatarUrl())
			.setUser(target.getIdLong())
			.addField("role.auto_trigger", trigger.getAsMention())
			.addField("role.role", secondary.getAsMention())
			.setId(target.getIdLong())
			.build();
	}


	// Group
	@NotNull
	private LogEmbedBuilder groupLogBuilder(DiscordLocale locale, long ownerId, String ownerIcon, int groupId, String name) {
		return new LogEmbedBuilder(locale)
			.setHeaderIcon("group.title", ownerIcon, name, groupId)
			.setFooter(localized(locale, "group.master")+ownerId);
	}

	@NotNull
	public MessageEmbed groupCreatedEmbed(DiscordLocale locale, String adminMention, long ownerId, String ownerIcon, int groupId, String name) {
		return groupLogBuilder(locale, ownerId, ownerIcon, groupId, name)
			.setColor(GREEN_DARK)
			.setTitle("group.created")
			.setEnforcer(adminMention)
			.build();
	}

	@NotNull
	public MessageEmbed groupMemberDeletedEmbed(DiscordLocale locale, long ownerId, String ownerIcon, int groupId, String name) {
		return groupLogBuilder(locale, ownerId, ownerIcon, groupId, name)
			.setColor(RED_DARK)
			.setTitle("group.deleted")
			.build();
	}

	@NotNull
	public MessageEmbed groupOwnerDeletedEmbed(DiscordLocale locale, String adminMention, long ownerId, String ownerIcon, int groupId, String name) {
		return groupLogBuilder(locale, ownerId, ownerIcon, groupId, name)
			.setColor(RED_DARK)
			.setTitle("group.deleted")
			.setEnforcer(adminMention)
			.build();
	}

	@NotNull
	public MessageEmbed groupMemberJoinedEmbed(DiscordLocale locale, String adminMention, long ownerId, String ownerIcon, int groupId, String name) {
		return groupLogBuilder(locale, ownerId, ownerIcon, groupId, name)
			.setColor(GREEN_DARK)
			.setTitle("group.join")
			.setEnforcer(adminMention)
			.build();
	}

	@NotNull
	public MessageEmbed groupOwnerJoinedEmbed(DiscordLocale locale, long ownerId, String ownerIcon, String targetName, long targetId, int groupId, String name) {
		return groupLogBuilder(locale, ownerId, ownerIcon, groupId, name)
			.setColor(GREEN_DARK)
			.setTitle("group.joined")
			.addField("group.guild", "*%s* (`%s`)".formatted(targetName, targetId))
			.build();
	}

	@NotNull
	public MessageEmbed groupMemberLeftEmbed(DiscordLocale locale, String adminMention, long ownerId, String ownerIcon, int groupId, String name) {
		return groupLogBuilder(locale, ownerId, ownerIcon, groupId, name)
			.setColor(RED_DARK)
			.setTitle("group.leave")
			.setEnforcer(adminMention)
			.build();
	}

	@NotNull
	public MessageEmbed groupOwnerLeftEmbed(DiscordLocale locale, long ownerId, String ownerIcon, String targetName, long targetId, int groupId, String name) {
		return groupLogBuilder(locale, ownerId, ownerIcon, groupId, name)
			.setColor(RED_DARK)
			.setTitle("group.left")
			.addField("group.guild", "*%s* (`%s`)".formatted(targetName, targetId))
			.build();
	}

	@NotNull
	public MessageEmbed automodSyncAddedEmbed(DiscordLocale locale, String adminMention, long ownerId, String ownerIcon, int groupId, String name, long ruleId, String ruleName) {
		return groupLogBuilder(locale, ownerId, ownerIcon, groupId, name)
			.setColor(GREEN_DARK)
			.setTitle("group.automod.added")
			.addField("group.automod.rule", "%s (`%s`)".formatted(ruleName, ruleId))
			.setEnforcer(adminMention)
			.build();
	}

	@NotNull
	public MessageEmbed automodSyncRemovedEmbed(DiscordLocale locale, String adminMention, long ownerId, String ownerIcon, int groupId, String name, long ruleId, String ruleName) {
		return groupLogBuilder(locale, ownerId, ownerIcon, groupId, name)
			.setColor(RED_DARK)
			.setTitle("group.automod.removed")
			.addField("group.automod.rule", "%s (`%s`)".formatted(ruleName, ruleId))
			.setEnforcer(adminMention)
			.build();
	}

	@NotNull
	public MessageEmbed automodSyncPushedEmbed(DiscordLocale locale, long ownerId, String ownerIcon, int groupId, String name, long ruleId, String ruleName, int success, int max) {
		return groupLogBuilder(locale, ownerId, ownerIcon, groupId, name)
			.setColor(GREEN_DARK)
			.setTitle("group.automod.synced")
			.addField("group.automod.rule", "%s (`%s`)".formatted(ruleName, ruleId))
			.addField("moderation.success", success+"/"+max)
			.build();
	}

	@NotNull
	public MessageEmbed automodSyncDeletedEmbed(DiscordLocale locale, long ownerId, String ownerIcon, int groupId, String name, long ruleId, String ruleName) {
		return groupLogBuilder(locale, ownerId, ownerIcon, groupId, name)
			.setColor(RED_DARK)
			.setTitle("group.automod.rule_deleted")
			.addField("group.automod.rule", "%s (`%s`)".formatted(ruleName, ruleId))
			.build();
	}

	@NotNull
	public MessageEmbed groupOwnerRemovedEmbed(DiscordLocale locale, String adminMention, long ownerId, String ownerIcon, String targetName, long targetId, int groupId, String name) {
		return groupLogBuilder(locale, ownerId, ownerIcon, groupId, name)
			.setColor(RED_DARK)
			.setTitle("group.removed")
			.addField("group.guild", "*%s* (`%s`)".formatted(targetName, targetId))
			.setEnforcer(adminMention)
			.build();
	}

	@NotNull
	public MessageEmbed groupMemberRenamedEmbed(DiscordLocale locale, long ownerId, String ownerIcon, int groupId, String oldName, String newName) {
		return groupLogBuilder(locale, ownerId, ownerIcon, groupId, newName)
			.setTitle("group.renamed")
			.addField("group.oldname", oldName)
			.build();
	}

	@NotNull
	public MessageEmbed groupOwnerRenamedEmbed(DiscordLocale locale, String adminMention, long ownerId, String ownerIcon, int groupId, String oldName, String newName) {
		return groupLogBuilder(locale, ownerId, ownerIcon, groupId, newName)
			.setTitle("group.renamed")
			.addField("group.oldname", oldName)
			.setEnforcer(adminMention)
			.build();
	}


	// Ticket
	@NotNull
	public MessageEmbed ticketCreatedEmbed(DiscordLocale locale, GuildChannel channel, User author) {
		return new LogEmbedBuilder(locale, GREEN_LIGHT)
			.setHeader("ticket.created")
			.setUser(author.getIdLong())
			.addField("ticket.ticket_name", channel.getName())
			.setFooter("Channel ID: "+channel.getId())
			.build();
	}

	@NotNull
	public MessageEmbed ticketClosedEmbed(DiscordLocale locale, GuildChannel channel, User userClosed, Long authorId, Long claimerId, String reasonClosed, @Nullable TicketTranscript transcript) {
		return new LogEmbedBuilder(locale, RED_LIGHT)
			.setHeader("ticket.closed_title")
			.setDescription(localized(locale, "ticket.closed_value")
				.replace("{name}", channel.getName())
				.replace("{created}", User.fromId(authorId).getAsMention())
				.replace("{closed}", Optional.ofNullable(userClosed).map(User::getAsMention).orElse("Auto"))
				.replace("{reason}", Optional.ofNullable(reasonClosed).orElse("-"))
				.replace("{claimed}", Optional.ofNullable(claimerId).map("<@%s>"::formatted).orElse(localized(locale, "ticket.unclaimed")))
			)
			.appendDescription(transcriptText(locale, transcript, false))
			.setFooter("Channel ID: "+channel.getId())
			.build();
	}

	@NotNull
	public MessageEmbed ticketRatedEmbed(DiscordLocale locale, User author, RatedTicket ticket, @Nullable String tagName, int rating) {
		return new LogEmbedBuilder(locale, rating >= 4 ? GREEN_LIGHT : rating == 3 ? AMBER_LIGHT : RED_LIGHT)
			.setHeaderIcon("ticket.rated_title", author.getEffectiveAvatarUrl(), author.getName())
			.setDescription("⭐".repeat(rating))
			.setUser(author.getIdLong())
			.addField("ticket.rated_staff", "<@%d>".formatted(ticket.staffId()))
			.addField("ticket.rated_ticket", "%s #%d".formatted(tagName == null ? "-" : tagName, ticket.ticketId()))
			.setId(author.getIdLong())
			.build();
	}

	@NotNull
	public MessageEmbed ticketClosedPmEmbed(DiscordLocale locale, GuildChannel channel, Instant timeClosed, User userClosed, String reasonClosed, @Nullable TicketTranscript transcript) {
		return new LogEmbedBuilder(locale, WHITE)
			.setDescription(localized(locale, "ticket.closed_pm")
				.replace("{guild}", channel.getGuild().getName())
				.replace("{closed}", Optional.ofNullable(userClosed).map(User::getEffectiveName).orElse("Auto"))
				.replace("{time}", formatTime(timeClosed, false))
				.replace("{reason}", reasonClosed)
			)
			.appendDescription(transcriptText(locale, transcript, true))
			.setFooter(channel.getName())
			.build();
	}

	/**
	 * @param fileNote mention the attached file, when there is no link
	 */
	private String transcriptText(DiscordLocale locale, @Nullable TicketTranscript transcript, boolean fileNote) {
		if (transcript == null) return "";
		if (transcript.url() != null) {
			String expires = transcript.expiresAt() == null ? ""
				: " " + localized(locale, "ticket.transcript_expires").replace("{time}", formatTime(transcript.expiresAt(), true));
			return "\n\n" + localized(locale, "ticket.transcript_link")
				.replace("{url}", transcript.url())
				.replace("{expires}", expires);
		}
		return fileNote ? "\n\n" + localized(locale, "ticket.transcript_file") : "";
	}


	// Custom Role
	@NotNull
	public MessageEmbed customRoleRequestedEmbed(DiscordLocale locale, long userId, String roleName,
	                                              String color1, @Nullable String color2, long requestId, boolean isEdit) {
		String headerKey = isEdit ? "bot.custom_role_edit_requested" : "bot.custom_role_requested";
		String colors = color2 != null ? "%s → %s".formatted(color1, color2) : color1;
		return new LogEmbedBuilder(locale, AMBER_LIGHT)
			.setHeader(headerKey, roleName)
			.setUser(userId)
			.addField("bot.custom_role_name", roleName)
			.addField("bot.custom_role_colors", colors)
			.setFooter("Request ID: %d | User ID: %d".formatted(requestId, userId))
			.build();
	}

	@NotNull
	public MessageEmbed customRoleAcceptedEmbed(DiscordLocale locale, long reviewerId, long userId,
	                                             String roleMention, boolean isEdit) {
		String headerKey = isEdit ? "bot.custom_role_edit_accepted" : "bot.custom_role_accepted";
		return new LogEmbedBuilder(locale, GREEN_LIGHT)
			.setHeader(headerKey, roleMention)
			.setUser(userId)
			.setEnforcer(reviewerId)
			.setId(userId)
			.build();
	}

	@NotNull
	public MessageEmbed customRoleRejectedEmbed(DiscordLocale locale, long reviewerId, long userId,
	                                             String roleName, String reason) {
		return new LogEmbedBuilder(locale, RED_LIGHT)
			.setHeader("bot.custom_role_rejected", roleName)
			.setUser(userId)
			.setEnforcer(reviewerId)
			.setReason(reason)
			.setId(userId)
			.build();
	}


	// Bot settings
	@NotNull
	public MessageEmbed accessAdded(DiscordLocale locale, User mod, User userTarget, Role roleTarget, String groupName) {
		String targetMention = userTarget!=null ? userTarget.getAsMention() : roleTarget.getAsMention();
		String targetId = userTarget!=null ? userTarget.getId() : roleTarget.getId();
		return new LogEmbedBuilder(locale, GREEN_DARK)
			.setHeaderIcon("bot.access_added", userTarget != null ? userTarget.getEffectiveAvatarUrl() : null)
			.addField("target", targetMention)
			.addField("bot.access_group", groupName)
			.setEnforcer(mod.getIdLong())
			.setId(targetId)
			.build();
	}

	@NotNull
	public MessageEmbed accessRemoved(DiscordLocale locale, User mod, User userTarget, Role roleTarget, String groupName) {
		String targetMention = userTarget!=null ? userTarget.getAsMention() : roleTarget.getAsMention();
		String targetId = userTarget!=null ? userTarget.getId() : roleTarget.getId();
		return new LogEmbedBuilder(locale, RED_DARK)
			.setHeaderIcon("bot.access_removed", userTarget != null ? userTarget.getEffectiveAvatarUrl() : null)
			.addField("target", targetMention)
			.addField("bot.access_group", groupName)
			.setEnforcer(mod.getIdLong())
			.setId(targetId)
			.build();
	}

	@NotNull
	public MessageEmbed accessGroupCreated(DiscordLocale locale, User mod, String groupName) {
		return new LogEmbedBuilder(locale, GREEN_DARK)
			.setHeader("bot.access_group_created", groupName)
			.setEnforcer(mod.getIdLong())
			.build();
	}

	@NotNull
	public MessageEmbed accessGroupDeleted(DiscordLocale locale, User mod, String groupName) {
		return new LogEmbedBuilder(locale, RED_DARK)
			.setHeader("bot.access_group_deleted", groupName)
			.setEnforcer(mod.getIdLong())
			.build();
	}

	@NotNull
	public MessageEmbed autopunishAdded(DiscordLocale locale, User mod, int strikeCount, String actions) {
		return new LogEmbedBuilder(locale, GREEN_DARK)
			.setHeader("bot.autopunish_added", strikeCount)
			.addField("bot.autopunish_actions", actions, false)
			.setEnforcer(mod.getIdLong())
			.build();
	}

	@NotNull
	public MessageEmbed autopunishRemoved(DiscordLocale locale, User mod, int strikeCount) {
		return new LogEmbedBuilder(locale, RED_DARK)
			.setHeader("bot.autopunish_removed", strikeCount)
			.setEnforcer(mod.getIdLong())
			.build();
	}

	@NotNull
	public MessageEmbed persistentRoleAdded(DiscordLocale locale, User mod, Role role) {
		return new LogEmbedBuilder(locale, GREEN_DARK)
			.setHeader("bot.persistent_added")
			.addField("role.role", role.getAsMention())
			.setEnforcer(mod.getIdLong())
			.setId(role.getId())
			.build();
	}

	@NotNull
	public MessageEmbed persistentRoleRemoved(DiscordLocale locale, User mod, Role role) {
		return new LogEmbedBuilder(locale, RED_DARK)
			.setHeader("bot.persistent_removed")
			.addField("role.role", role.getAsMention())
			.setEnforcer(mod.getIdLong())
			.setId(role.getId())
			.build();
	}

	@NotNull
	public MessageEmbed autoRoleAdded(DiscordLocale locale, User mod, Role trigger, Role secondary) {
		return new LogEmbedBuilder(locale, GREEN_DARK)
			.setHeader("bot.autorole_added")
			.addField("role.auto_trigger", trigger.getAsMention())
			.addField("bot.autorole_secondary", secondary.getAsMention())
			.setEnforcer(mod.getIdLong())
			.build();
	}

	@NotNull
	public MessageEmbed autoRoleRemoved(DiscordLocale locale, User mod, Role trigger, Role secondary) {
		return new LogEmbedBuilder(locale, RED_DARK)
			.setHeader("bot.autorole_removed")
			.addField("role.auto_trigger", trigger.getAsMention())
			.addField("bot.autorole_secondary", secondary.getAsMention())
			.setEnforcer(mod.getIdLong())
			.build();
	}

	@NotNull
	public MessageEmbed rankGroupCreated(DiscordLocale locale, User mod, String groupName) {
		return new LogEmbedBuilder(locale, GREEN_DARK)
			.setHeader("bot.rank_group_created", groupName)
			.setEnforcer(mod.getIdLong())
			.build();
	}

	@NotNull
	public MessageEmbed rankGroupDeleted(DiscordLocale locale, User mod, String groupName) {
		return new LogEmbedBuilder(locale, RED_DARK)
			.setHeader("bot.rank_group_deleted", groupName)
			.setEnforcer(mod.getIdLong())
			.build();
	}

	@NotNull
	public MessageEmbed rankRoleAdded(DiscordLocale locale, User mod, Role role, String groupName) {
		return new LogEmbedBuilder(locale, GREEN_DARK)
			.setHeader("bot.rank_role_added")
			.addField("role.role", role.getAsMention())
			.addField("bot.rank_group", groupName)
			.setEnforcer(mod.getIdLong())
			.setId(role.getId())
			.build();
	}

	@NotNull
	public MessageEmbed rankRoleRemoved(DiscordLocale locale, User mod, Role role, String groupName) {
		return new LogEmbedBuilder(locale, RED_DARK)
			.setHeader("bot.rank_role_removed")
			.addField("role.role", role.getAsMention())
			.addField("bot.rank_group", groupName)
			.setEnforcer(mod.getIdLong())
			.setId(role.getId())
			.build();
	}

	@NotNull
	public MessageEmbed managedRoleAdded(DiscordLocale locale, long modId, Role role, RoleType roleType) {
		return new LogEmbedBuilder(locale, GREEN_DARK)
			.setHeader("bot.managed_role_added")
			.addField("role.role", role.getAsMention())
			.addField("bot.managed_role_type", lu.getLocalized(locale, roleType.getPath()))
			.setEnforcer(modId)
			.setId(role.getId())
			.build();
	}

	@NotNull
	public MessageEmbed managedRoleUpdated(DiscordLocale locale, long modId, Role role) {
		return new LogEmbedBuilder(locale, AMBER_LIGHT)
			.setHeader("bot.managed_role_updated")
			.addField("role.role", role.getAsMention())
			.setEnforcer(modId)
			.setId(role.getId())
			.build();
	}

	@NotNull
	public MessageEmbed managedRoleRemoved(DiscordLocale locale, long modId, long roleId) {
		return new LogEmbedBuilder(locale, RED_DARK)
			.setHeader("bot.managed_role_removed")
			.addField("role.role", "<@&"+roleId+">")
			.setEnforcer(modId)
			.setId(String.valueOf(roleId))
			.build();
	}

	@NotNull
	public MessageEmbed levelRoleSet(DiscordLocale locale, User mod, int level, Role role, ExpType expType) {
		return new LogEmbedBuilder(locale, GREEN_DARK)
			.setHeader("bot.level_role_set")
			.addField("bot.level_value", String.valueOf(level))
			.addField("role.role", role.getAsMention())
			.addField("bot.level_exp_type", expType.name())
			.setEnforcer(mod.getIdLong())
			.setId(role.getId())
			.build();
	}

	@NotNull
	public MessageEmbed levelRoleRemoved(DiscordLocale locale, User mod, int level) {
		return new LogEmbedBuilder(locale, RED_DARK)
			.setHeader("bot.level_role_removed")
			.addField("bot.level_value", String.valueOf(level))
			.setEnforcer(mod.getIdLong())
			.build();
	}

	@NotNull
	public MessageEmbed verifyRoleSet(DiscordLocale locale, User mod, Role role) {
		return new LogEmbedBuilder(locale, AMBER_DARK)
			.setHeader("bot.verify_role_set")
			.addField("role.role", role.getAsMention())
			.setEnforcer(mod.getIdLong())
			.setId(role.getId())
			.build();
	}

	@NotNull
	public MessageEmbed verifyAdditionalSet(DiscordLocale locale, User mod, String roles) {
		return new LogEmbedBuilder(locale, AMBER_DARK)
			.setHeader("bot.verify_additional_set")
			.addField("role.roles", roles)
			.setEnforcer(mod.getIdLong())
			.build();
	}

	@NotNull
	public MessageEmbed verifyAdditionalCleared(DiscordLocale locale, User mod) {
		return new LogEmbedBuilder(locale, RED_DARK)
			.setHeader("bot.verify_additional_cleared")
			.setEnforcer(mod.getIdLong())
			.build();
	}

	@NotNull
	public MessageEmbed customRoleGranted(DiscordLocale locale, User mod, long targetId, long expiresAt) {
		return new LogEmbedBuilder(locale, GREEN_LIGHT)
			.setHeader("bot.custom_role_granted")
			.setUser(targetId)
			.addField("bot.custom_role_expires", expiresAt==0
				? lu.getLocalized(locale, "misc.permanently")
				: TimeFormat.DATE_TIME_SHORT.format(Instant.ofEpochSecond(expiresAt)))
			.setEnforcer(mod.getIdLong())
			.setId(targetId)
			.build();
	}

	@NotNull
	public MessageEmbed customRoleRevoked(DiscordLocale locale, User mod, long targetId) {
		return new LogEmbedBuilder(locale, RED_LIGHT)
			.setHeader("bot.custom_role_revoked")
			.setUser(targetId)
			.setEnforcer(mod.getIdLong())
			.setId(targetId)
			.build();
	}

	@NotNull
	public MessageEmbed moduleEnabled(DiscordLocale locale, User mod, CmdModule module) {
		return new LogEmbedBuilder(locale, GREEN_DARK)
			.setHeader("bot.module_enabled")
			.addField("bot.module", lu.getLocalized(locale, module.getPath()))
			.setEnforcer(mod.getIdLong())
			.build();
	}

	@NotNull
	public MessageEmbed moduleDisabled(DiscordLocale locale, User mod, CmdModule module) {
		return new LogEmbedBuilder(locale, RED_DARK)
			.setHeader("bot.module_disabled")
			.addField("bot.module", lu.getLocalized(locale, module.getPath()))
			.setEnforcer(mod.getIdLong())
			.build();
	}


	//  Channel
	@NotNull
	public MessageEmbed channelCreated(DiscordLocale locale, long channelId, String channelName, Collection<AuditLogChange> changes, long userId) {
		return new LogEmbedBuilder(locale, GREEN_LIGHT)
			.setHeader(LogEvent.CHANNEL_CREATE, channelName)
			.setDescription("<#"+channelId+">\n\n")
			.appendDescription(changesText(locale, changes))
			.setEnforcer(userId)
			.setFooter("Channel ID: %s\nUser ID: %s".formatted(channelId, userId))
			.build();
	}

	@NotNull
	public MessageEmbed channelUpdate(DiscordLocale locale, long channelId, String channelName, Collection<AuditLogChange> changes, long userId) {
		return new LogEmbedBuilder(locale, AMBER_LIGHT)
			.setHeader(LogEvent.CHANNEL_UPDATE, channelName)
			.setDescription("<#"+channelId+">\n\n")
			.appendDescription(changesText(locale, changes))
			.setEnforcer(userId)
			.setFooter("Channel ID: %s\nUser ID: %s".formatted(channelId, userId))
			.build();
	}

	@NotNull
	public MessageEmbed channelDeleted(DiscordLocale locale, long channelId, String channelName, Collection<AuditLogChange> changes, long userId, String reason) {
		return new LogEmbedBuilder(locale, RED_LIGHT)
			.setHeader(LogEvent.CHANNEL_DELETE, channelName)
			.setDescription(changesText(locale, changes))
			.setReasonNull(reason)
			.setEnforcer(userId)
			.setFooter("Channel ID: %s\nUser ID: %s".formatted(channelId, userId))
			.build();
	}

	@NotNull
	public MessageEmbed overrideCreate(DiscordLocale locale, long channelId, AuditLogEntry entry, long userId) {
		return new LogEmbedBuilder(locale, GREEN_LIGHT)
			.setHeader(LogEvent.CHANNEL_OVERRIDE_CREATE)
			.setDescription("<#"+channelId+">\n\n")
			.appendDescription(permissionOverrides(locale, entry))
			.setEnforcer(userId)
			.setFooter("Channel ID: %s\nMod ID: %s".formatted(channelId, userId))
			.build();
	}

	@NotNull
	public MessageEmbed overrideUpdate(DiscordLocale locale, long channelId, AuditLogEntry entry, long userId, String guildId) {
		var option = entry.getOption(AuditLogOption.ID); assert option != null;
		String id = option.toString();

		String text;
		if (id.equals(guildId))
			text = "@everyone";
		else {
			option = entry.getOption(AuditLogOption.TYPE); assert option != null;
			text = "%s%s>".formatted(option.toString().equals("0") ? "Role <@&" : "Member <@", id);
		}
		
		return new LogEmbedBuilder(locale, AMBER_LIGHT)
			.setHeader(LogEvent.CHANNEL_OVERRIDE_UPDATE)
			.setDescription("<#%s>\n\n> %s\n\n".formatted(channelId, text))
			.appendDescription(permissionOverrides(locale, entry))
			.setEnforcer(userId)
			.setFooter("Channel ID: %s\nMod ID: %s".formatted(channelId, userId))
			.build();
	}

	@NotNull
	public MessageEmbed overrideDelete(DiscordLocale locale, long channelId, AuditLogEntry entry, long userId) {
		return new LogEmbedBuilder(locale, RED_LIGHT)
			.setHeader(LogEvent.CHANNEL_OVERRIDE_DELETE)
			.setDescription("<#"+channelId+">\n\n")
			.appendDescription(permissionOverrides(locale, entry))
			.setEnforcer(userId)
			.setFooter("Channel ID: %s\nMod ID: %s".formatted(channelId, userId))
			.build();
	}

	//  Role
	@NotNull
	public MessageEmbed roleCreated(DiscordLocale locale, long roleId, String roleName, Collection<AuditLogChange> changes, Map<String, String> media, long userId, String reason) {
		return new LogEmbedBuilder(locale, GREEN_LIGHT)
			.setHeader(LogEvent.ROLE_CREATE, roleName)
			.setDescription("<@&"+roleId+">\n")
			.appendDescription(changesText(locale, changes, media))
			.setReasonNull(reason)
			.setEnforcer(userId)
			.setFooter("Role ID: %s\nUser ID: %s".formatted(roleId, userId))
			.build();
	}

	@NotNull
	public MessageEmbed roleDeleted(DiscordLocale locale, long roleId, String roleName, Collection<AuditLogChange> changes, Map<String, String> media, long userId, String reason) {
		return new LogEmbedBuilder(locale, RED_LIGHT)
			.setHeader(LogEvent.ROLE_DELETE, roleName)
			.setDescription(changesText(locale, changes, media))
			.setReasonNull(reason)
			.setEnforcer(userId)
			.setFooter("Role ID: %s\nUser ID: %s".formatted(roleId, userId))
			.build();
	}

	@NotNull
	public MessageEmbed roleUpdate(DiscordLocale locale, long roleId, String roleName, Collection<AuditLogChange> changes, Map<String, String> media, long userId) {
		return new LogEmbedBuilder(locale, AMBER_LIGHT)
			.setHeader(LogEvent.ROLE_UPDATE, roleName)
			.setDescription("<@&"+roleId+">\n")
			.appendDescription(changesText(locale, changes, media))
			.setEnforcer(userId)
			.setFooter("Role ID: %s\nUser ID: %s".formatted(roleId, userId))
			.build();
	}

	//  Server
	@NotNull
	public MessageEmbed guildUpdate(DiscordLocale locale, long guildId, String guildName, Collection<AuditLogChange> changes, Map<String, String> media, long userId) {
		return new LogEmbedBuilder(locale, AMBER_LIGHT)
			.setHeader(LogEvent.GUILD_UPDATE, guildName)
			.setDescription(changesText(locale, changes, media).replace("{guild}", String.valueOf(guildId)))
			.setEnforcer(userId)
			.setFooter("Server ID: %s\nUser ID: %s".formatted(guildId, userId))
			.build();
	}

	@NotNull
	public MessageEmbed emojiCreate(DiscordLocale locale, long emojiId, Collection<AuditLogChange> changes, long userId) {
		return new LogEmbedBuilder(locale, GREEN_LIGHT)
			.setHeader(LogEvent.EMOJI_CREATE)
			.setDescription(changesText(locale, changes))
			.setEnforcer(userId)
			.setFooter("Emoji ID: %s\nUser ID: %s".formatted(emojiId, userId))
			.build();
	}

	@NotNull
	public MessageEmbed emojiUpdate(DiscordLocale locale, long emojiId, Collection<AuditLogChange> changes, long userId) {
		return new LogEmbedBuilder(locale, AMBER_LIGHT)
			.setHeader(LogEvent.EMOJI_UPDATE)
			.setDescription(changesText(locale, changes))
			.setEnforcer(userId)
			.setFooter("Emoji ID: %s\nUser ID: %s".formatted(emojiId, userId))
			.build();
	}

	@NotNull
	public MessageEmbed emojiDelete(DiscordLocale locale, long emojiId, Collection<AuditLogChange> changes, @Nullable String mediaUrl, long userId) {
		return new LogEmbedBuilder(locale, RED_LIGHT)
			.setHeader(LogEvent.EMOJI_DELETE)
			.setDescription(changesText(locale, changes))
			.appendDescription(mediaUrl == null ? "" : "[Image](%s)".formatted(mediaUrl))
			.setThumbnail(mediaUrl)
			.setEnforcer(userId)
			.setFooter("Emoji ID: %s\nUser ID: %s".formatted(emojiId, userId))
			.build();
	}

	@NotNull
	public MessageEmbed stickerCreate(DiscordLocale locale, long stickerId, Collection<AuditLogChange> changes, long userId) {
		return new LogEmbedBuilder(locale, GREEN_LIGHT)
			.setHeader(LogEvent.STICKER_CREATE)
			.setDescription(changesText(locale, changes))
			.setEnforcer(userId)
			.setFooter("Sticker ID: %s\nUser ID: %s".formatted(stickerId, userId))
			.build();
	}

	@NotNull
	public MessageEmbed stickerUpdate(DiscordLocale locale, long stickerId, Collection<AuditLogChange> changes, long userId) {
		return new LogEmbedBuilder(locale, AMBER_LIGHT)
			.setHeader(LogEvent.STICKER_UPDATE)
			.setDescription(changesText(locale, changes))
			.setEnforcer(userId)
			.setFooter("Sticker ID: %s\nUser ID: %s".formatted(stickerId, userId))
			.build();
	}

	@NotNull
	public MessageEmbed stickerDelete(DiscordLocale locale, long stickerId, Collection<AuditLogChange> changes, @Nullable String mediaUrl, long userId) {
		return new LogEmbedBuilder(locale, RED_LIGHT)
			.setHeader(LogEvent.STICKER_DELETE)
			.setDescription(changesText(locale, changes))
			.appendDescription(mediaUrl == null ? "" : "[Image](%s)".formatted(mediaUrl))
			.setThumbnail(mediaUrl)
			.setEnforcer(userId)
			.setFooter("Sticker ID: %s\nUser ID: %s".formatted(stickerId, userId))
			.build();
	}

	//  Member
	@NotNull
	public MessageEmbed memberNickUpdate(DiscordLocale locale, User user, String oldNick, String newNick) {
		return new LogEmbedBuilder(locale, DEFAULT)
			.setHeaderIcon(LogEvent.MEMBER_NICK_CHANGE, user.getEffectiveAvatarUrl(), user.getName())
			.setDescription("**Nickname**: "+(oldNick==null?"*none*":"||`"+oldNick+"`||")+" -> "+(newNick==null?"*none*":"`"+newNick+"`"))
			.setId(user.getId())
			.build();
	}

	@NotNull
	public MessageEmbed rolesChange(DiscordLocale locale, long userId, Collection<AuditLogChange> changes, long modId) {
		return new LogEmbedBuilder(locale, DEFAULT)
			.setHeader(LogEvent.MEMBER_ROLE_CHANGE)
			.setDescription("<@"+userId+">\n")
			.appendDescription(changesText(locale, changes))
			.setEnforcer(modId)
			.setFooter("User ID: %s\nEnforcer ID: %s".formatted(userId, modId))
			.build();
	}

	@NotNull
	public MessageEmbed memberJoin(DiscordLocale locale, Member member, @Nullable InviteInfo invite) {
		LogEmbedBuilder builder = new LogEmbedBuilder(locale, GREEN_LIGHT)
			.setHeaderIcon(LogEvent.MEMBER_JOIN, member.getEffectiveAvatarUrl(), member.getUser().getName())
			.setDescription("<@%s>".formatted(member.getId()))
			.setId(member.getId());
		if (invite != null) {
			builder.addField("member.invite", inviteValue(locale, invite));
			// Only a matched invite has an author; the vanity URL has none
			if (invite.source() == InviteInfo.Source.INVITE) {
				builder.addField("member.invite_by", invite.inviterId() == null ? "-" : "<@%s>".formatted(invite.inviterId()));
			}
			if (invite.uses() >= 0) {
				builder.addField("member.invite_uses", "%d / %s".formatted(
					invite.uses(), invite.maxUses() > 0 ? String.valueOf(invite.maxUses()) : "∞"
				));
			}
		}
		return builder.build();
	}

	@NotNull
	private String inviteValue(DiscordLocale locale, InviteInfo invite) {
		return switch (invite.source()) {
			case INVITE -> invite.channelId() == null
				? "`%s`".formatted(invite.code())
				: "`%s`\n<#%d>".formatted(invite.code(), invite.channelId());
			case VANITY -> "%s (`%s`)".formatted(localized(locale, "member.invite_vanity"), invite.code());
			case WIDGET_OR_DISCOVERY -> localized(locale, "member.invite_direct");
			case UNAVAILABLE -> localized(locale, "member.invite_unavailable");
			case AMBIGUOUS, NOT_CACHED -> localized(locale, "member.invite_unknown");
		};
	}

	@NotNull
	public MessageEmbed memberLeave(DiscordLocale locale, Member cachedMember, User user, List<Role> roles) {
		LogEmbedBuilder builder = new LogEmbedBuilder(locale, RED_LIGHT)
			.setHeaderIcon(LogEvent.MEMBER_LEAVE, user.getEffectiveAvatarUrl(), user.getName())
			.setDescription("<@%s>".formatted(user.getId()))
			.setId(user.getId());
		if (!roles.isEmpty()) {
			String text = roles.stream()
				.map(Role::getName)
				.collect(Collectors.joining(", "));
			builder.addField("member.roles", MessageUtil.limitString(text, 1024));
		}
		if (cachedMember != null) {
			builder.addField("member.joined_at", formatTime(cachedMember.getTimeJoined(), false));
		}
		return builder.build();
	}

	//  Message
	@Nullable
	public MessageEmbed messageUpdate(DiscordLocale locale, Member member, long channelId, long messageId, @NotNull MessageData oldData, @NotNull MessageData newData, @Nullable MessageData.DiffData diff) {
		// If it had no attachment
		if ((!oldData.hasAttachment() || newData.hasAttachment()) && diff == null) return null;

		LogEmbedBuilder builder = new LogEmbedBuilder(locale, AMBER_LIGHT)
			.setHeader(LogEvent.MESSAGE_UPDATE)
			.setDescription("[View Message](https://discord.com/channels/%s/%s/%s)\n".formatted(member.getGuild().getId(), channelId, messageId))
			.addField("message.author", "<@%s>".formatted(newData.getAuthorId()))
			.addField("message.channel", "<#%s>".formatted(channelId))
			.setFooter("Message ID: %s\nUser ID: %s".formatted(messageId, newData.getAuthorId()));

		if (oldData.hasAttachment() && !newData.hasAttachment()) {
			builder.appendDescription("Removed Attachment.\n\n");
		}
		if (diff != null) {
			builder.appendDescription("**"+localized(locale, "message.content")+"**: ```diff\n")
				.appendDescription(MessageUtil.limitString(diff.content(), 1400))
				.appendDescription("\n```");
		}

		return builder.build();
	}

	@NotNull
	public MessageEmbed messageDelete(DiscordLocale locale, long channelId, long messageId, MessageData data, Long modId) {
		LogEmbedBuilder builder = new LogEmbedBuilder(locale, RED_LIGHT)
			.setHeader(LogEvent.MESSAGE_DELETE);
		if (data == null) {
			builder.setFooter("Message ID: %s".formatted(messageId));
		} else {
			if (data.hasAttachment()) {
				builder.appendDescription("[Attachment removed]\n");
			}
			if (!data.getContent().isBlank()) {
				builder.appendDescription("**"+localized(locale, "message.content")+"**: \n")
					.appendDescription(MessageUtil.limitString(data.getContentEscaped(), 1000));
			}
			builder.addField("message.author", "<@%s>".formatted(data.getAuthorId()))
				.setFooter("Message ID: %s\nUser ID: %s".formatted(messageId, data.getAuthorId()));
		}
		builder.addField("message.channel", "<#%s>".formatted(channelId));
		if (modId != null) {
			builder.setMod(modId);
		}
		return builder.build();
	}

	@NotNull
	public MessageEmbed messageBulkDelete(DiscordLocale locale, long channelId, String count, Long modId) {
		LogEmbedBuilder builder = new LogEmbedBuilder(locale, RED_DARK)
			.setHeader(LogEvent.MESSAGE_BULK_DELETE)
			.addField("message.channel", "<#%s>".formatted(channelId))
			.addField("message.count", count)
			.setFooter("Channel ID: %s".formatted(channelId));
		if (modId != null) {
			builder.setMod(modId);
		}
		return builder.build();
	}

	//  Voice
	@NotNull
	public MessageEmbed voiceMute(DiscordLocale locale, long userId, String userName, String userIcon, boolean isMuted, Long modId) {
		LogEmbedBuilder builder = new LogEmbedBuilder(locale, AMBER_LIGHT)
			.setHeaderIcon(LogEvent.VC_CHANGE, userIcon, userName)
			.setDescription("**"+localized(locale, "voice.mute")+"**: "+(isMuted?Constants.SUCCESS:Constants.FAILURE))
			.setFooter("User ID: %s".formatted(userId));
		if (modId != null) {
			builder.setMod(modId);
		}
		return builder.build();
	}

	@NotNull
	public MessageEmbed voiceDeafen(DiscordLocale locale, long userId, String userName, String userIcon, boolean isDeafen, Long modId) {
		LogEmbedBuilder builder = new LogEmbedBuilder(locale, AMBER_LIGHT)
			.setHeaderIcon(LogEvent.VC_CHANGE, userIcon, userName)
			.setDescription("**"+localized(locale, "voice.deaf")+"**: "+(isDeafen?Constants.SUCCESS:Constants.FAILURE))
			.setFooter("User ID: %s".formatted(userId));
		if (modId != null) {
			builder.setMod(modId);
		}
		return builder.build();
	}

	//  Level
	@NotNull
	public MessageEmbed levelUp(DiscordLocale locale, Member member, int level, ExpType expType) {
		return new LogEmbedBuilder(locale, GREEN_DARK)
			.setHeaderIcon(LogEvent.LEVEL_UP, member.getEffectiveAvatarUrl(), member.getUser().getName())
			.setDescription(lu.getLocalizedRandom(locale, "logger.level.msg_random")
				.replace("{user}", "<@!%s>".formatted(member.getIdLong()))
				.replace("{level}", String.valueOf(level))
				.replace("{type}", expType.equals(ExpType.TEXT) ? "\uD83D\uDCAC" : "\uD83C\uDF99️")
			)
			.build();
	}


	// TOOLS
	private String changesText(DiscordLocale locale, Collection<AuditLogChange> changes) {
		return changesText(locale, changes, Map.of());
	}

	/**
	 * @param media Image hash -> link to serve for it (see {@link GuildLogger}).
	 */
	private String changesText(DiscordLocale locale, Collection<AuditLogChange> changes, Map<String, String> media) {
		StringBuilder builder = new StringBuilder();
		for (AuditLogChange change : changes) {
			String key = change.getKey();
			switch (key) {
				case "$add" -> {
					String text = lu.getLocalized(locale, "logger.keys.add_roles");
					builder.append("**").append(text).append("**: ").append(formatValue(key, change.getNewValue(), media)).append("\n");
					continue;
				}
				case "$remove" -> {
					String text = lu.getLocalized(locale, "logger.keys.remove_roles");
					builder.append("**").append(text).append("**: ").append(formatValue(key, change.getNewValue(), media)).append("\n");
					continue;
				}
				case "permissions" -> {
					builder.append(parseRolePermissions(locale, change));
					continue;
				}
				case "permission_overwrites" -> {
					builder.append(parseChannelOverrides(change));
					continue;
				}
				default -> {}
			}
			String text = lu.getLocalizedNullable(locale, "logger.keys."+key);
			if (text == null) {
				//LOG.info("Missing audit log change key: {}", key);
				continue;
			}
			Object oldValue = change.getOldValue();
			Object newValue = change.getNewValue();
			if (oldValue == null) {
				// Created
				builder.append("➕ **").append(text).append("**: ").append(formatValue(key, newValue, media));
			} else if (newValue == null || newValue.toString().isBlank()) {
				// Deleted
				builder.append("➖ **").append(text).append("**: ").append(formatValue(key, oldValue, media));
			} else {
				// Changed
				builder.append("**").append(text).append("**: ||").append(formatValue(key, oldValue, media)).append("|| -> ").append(formatValue(key, newValue, media));
			}
			builder.append("\n");
		}
		if (builder.isEmpty()) return "";
		return MessageUtil.limitString(builder.toString(), 3800);
	}

	private final String guildIconLink = "[Image](https://cdn.discordapp.com/icons/{guild}/%s.png)";
	private final String guildSplashLink = "[Image](https://cdn.discordapp.com/splashes/{guild}/%s.png)";

	private String formatValue(String key, @Nullable Object object, Map<String, String> media) {
		if (object == null) return "";
		switch (object) {
			case Boolean value -> {
				return value ? Constants.SUCCESS : Constants.FAILURE;
			}
			case String value -> {
				if (value.isEmpty()) return Constants.NONE;
				if (key.endsWith("_hash") && media.containsKey(value)) return "[Image](%s)".formatted(media.get(value));
				return switch (key) {
					case "afk_channel_id", "system_channel_id", "rules_channel_id", "public_updates_channel_id" ->
						"<#" + value + ">";
					case "owner_id" -> "<@" + value + ">";
					case "icon_hash" -> guildIconLink.formatted(value);
					case "splash_hash" -> guildSplashLink.formatted(value);
					case "communication_disabled_until" -> formatTime(Instant.parse(value), false);
					default -> "`" + MessageUtil.limitString(value, 1024) + "`";
				};
			}
			case Integer value -> {
				return switch (key) {
					case "type" -> formatType(ChannelType.fromId(value));
					case "color" -> "`#%06x`".formatted(value & 0xFFFFFF);
					case "explicit_content_filter" -> formatType(ExplicitContentLevel.fromKey(value));
					case "mfa_level" -> formatType(MFALevel.fromKey(value));
					case "default_message_notifications" -> formatType(NotificationLevel.fromKey(value));
					default -> String.valueOf(value);
				};
			}
			case List<?> values -> {
				if (values.isEmpty()) return "";
				if (values.getFirst() instanceof HashMap) {
					// TODO not sure what this formats
					return values.stream()
						.map(v -> (String) JsonPath.read(v, "$.id"))
						.collect(Collectors.joining(">, <@&", "<@&", ">"));
				} else {
					return values.stream()
						.map(String::valueOf)
						.collect(Collectors.joining(", "));
				}
			}
			case Map<?, ?> values -> {
				if (values.isEmpty()) return "";
				// role colors
				if (key.equals("colors")) {
					if (values.get("tertiary_color") != null) {
						// holographic
						return "holographic";
					} else if (values.get("secondary_color") != null) {
						// gradient
						return "`#%06x`-`#%06x`".formatted((int) values.get("primary_color") & 0xFFFFFF, (int) values.get("secondary_color") & 0xFFFFFF);
					} else if (values.get("primary_color").equals(0)) {
						// transparent
						return "none";
					} else {
						// one color
						return "`#%06x`".formatted((int) values.get("primary_color") & 0xFFFFFF);
					}
				} else {
					return "";
				}
			}
			default -> {
				return "`%s`".formatted(object);
			}
		}
	}

	private <T extends Enum<T>> String formatType(Enum<T> value) {
		return MessageUtil.formatKey(value.name());
	}

	private String parseChannelOverrides(AuditLogChange change) {
		List<?> values = change.getNewValue();
		if (values == null || values.isEmpty()) return "";

		StringBuilder builder = new StringBuilder();
		values.forEach(v -> {
			long permsLong = castLong(JsonPath.read(v, "$.allow"));
			if (permsLong == 0) return;
			EnumSet<Permission> perms = Permission.getPermissions(permsLong);

			String id = JsonPath.read(v, "$.id");
			int type = JsonPath.read(v, "$.type");
			//buffer.append("> <@%s%s> (%<s)\n".formatted(type==0?"&":"", id))
			builder.append("> %s%s>\n".formatted(type == 0 ? "Role <@&" : "Member <@", id))
				.append("Permissions: `")
				.append(perms.stream().map(Permission::getName).collect(Collectors.joining(", ")))
				.append("`\n");
		});
		return builder.toString();
	}

	private String parseRolePermissions(DiscordLocale locale, AuditLogChange change) {
		Pair<EnumSet<Permission>, EnumSet<Permission>> changes = getChangedPerms(change);
		if (changes == null) return "";

		StringBuffer buffer = new StringBuffer();
		if (!changes.getRight().isEmpty()) {
			buffer.append("**").append(lu.getLocalized(locale, "logger.keys.add_permissions")).append("**: ```\n");
			changes.getRight().forEach(perm -> buffer.append(perm.getName()).append("\n"));
			buffer.append("```\n");
		}
		if (!changes.getLeft().isEmpty()) {
			buffer.append("**").append(lu.getLocalized(locale, "logger.keys.remove_permissions")).append("**: ```\n");
			changes.getLeft().forEach(perm -> buffer.append(perm.getName()).append("\n"));
			buffer.append("```\n");
		}
		return buffer.append("\n").toString();
	}

	private String permissionOverrides(DiscordLocale locale, AuditLogEntry entry) {
		switch (entry.getType()) {
			case CHANNEL_OVERRIDE_CREATE -> {
				StringBuilder builder = new StringBuilder();

				var change = entry.getChangeByKey("id"); assert change != null;
				String id = change.getNewValue();

				change = entry.getChangeByKey("type"); assert change != null;
				int type = Objects.requireNonNull(change.getNewValue());

				builder.append("> %s%s>\n".formatted(type==0?"Role <@&":"Member <@", id));

				change = entry.getChangeByKey("allow"); assert change != null;
				var t = change.getNewValue();
				long permsLong = Long.parseLong(String.valueOf(t));
				if (permsLong != 0) {
					EnumSet<Permission> perms = Permission.getPermissions(permsLong);
					builder.append(lu.getLocalized(locale, "logger.keys.allow")).append(": `");
					builder.append(perms.stream().map(Permission::getName).collect(Collectors.joining(", ")));
					builder.append("`\n");
				}

				change = entry.getChangeByKey("deny"); assert change != null;
				t = change.getNewValue();
				permsLong = Long.parseLong(String.valueOf(t));
				if (permsLong != 0) {
					EnumSet<Permission> perms = Permission.getPermissions(permsLong);
					builder.append(lu.getLocalized(locale, "logger.keys.deny")).append(": `");
					builder.append(perms.stream().map(Permission::getName).collect(Collectors.joining(", ")));
					builder.append("`\n");
				}

				return builder.toString();
			}
			case CHANNEL_OVERRIDE_DELETE -> {
				StringBuilder builder = new StringBuilder();

				var change = entry.getChangeByKey("id"); assert change != null;
				String id = change.getOldValue();

				change = entry.getChangeByKey("type"); assert change != null;
				int type = Objects.requireNonNull(change.getOldValue());
				builder.append("> %s%s>\n".formatted(type==0?"Role <@&":"Member <@", id));

				change = entry.getChangeByKey("allow"); assert change != null;
				var t = change.getOldValue();
				long permsLong = Long.parseLong(String.valueOf(t));
				if (permsLong != 0) {
					EnumSet<Permission> perms = Permission.getPermissions(permsLong);
					builder.append(lu.getLocalized(locale, "logger.keys.allow")).append(": `");
					builder.append(perms.stream().map(Permission::getName).collect(Collectors.joining(", ")));
					builder.append("`\n");
				}
				change = entry.getChangeByKey("deny"); assert change != null;
				t = change.getOldValue();
				permsLong = Long.parseLong(String.valueOf(t));
				if (permsLong != 0) {
					EnumSet<Permission> perms = Permission.getPermissions(permsLong);
					builder.append(lu.getLocalized(locale, "logger.keys.deny")).append(": `");
					builder.append(perms.stream().map(Permission::getName).collect(Collectors.joining(", ")));
					builder.append("`\n");
				}

				return builder.toString();
			}
			case CHANNEL_OVERRIDE_UPDATE -> {
				StringBuffer buffer = new StringBuffer();
				Pair<EnumSet<Permission>, EnumSet<Permission>> changes = getChangedPerms(entry.getChangeByKey("allow"));
				if (changes != null) {
					buffer.append("**").append(lu.getLocalized(locale, "logger.keys.allow")).append("**: ```\n");
					changes.getLeft().forEach(perm -> buffer.append("➖ ").append(perm.getName()).append("\n"));
					changes.getRight().forEach(perm -> buffer.append("➕ ").append(perm.getName()).append("\n"));
					buffer.append("```\n");
				}
				
				changes = getChangedPerms(entry.getChangeByKey("deny"));
				if (changes != null) {
					buffer.append("**").append(lu.getLocalized(locale, "logger.keys.deny")).append("**: ```\n");
					changes.getLeft().forEach(perm -> buffer.append("➖ ").append(perm.getName()).append("\n"));
					changes.getRight().forEach(perm -> buffer.append("➕ ").append(perm.getName()).append("\n"));
					buffer.append("```\n");
				}

				return buffer.toString();
			}
			default -> {
				return "";
			}
		}
	}

	// removed - added
	@Nullable
	private Pair<EnumSet<Permission>, EnumSet<Permission>> getChangedPerms(AuditLogChange change) {
		if (change == null) return null;
		if (change.getOldValue() == null | change.getNewValue() == null) return null;
		EnumSet<Permission> oldPerms = Permission.getPermissions(castLong(change.getOldValue()));
		EnumSet<Permission> newPerms = Permission.getPermissions(castLong(change.getNewValue()));

		EnumSet<Permission> addedPerms = EnumSet.copyOf(newPerms); 
		addedPerms.removeAll(oldPerms);
		EnumSet<Permission> removedPerms = EnumSet.copyOf(oldPerms);
		removedPerms.removeAll(newPerms);
		if (addedPerms.isEmpty() && removedPerms.isEmpty()) return null;
		return Pair.of(removedPerms, addedPerms);

	}

}
