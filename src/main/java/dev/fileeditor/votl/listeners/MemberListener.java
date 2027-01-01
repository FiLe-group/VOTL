package dev.fileeditor.votl.listeners;

import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import ch.qos.logback.classic.Logger;
import dev.fileeditor.votl.App;
import dev.fileeditor.votl.objects.CaseType;
import dev.fileeditor.votl.objects.logs.LogType;
import dev.fileeditor.votl.utils.database.DBUtil;
import dev.fileeditor.votl.utils.invite.InviteInfo;

import dev.fileeditor.votl.utils.database.managers.CaseManager;
import net.dv8tion.jda.api.audit.ActionType;
import net.dv8tion.jda.api.audit.AuditLogEntry;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.events.guild.member.GuildMemberJoinEvent;
import net.dv8tion.jda.api.events.guild.member.GuildMemberRemoveEvent;
import net.dv8tion.jda.api.events.guild.member.GuildMemberRoleAddEvent;
import net.dv8tion.jda.api.events.guild.member.GuildMemberRoleRemoveEvent;
import net.dv8tion.jda.api.events.guild.member.update.GuildMemberUpdateBoostTimeEvent;
import net.dv8tion.jda.api.events.guild.member.update.GuildMemberUpdateNicknameEvent;
import net.dv8tion.jda.api.exceptions.ErrorHandler;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.requests.ErrorResponse;
import org.jetbrains.annotations.NotNull;
import org.slf4j.LoggerFactory;

public class MemberListener extends ListenerAdapter {

	/** Cap on how long a join log waits for the invite lookup before going out without it. */
	private static final long INVITE_RESOLVE_TIMEOUT_SEC = 3;

	private final Logger log = (Logger) LoggerFactory.getLogger(MemberListener.class);

	private final App bot;
	private final DBUtil db;

	public MemberListener(App bot) {
		this.bot = bot;
		this.db = bot.getDBUtil();
	}
	
	@Override
	public void onGuildMemberJoin(@NotNull GuildMemberJoinEvent event) {
		// Log
		if (db.getLogSettings(event.getGuild()).enabled(LogType.MEMBER)) {
			// Bots are added through OAuth and never consume an invite, so don't spend a request on them
			if (db.getGuildSettings(event.getGuild()).isInviteTrackerEnabled() && !event.getUser().isBot()) {
				bot.getInviteTracker().resolve(event.getGuild())
					.completeOnTimeout(InviteInfo.of(InviteInfo.Source.UNAVAILABLE), INVITE_RESOLVE_TIMEOUT_SEC, TimeUnit.SECONDS)
					.thenAccept(invite -> bot.getGuildLogger().member.onJoined(event.getMember(), invite));
			} else {
				bot.getGuildLogger().member.onJoined(event.getMember());
			}
		}

		long userId = event.getUser().getIdLong();
		Guild guild = event.getGuild();
		long guildId = guild.getIdLong();
		// Check for persistent role
		try {
			List<Role> roles = new ArrayList<>();
			for (Long roleId : db.persistent.getUserRoles(guildId, userId)) {
				Role role = guild.getRoleById(roleId);
				if (role == null) {
					// Role is deleted
					db.persistent.removeRole(guildId, roleId);
					continue;
				}
				roles.add(role);
			}
			if (!roles.isEmpty()) {
				List<Role> newRoles = new ArrayList<>(event.getMember().getRoles());
				newRoles.addAll(roles);
				guild.modifyMemberRoles(event.getMember(), newRoles).queueAfter(3, TimeUnit.SECONDS, null, new ErrorHandler().ignore(ErrorResponse.UNKNOWN_MEMBER));
			}
		} catch (Exception e) {
			log.warn("Failed to assign persistent roles for {} @ {}\n{}", userId, guildId, e.getMessage());
		}

		// Restore game channel bans, the override is gone together with the member
		for (long channelId : db.games.getBannedChannels(guildId, userId)) {
			GuildChannel gameChannel = guild.getChannelById(GuildChannel.class, channelId);
			if (gameChannel != null) bot.getStrikeUtil().applyGameBan(gameChannel, event.getMember());
		}

		// Check for active mute - then give timeout
		CaseManager.CaseData caseData = db.cases.getMemberActive(userId, guildId, CaseType.MUTE);
		if (caseData != null) {
			Instant timeEnd = caseData.getTimeEnd();
			if (timeEnd != null && timeEnd.isAfter(Instant.now())) {
				event.getMember().timeoutUntil(timeEnd)
					.reason("Active mute (#%s): %s".formatted(caseData.getLocalId(), caseData.getReason()))
					.queue(null, new ErrorHandler().ignore(ErrorResponse.UNKNOWN_MEMBER));
			}
		}
	}
	
	@Override
	public void onGuildMemberRemove(@NotNull GuildMemberRemoveEvent event) {
		// Log
		if (db.getLogSettings(event.getGuild()).enabled(LogType.MEMBER)) {
			event.getGuild()
				.retrieveAuditLogs()
				.type(ActionType.KICK)
				.limit(1)
				.queue(list -> {
					if (!list.isEmpty()) {
						AuditLogEntry entry = list.getFirst();
						if (entry.getUserIdLong() != event.getJDA().getSelfUser().getIdLong()
							&& entry.getTargetIdLong() == event.getUser().getIdLong()
							&& entry.getTimeCreated().isAfter(OffsetDateTime.now().minusSeconds(15))
						) {
							bot.getGuildLogger().mod.onUserKick(entry, event.getUser());
						}
					}
					bot.getGuildLogger().member.onLeft(event.getGuild(), event.getMember(), event.getUser());
				},
				failure -> {
					log.warn("Unable to retrieve audit log for member kick.", failure);
					bot.getGuildLogger().member.onLeft(event.getGuild(), event.getMember(), event.getUser());
				});
		}

		long guildId = event.getGuild().getIdLong();
		long userId = event.getUser().getIdLong();
		// Add persistent roles
		if (event.getMember() != null) {
			try {
				List<Role> roles = event.getMember().getRoles();
				if (!roles.isEmpty()) {
					List<Long> persistentRoleIds = db.persistent.getRoles(guildId);
					if (!persistentRoleIds.isEmpty()) {
						List<Long> common = new ArrayList<>(roles.stream().map(Role::getIdLong).toList());
						common.retainAll(persistentRoleIds);
						if (!common.isEmpty()) {
							db.persistent.addUser(guildId, userId, common);
						}
					}
				}
			} catch (Exception e) {
				log.warn("Failed to save persistent roles for {} @ {}\n{}", userId, guildId, e.getMessage());
			}
		}

		// When user leaves guild, check if there are any records in DB that would be better to remove.
		// This does not consider clearing User DB, when bot leaves guild.
		try {
			db.accessGroups.removeUserFromGuild(guildId, userId);
			db.user.remove(event.getUser().getIdLong());
		} catch (SQLException ignored) {}

		if (db.getTicketSettings(event.getGuild()).autocloseLeftEnabled()) {
			final String reason = "Ticket's author left the server";
			db.tickets.getOpenedChannel(userId, guildId).forEach(channelId -> {
				Runnable closeInDb = () -> {
					try {
						db.tickets.closeTicket(Instant.now(), channelId, reason);
					} catch (SQLException ignored) {}
				};
				Consumer<Throwable> failureHandler = failure -> {
					closeInDb.run();
					if (ErrorResponse.UNKNOWN_CHANNEL.test(failure)) return;
					log.warn("Failed to close ticket {} after author left", channelId, failure);
				};

				GuildMessageChannel channel = event.getGuild().getChannelById(GuildMessageChannel.class, channelId);
				if (channel == null) {
					if (bot.getTicketUtil().isChannelDeleted(channelId)) {
						// Channel already gone - only close in DB
						closeInDb.run();
					} else {
						// Archived thread - unarchive, then close normally
						bot.getTicketUtil().closeArchivedTicket(channelId, null, reason, failureHandler, closeInDb);
					}
					return;
				}
				// Standard close - creates transcript and logs
				bot.getTicketUtil().closeTicket(channelId, null, reason, failureHandler);
			});
		}
	}

	@Override
	public void onGuildMemberUpdateBoostTime(@NotNull GuildMemberUpdateBoostTimeEvent event) {
		if (event.getOldValue() != null || event.getNewValue() == null) return;
		// User just started boosting
		long guildId = event.getGuild().getIdLong();
		long userId = event.getUser().getIdLong();
		var settings = db.customRoleSettings.getSettings(guildId);
		if (!settings.isNitroAutoGrant()) return;
		Instant expires = Instant.now().plus(settings.getNitroExpireDays(), ChronoUnit.DAYS);
		try {
			db.customRoleAccess.grant(userId, guildId, 0L, expires.getEpochSecond(), true);
		} catch (SQLException e) {
			log.warn("Failed to grant nitro custom role access for {} @ {}", userId, guildId, e);
		}
	}

	@Override
	public void onGuildMemberUpdateNickname(@NotNull GuildMemberUpdateNicknameEvent event) {
		if (bot.getBlacklist().hasDnt(event.getUser())) return;

		if (db.getLogSettings(event.getGuild()).enabled(LogType.MEMBER)) {
			bot.getGuildLogger().member.onNickChange(event.getMember(), event.getOldValue(), event.getNewValue());
		}
	}

	@Override
	public void onGuildMemberRoleAdd(@NotNull GuildMemberRoleAddEvent event) {
		if (event.getUser().isBot()) return;
		Guild guild = event.getGuild();
		long guildId = guild.getIdLong();
		if (db.autoRole.getPairs(guildId).isEmpty()) return;

		Member member = event.getMember();
		Set<Long> currentRoleIds = member.getRoles().stream().map(Role::getIdLong).collect(Collectors.toSet());

		// targetRoleId -> triggerRoleId that granted it (for logging)
		Map<Long, Long> toGrant = new HashMap<>();
		for (Role trigger : event.getRoles()) {
			for (Long targetId : db.autoRole.getTargets(guildId, trigger.getIdLong())) {
				if (!currentRoleIds.contains(targetId)) {
					toGrant.putIfAbsent(targetId, trigger.getIdLong());
				}
			}
		}
		if (toGrant.isEmpty()) return;

		List<Role> rolesToAdd = new ArrayList<>();
		for (Long targetId : toGrant.keySet()) {
			Role role = guild.getRoleById(targetId);
			if (role != null && guild.getSelfMember().canInteract(role)) {
				rolesToAdd.add(role);
			}
		}
		if (rolesToAdd.isEmpty()) return;

		guild.modifyMemberRoles(member, rolesToAdd, null)
			.reason("Auto-role")
			.queue(_ -> {
				for (Role role : rolesToAdd) {
					Role trigger = guild.getRoleById(toGrant.get(role.getIdLong()));
					if (trigger != null) {
						bot.getGuildLogger().role.onAutoRoleAdded(guild, event.getUser(), trigger, role);
					}
				}
			}, new ErrorHandler().ignore(ErrorResponse.UNKNOWN_MEMBER, ErrorResponse.MISSING_PERMISSIONS));
	}

	@Override
	public void onGuildMemberRoleRemove(@NotNull GuildMemberRoleRemoveEvent event) {
		if (event.getUser().isBot()) return;
		Guild guild = event.getGuild();
		long guildId = guild.getIdLong();
		if (db.autoRole.getPairs(guildId).isEmpty()) return;

		Member member = event.getMember();
		Set<Long> currentRoleIds = member.getRoles().stream().map(Role::getIdLong).collect(Collectors.toSet());

		// targetRoleId -> triggerRoleId that lost it (for logging)
		Map<Long, Long> toRevoke = new HashMap<>();
		for (Role trigger : event.getRoles()) {
			for (Long targetId : db.autoRole.getTargets(guildId, trigger.getIdLong())) {
				if (!currentRoleIds.contains(targetId)) continue; // member doesn't hold it anyway
				// Keep the secondary role if another currently-held trigger still grants it
				Set<Long> otherTriggers = new HashSet<>(db.autoRole.getTriggersFor(guildId, targetId));
				otherTriggers.retainAll(currentRoleIds);
				if (otherTriggers.isEmpty()) {
					toRevoke.putIfAbsent(targetId, trigger.getIdLong());
				}
			}
		}
		if (toRevoke.isEmpty()) return;

		List<Role> rolesToRemove = new ArrayList<>();
		for (Long targetId : toRevoke.keySet()) {
			Role role = guild.getRoleById(targetId);
			if (role != null && guild.getSelfMember().canInteract(role)) {
				rolesToRemove.add(role);
			}
		}
		if (rolesToRemove.isEmpty()) return;

		guild.modifyMemberRoles(member, null, rolesToRemove)
			.reason("Auto-role")
			.queue(_ -> {
				for (Role role : rolesToRemove) {
					Role trigger = guild.getRoleById(toRevoke.get(role.getIdLong()));
					if (trigger != null) {
						bot.getGuildLogger().role.onAutoRoleRemoved(guild, event.getUser(), trigger, role);
					}
				}
			}, new ErrorHandler().ignore(ErrorResponse.UNKNOWN_MEMBER, ErrorResponse.MISSING_PERMISSIONS));
	}

}