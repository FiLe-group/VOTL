package dev.fileeditor.votl.utils.logs;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import dev.fileeditor.votl.App;
import dev.fileeditor.votl.base.command.SlashCommandEvent;
import dev.fileeditor.votl.objects.CmdModule;
import dev.fileeditor.votl.objects.ExpType;
import dev.fileeditor.votl.objects.RoleType;
import dev.fileeditor.votl.objects.logs.LogType;
import dev.fileeditor.votl.objects.logs.MessageData;
import dev.fileeditor.votl.utils.CaseProofUtil;
import dev.fileeditor.votl.utils.TicketUtil.TicketTranscript;
import dev.fileeditor.votl.utils.ZiplineUtil;
import dev.fileeditor.votl.utils.database.DBUtil;
import dev.fileeditor.votl.utils.database.managers.CaseManager.CaseData;

import dev.fileeditor.votl.utils.database.managers.TicketManager;
import dev.fileeditor.votl.utils.encoding.EncodingUtil;
import dev.fileeditor.votl.utils.invite.InviteInfo;
import dev.fileeditor.votl.utils.message.MessageUtil;
import net.dv8tion.jda.api.audit.AuditLogChange;
import net.dv8tion.jda.api.audit.AuditLogEntry;
import net.dv8tion.jda.api.audit.AuditLogKey;
import net.dv8tion.jda.api.entities.EmbedType;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;
import net.dv8tion.jda.api.interactions.DiscordLocale;
import net.dv8tion.jda.api.utils.AttachmentProxy;
import net.dv8tion.jda.api.utils.FileUpload;
import net.dv8tion.jda.internal.requests.IncomingWebhookClientImpl;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Logger;

public class GuildLogger {

	private final Logger log = (Logger) LoggerFactory.getLogger(GuildLogger.class);

	private final App bot;
	private final DBUtil db;
	private final LogEmbedUtil logUtil;
	private final WebhookLogUtil webhookUtil;

	public final ModerationLogs mod =	new ModerationLogs();
	public final RoleLogs role =		new RoleLogs();
	public final GroupLogs group =		new GroupLogs();
	public final TicketLogs ticket =	new TicketLogs();
	public final ServerLogs server =	new ServerLogs();
	public final ChannelLogs channel =	new ChannelLogs();
	public final MemberLogs member =	new MemberLogs();
	public final MessageLogs message =	new MessageLogs();
	public final VoiceLogs voice =		new VoiceLogs();
	public final LevelLogs level =		new LevelLogs();
	public final BotLogs botLogs =		new BotLogs();

	public GuildLogger(App bot) {
		this.bot = bot;
		this.db = bot.getDBUtil();
		this.logUtil = bot.getLogEmbedUtil();
		this.webhookUtil = new WebhookLogUtil(db);
	}

	private IncomingWebhookClientImpl getWebhookClient(LogType type, Guild guild) {
		return webhookUtil.getWebhookClient(guild, type);
	}

	private void sendLog(Guild guild, LogType type, Supplier<MessageEmbed> embedSupplier) {
		webhookUtil.sendMessageEmbed(guild, type, embedSupplier);
	}

	/**
	 * Sends a log, which links to images.
	 * Removed images are re-hosted on Zipline first (if configured), as Discord's CDN stops serving them.
	 * @param removed key -> CDN url of the image removed by this action
	 * @param current key -> CDN url of the image that is still in use
	 * @param embedFunction receives key -> link to serve
	 */
	private void sendLogWithMedia(Guild guild, LogType type, Map<String, String> removed, Map<String, String> current,
								  Function<Map<String, String>, MessageEmbed> embedFunction) {
		final ZiplineUtil zipline = bot.getZiplineUtil();
		final CompletableFuture<Map<String, String>> future;
		if (removed.isEmpty() || !zipline.isEnabled() || webhookUtil.getWebhookClient(guild, type) == null) {
			future = CompletableFuture.completedFuture(removed);
		} else {
			future = zipline.rehostAll(removed);
		}
		future.thenAccept(links -> {
			Map<String, String> media = new HashMap<>(current);
			media.putAll(links);
			sendLog(guild, type, () -> embedFunction.apply(media));
		}).exceptionally(ex -> {
			log.warn("Failed to send log with media", ex);
			return null;
		});
	}

	private static final String CDN_IMAGE_URL = "https://cdn.discordapp.com/%s/%s.%s";

	private record ImageLinks(Map<String, String> removed, Map<String, String> current) {}

	/**
	 * Collects CDN links for image hash changes, keyed by hash.
	 * @param paths audit log key -> CDN path (e.g. "icon_hash" -> "icons/{guild_id}")
	 */
	private static ImageLinks imageLinks(AuditLogEntry entry, Map<String, String> paths) {
		Map<String, String> removed = new HashMap<>();
		Map<String, String> current = new HashMap<>();
		paths.forEach((key, path) -> {
			AuditLogChange change = entry.getChangeByKey(key);
			if (change == null) return;
			String oldHash = change.getOldValue();
			String newHash = change.getNewValue();
			if (oldHash != null && !oldHash.isBlank()) removed.put(oldHash, imageUrl(path, oldHash));
			if (newHash != null && !newHash.isBlank()) current.put(newHash, imageUrl(path, newHash));
		});
		return new ImageLinks(removed, current);
	}

	private static String imageUrl(String path, String hash) {
		return CDN_IMAGE_URL.formatted(path, hash, hash.startsWith("a_") ? "gif" : "png");
	}

	@SuppressWarnings("ReturnOfNull")
	private CompletableFuture<String> submitLog(@NotNull IncomingWebhookClientImpl webhookClient, MessageEmbed embed) {
		return webhookClient.sendMessageEmbeds(embed)
			.submit()
			.exceptionally(_ -> null)
			.thenApply(msg -> msg==null ? null : msg.getJumpUrl());
	}

	@SuppressWarnings("ReturnOfNull")
	private CompletableFuture<String> submitLog(@NotNull IncomingWebhookClientImpl webhookClient, MessageEmbed embed, CaseProofUtil.ProofData proofData) {
		try (final InputStream is = new AttachmentProxy(proofData.proxyUrl).download().join()) {
			return webhookClient.sendMessageEmbeds(embed)
				.addFiles(FileUpload.fromData(is.readAllBytes(), proofData.fileName))
				.submit()
				.exceptionally(_ -> null)
				.thenApply(msg -> msg==null ? null : msg.getJumpUrl());
		} catch (IOException e) {
			log.error("Exception at log submission.", e);
			return submitLog(webhookClient, embed);
		}
	}

	// Moderation actions
	public class ModerationLogs {
		private final LogType type = LogType.MODERATION;

		public CompletableFuture<String> onNewCase(Guild guild, User target, CaseData caseData) {
			return onNewCase(guild, target, caseData, null, null);
		}

		public CompletableFuture<String> onNewCase(Guild guild, User target, CaseData caseData, String optionalData) {
			return onNewCase(guild, target, caseData, null, optionalData);
		}

		public CompletableFuture<String> onNewCase(Guild guild, User target, CaseData caseData, CaseProofUtil.ProofData proofData) {
			return onNewCase(guild, target, caseData, proofData, null);
		}
		
		public CompletableFuture<String> onNewCase(Guild guild, User target, @NotNull CaseData caseData, @Nullable CaseProofUtil.ProofData proofData, String optionalData) {
			IncomingWebhookClientImpl client = getWebhookClient(type, guild);
			if (client == null) return CompletableFuture.completedFuture(null);

			String proofFileName = proofData==null ? null : proofData.setFileName(caseData.getRowId());
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			MessageEmbed embed = switch (caseData.getType()) {
				case BAN ->
					logUtil.banEmbed(locale, caseData, target.getEffectiveAvatarUrl(), proofFileName);
				case UNBAN ->
					logUtil.unbanEmbed(locale, caseData, optionalData);
				case MUTE ->
					logUtil.muteEmbed(locale, caseData, target.getEffectiveAvatarUrl(), proofFileName);
				case UNMUTE ->
					logUtil.unmuteEmbed(locale, caseData, target.getEffectiveAvatarUrl(), optionalData);
				case KICK ->
					logUtil.kickEmbed(locale, caseData, target.getEffectiveAvatarUrl(), proofFileName);
				case STRIKE_1, STRIKE_2, STRIKE_3 ->
					logUtil.strikeEmbed(locale, caseData, target.getEffectiveAvatarUrl(), proofFileName);
				case BLACKLIST ->
					null; // TODO
				case GAME_STRIKE ->
					logUtil.gameStrikeEmbed(locale, caseData, target.getEffectiveAvatarUrl(), proofFileName, optionalData);
			};
			if (embed == null) return CompletableFuture.completedFuture(null);
			return proofData==null ? submitLog(client, embed) : submitLog(client, embed, proofData);
		}

		/**
		 * Logs what was said in a message removed with a strike: its content, original embeds and attachments.
		 * Sent as its own message next to the case log, so the case embed stays the same as any other strike.
		 *
		 * @param files   attachments downloaded before the message was deleted
		 * @param skipped notes about attachments that could not be kept
		 */
		public void onStrikeMessage(Guild guild, @NotNull CaseData caseData, @NotNull Message message,
									@NotNull List<FileUpload> files, @NotNull List<String> skipped) {
			IncomingWebhookClientImpl client = getWebhookClient(type, guild);
			if (client == null) return;

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			final List<String> notes = new ArrayList<>(skipped);
			// A message holds 10 embeds and 6000 characters of them, link previews are kept as plain links
			final List<MessageEmbed> original = new ArrayList<>();
			int length = 0;
			for (MessageEmbed embed : message.getEmbeds()) {
				if (embed.getType() != EmbedType.RICH) {
					if (embed.getUrl() != null) notes.add("Embed: "+embed.getUrl());
				} else if (original.size() < 8 && length + embed.getLength() <= 1400) {
					original.add(embed);
					length += embed.getLength();
				} else {
					notes.add("Embed not included: "+embedName(embed));
				}
			}

			final List<MessageEmbed> embeds = new ArrayList<>();
			embeds.add(logUtil.strikeMessageEmbed(locale, caseData, message, notes));
			embeds.addAll(original);

			client.sendMessageEmbeds(embeds)
				.addFiles(files)
				.submit()
				.<Void>thenApply(_ -> null)
				.exceptionally(ex -> {
					log.error("Failed to log message removed by strike.", ex);
					return null;
				});
		}

		private String embedName(MessageEmbed embed) {
			// Embed may have only an image or fields
			String name = embed.getTitle() != null ? embed.getTitle() : embed.getDescription();
			return name == null ? "-" : MessageUtil.limitString(name, 60);
		}

		public void onStrikesCleared(Guild guild, User target, User mod) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.strikesClearedEmbed(locale, target.getName(), target.getIdLong(), mod.getIdLong()));
		}

		public void onStrikeDeleted(Guild guild, User target, User mod, int caseLocalId, int deletedAmount, int maxAmount) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.strikeDeletedEmbed(locale, target.getName(), target.getIdLong(), mod.getIdLong(), caseLocalId, deletedAmount, maxAmount));
		}

		public void onAutoUnban(CaseData caseData, Guild guild) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.autoUnbanEmbed(locale, caseData));
		}

		public void onChangeReason(Guild guild, CaseData caseData, Member moderator, String newReason) {
			if (caseData == null) {
				log.warn("Unknown case provided with interaction, guild: {}", guild.getName());
				return;
			}

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.reasonChangedEmbed(locale, caseData, moderator.getIdLong(), newReason));
		}

		public void onChangeDuration(Guild guild, CaseData caseData, Member moderator, String newTime) {
			if (caseData == null) {
				log.warn("Unknown case provided with interaction, guild: {}", guild.getName());
				return;
			}

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.durationChangedEmbed(locale, caseData, moderator.getIdLong(), newTime));
		}

		public void onHelperSyncBan(int groupId, Guild guild, User target, String reason, int success, int max) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.helperBanEmbed(locale, groupId, target, reason, success, max));
		}

		public void onHelperSyncUnban(int groupId, Guild guild, User target, String reason, int success, int max) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.helperUnbanEmbed(locale, groupId, target, reason, success, max));
		}

		public void onHelperSyncKick(int groupId, Guild guild, User target, String reason, int success, int max) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.helperKickEmbed(locale, groupId, target, reason, success, max));
		}

		public void onBlacklistAdded(User mod, User target, List<Integer> groupIds) {
			for (int groupId : groupIds) {
				final String groupInfo = "%s (#%d)".formatted(db.group.getName(groupId), groupId);
				Guild master = bot.JDA.getGuildById(db.group.getOwner(groupId));
				final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(master);
				sendLog(master, type, () -> logUtil.blacklistAddedEmbed(locale, mod, target, groupInfo));
			}
		}

		public void onBlacklistRemoved(User mod, User target, int groupId) {
			final String groupInfo = "%s (#%d)".formatted(db.group.getName(groupId), groupId);
			Guild master = bot.JDA.getGuildById(db.group.getOwner(groupId));

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(master);
			sendLog(master, type, () -> logUtil.blacklistRemovedEmbed(locale, mod, target, groupInfo));
		}

		public void onUserBan(AuditLogEntry entry, User target) {
			final Guild guild = entry.getGuild();
			final long modId = entry.getUserIdLong();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.userBanEmbed(locale, target, entry.getReason(), modId));
		}

		public void onUserUnban(AuditLogEntry entry, User target) {
			final Guild guild = entry.getGuild();
			final long modId = entry.getUserIdLong();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.userUnbanEmbed(locale, target, entry.getReason(), modId));
		}

		public void onUserKick(AuditLogEntry entry, User target) {
			final Guild guild = entry.getGuild();
			final long modId = entry.getUserIdLong();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.userKickEmbed(locale, target, entry.getReason(), modId));
		}

		public void onUserTimeoutUpdated(AuditLogEntry entry, User target, OffsetDateTime until) {
			final Guild guild = entry.getGuild();
			final long modId = entry.getUserIdLong();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.userTimeoutUpdateEmbed(locale, target, entry.getReason(), modId, until));
		}

		public void onUserTimeoutRemoved(AuditLogEntry entry, User target) {
			final Guild guild = entry.getGuild();
			final long modId = entry.getUserIdLong();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.userTimeoutRemoveEmbed(locale, target, entry.getReason(), modId));
		}

		public void onMessagePurge(User mod, User target, int msgCount, GuildChannel channel) {
			final Guild guild = channel.getGuild();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.messagePurge(locale, mod, target, msgCount, channel));
		}
	}

	// Roles actions
	public class RoleLogs {
		private final LogType type = LogType.ROLE;

		public void onApproved(Member member, Member admin, Guild guild, List<Role> roles, int ticketId) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.rolesApprovedEmbed(locale, ticketId, member.getIdLong(),
				roles.stream().map(Role::getAsMention).collect(Collectors.joining(" ")), admin.getIdLong()));
		}

		public void onRoleAdded(Guild guild, User mod, User target, Role role) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.roleAddedEmbed(locale, mod.getIdLong(), target.getIdLong(), target.getEffectiveAvatarUrl(), role.getAsMention()));
		}

		public void onRolesAdded(Guild guild, User mod, User target, String rolesAdded) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.rolesAddedEmbed(locale, mod.getIdLong(), target.getIdLong(), target.getEffectiveAvatarUrl(), rolesAdded));
		}

		public void onRoleRemoved(Guild guild, User mod, User target, Role role) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.roleRemovedEmbed(locale, mod.getIdLong(), target.getIdLong(), target.getEffectiveAvatarUrl(), role.getAsMention()));
		}

		public void onRolesRemoved(Guild guild, User mod, User target, String rolesRemoved) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.rolesRemovedEmbed(locale, mod.getIdLong(), target.getIdLong(), target.getEffectiveAvatarUrl(), rolesRemoved));
		}

		public void onRoleRemovedAll(Guild guild, User mod, Role role) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.roleRemovedAllEmbed(locale, mod.getIdLong(), role.getIdLong()));
		}

		public void onRolesModified(Guild guild, User mod, User target, String rolesModified) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.rolesModifiedEmbed(locale, mod.getIdLong(), target.getIdLong(), target.getEffectiveAvatarUrl(), rolesModified));
		}

		public void onTempRoleAdded(Guild guild, User mod, User target, Role role, Duration duration) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.tempRoleAddedEmbed(locale, mod, target, role, duration));
		}

		public void onTempRoleAdded(Guild guild, User mod, User target, long roleId, Duration duration, boolean deleteAfter) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.tempRoleAddedEmbed(locale, mod, target, roleId, duration, deleteAfter));
		}

		public void onTempRoleRemoved(Guild guild, User mod, User target, Role role) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.tempRoleRemovedEmbed(locale, mod, target, role));
		}

		public void onTempRoleUpdated(Guild guild, User mod, User target, Role role, Instant until) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.tempRoleUpdatedEmbed(locale, mod, target, role, until));
		}

		public void onTempRoleAutoRemoved(Guild guild, Long targetId, Role role) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.tempRoleAutoRemovedEmbed(locale, targetId, role));
		}

		public void onAutoRoleAdded(Guild guild, User target, Role trigger, Role secondary) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.autoRoleAddedEmbed(locale, target, trigger, secondary));
		}

		public void onAutoRoleRemoved(Guild guild, User target, Role trigger, Role secondary) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.autoRoleRemovedEmbed(locale, target, trigger, secondary));
		}
	}

	// Group actions
	public class GroupLogs {
		private final LogType type = LogType.GROUP;

		public void onCreation(SlashCommandEvent event, Integer groupId, String name) {
			assert event.getGuild() != null;
			assert event.getMember() != null;
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getLocale(event);
			sendLog(event.getGuild(), type, () -> logUtil.groupCreatedEmbed(locale, event.getMember().getAsMention(), event.getGuild().getIdLong(),
				event.getGuild().getIconUrl(), groupId, name));
		}

		public void onDeletion(SlashCommandEvent event, Integer groupId, String name) {
			assert event.getGuild() != null;
			assert event.getMember() != null;
			long ownerId = event.getGuild().getIdLong();
			String ownerIcon = event.getGuild().getIconUrl();

			// For each group guild (except master) remove if from group DB and send log to log channel
			List<Long> memberIds = db.group.getGroupMembers(groupId);
			for (Long memberId : memberIds) {
				Guild member = bot.JDA.getGuildById(memberId);

				final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(member);
				sendLog(member, type, () -> logUtil.groupMemberDeletedEmbed(locale, ownerId, ownerIcon, groupId, name));
			}

			// Master log
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getLocale(event);
			sendLog(event.getGuild(), type, () -> logUtil.groupOwnerDeletedEmbed(locale, event.getMember().getAsMention(), ownerId, ownerIcon, groupId, name));
		}

		public void onDeletion(long ownerId, String ownerIcon, Integer groupId) {
			String groupName = db.group.getName(groupId);

			// For each group guild (except master) remove if from group DB and send log to log channel
			List<Long> memberIds = db.group.getGroupMembers(groupId);
			for (Long memberId : memberIds) {
				Guild member = bot.JDA.getGuildById(memberId);

				final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(member);
				sendLog(member, type, () -> logUtil.groupMemberDeletedEmbed(locale, ownerId, ownerIcon, groupId, groupName));
			}
		}

		public void onGuildJoined(SlashCommandEvent event, Integer groupId, String name) {
			long ownerId = db.group.getOwner(groupId);
			Guild owner = bot.JDA.getGuildById(ownerId);
			if (owner == null) return;
			String ownerIcon = owner.getIconUrl();

			assert event.getGuild() != null;
			assert event.getMember() != null;

			// Send log to added server
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getLocale(event);
			sendLog(event.getGuild(), type, () -> logUtil.groupMemberJoinedEmbed(locale, event.getMember().getAsMention(), ownerId, ownerIcon, groupId, name));

			// Master log
			final DiscordLocale ownerLocale = App.getInstance().getLocaleUtil().getGuildLocale(owner);
			sendLog(owner, type, () -> logUtil.groupOwnerJoinedEmbed(ownerLocale, ownerId, ownerIcon, event.getGuild().getName(), event.getGuild().getIdLong(), groupId, name));
		}

		public void onGuildLeft(SlashCommandEvent event, Integer groupId, String name) {
			long ownerId = db.group.getOwner(groupId);
			Guild owner = bot.JDA.getGuildById(ownerId);
			if (owner == null) return;
			String ownerIcon = owner.getIconUrl();

			assert event.getGuild() != null;
			assert event.getMember() != null;

			// Send log to removed server
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getLocale(event);
			sendLog(event.getGuild(), type, () -> logUtil.groupMemberLeftEmbed(locale, event.getMember().getAsMention(), ownerId, ownerIcon, groupId, name));

			// Master log
			final DiscordLocale ownerLocale = App.getInstance().getLocaleUtil().getGuildLocale(owner);
			sendLog(owner, type, () -> logUtil.groupOwnerLeftEmbed(ownerLocale, ownerId, ownerIcon, event.getGuild().getName(), event.getGuild().getIdLong(), groupId, name));
		}

		public void onGuildLeft(Guild target, int groupId) {
			long ownerId = db.group.getOwner(groupId);
			Guild owner = bot.JDA.getGuildById(ownerId);
			if (owner == null) return;
			String ownerIcon = owner.getIconUrl();

			String groupName = db.group.getName(groupId);

			// Inform group's owner
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(owner);
			sendLog(owner, type, () -> logUtil.groupOwnerLeftEmbed(locale, ownerId, ownerIcon, target.getName(), target.getIdLong(), groupId, groupName));
		}

		public void onGuildRemoved(SlashCommandEvent event, Guild target, Integer groupId, String name) {
			assert event.getGuild() != null;
			assert event.getMember() != null;
			long ownerId = event.getGuild().getIdLong();
			String ownerIcon = event.getGuild().getIconUrl();

			// Send log to removed server
			final DiscordLocale targetLocale = App.getInstance().getLocaleUtil().getGuildLocale(target);
			sendLog(target, type, () -> logUtil.groupMemberLeftEmbed(targetLocale, "Forced, by group Master", ownerId, ownerIcon, groupId, name));

			// Master log
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getLocale(event);
			sendLog(event.getGuild(), type, () -> logUtil.groupOwnerRemovedEmbed(locale, event.getMember().getAsMention(), ownerId, ownerIcon, target.getName(), target.getIdLong(), groupId, name));
		}

		public void onRenamed(SlashCommandEvent event, String oldName, Integer groupId, String newName) {
			assert event.getGuild() != null;
			assert event.getMember() != null;
			long ownerId = event.getGuild().getIdLong();
			String ownerIcon = event.getGuild().getIconUrl();

			// Send log to each group guild
			List<Long> memberIds = db.group.getGroupMembers(groupId);
			for (Long memberId : memberIds) {
				Guild member = bot.JDA.getGuildById(memberId);

				final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(member);
				sendLog(member, type, () -> logUtil.groupMemberRenamedEmbed(locale, ownerId, ownerIcon, groupId, oldName, newName));
			}

			// Master log
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getLocale(event);
			sendLog(event.getGuild(), type, () -> logUtil.groupOwnerRenamedEmbed(locale, event.getMember().getAsMention(), ownerId, ownerIcon, groupId, oldName, newName));
		}

		public void onAutomodRuleAdded(SlashCommandEvent event, int groupId, String name, long ruleId, String ruleName) {
			assert event.getGuild() != null;
			assert event.getMember() != null;
			long ownerId = event.getGuild().getIdLong();
			String ownerIcon = event.getGuild().getIconUrl();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getLocale(event);
			sendLog(event.getGuild(), type, () -> logUtil.automodSyncAddedEmbed(locale, event.getMember().getAsMention(), ownerId, ownerIcon, groupId, name, ruleId, ruleName));
		}

		public void onAutomodRuleRemoved(SlashCommandEvent event, int groupId, String name, long ruleId, String ruleName) {
			assert event.getGuild() != null;
			assert event.getMember() != null;
			long ownerId = event.getGuild().getIdLong();
			String ownerIcon = event.getGuild().getIconUrl();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getLocale(event);
			sendLog(event.getGuild(), type, () -> logUtil.automodSyncRemovedEmbed(locale, event.getMember().getAsMention(), ownerId, ownerIcon, groupId, name, ruleId, ruleName));
		}

		public void onAutomodRuleSynced(Guild owner, int groupId, long ruleId, String ruleName, int success, int max) {
			String groupName = db.group.getName(groupId);

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(owner);
			sendLog(owner, type, () -> logUtil.automodSyncPushedEmbed(locale, owner.getIdLong(), owner.getIconUrl(), groupId, groupName, ruleId, ruleName, success, max));
		}

		public void onAutomodRuleDeleted(Guild owner, int groupId, long ruleId, String ruleName) {
			String groupName = db.group.getName(groupId);

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(owner);
			sendLog(owner, type, () -> logUtil.automodSyncDeletedEmbed(locale, owner.getIdLong(), owner.getIconUrl(), groupId, groupName, ruleId, ruleName));
		}
	}

	// Tickets actions
	public class TicketLogs {
		private final LogType type = LogType.TICKET;

		public void onCreate(Guild guild, GuildChannel messageChannel, User author) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.ticketCreatedEmbed(locale, messageChannel, author));
		}

		/**
		 * @param transcript always attached as a file, also linked if uploaded to Zipline
		 */
		public void onClose(Guild guild, GuildChannel messageChannel, User userClosed, Long authorId, String reason, @Nullable TicketTranscript transcript) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			final Supplier<MessageEmbed> embed = () -> logUtil.ticketClosedEmbed(locale, messageChannel, userClosed, authorId,
				db.tickets.getClaimer(messageChannel.getIdLong()), reason, transcript);
			if (transcript == null) {
				sendLog(guild, type, embed);
				return;
			}

			// Log always keeps the file, as a permanent copy

			IncomingWebhookClientImpl client = getWebhookClient(type, guild);
			if (client == null) return;
			try {
				client.sendMessageEmbeds(embed.get())
					.addFiles(transcript.transcript().toFileUpload())
					.queue();
			} catch (Exception ex) {
				log.warn("Failed to send ticket close log: {}", ex.getMessage(), ex);
			}
		}

		public void onRated(Guild guild, User author, TicketManager.RatedTicket ticket, @Nullable String tagName, int rating) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.ticketRatedEmbed(locale, author, ticket, tagName, rating));
		}

	}

	// Server actions
	public class ServerLogs {
		private final LogType type = LogType.GUILD;

		public void onGuildUpdate(AuditLogEntry entry) {
			final Guild guild = entry.getGuild();
			final long id = guild.getIdLong();
			final String name = guild.getName();

			final ImageLinks links = imageLinks(entry, Map.of(
				"icon_hash", "icons/"+id,
				"splash_hash", "splashes/"+id,
				"discovery_splash_hash", "discovery-splashes/"+id,
				"banner_hash", "banners/"+id
			));

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLogWithMedia(guild, type, links.removed(), links.current(),
				media -> logUtil.guildUpdate(locale, id, name, entry.getChanges().values(), media, entry.getUserIdLong()));
		}

		public void onEmojiCreate(AuditLogEntry entry) {
			final Guild guild = entry.getGuild();
			final long id = entry.getTargetIdLong();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.emojiCreate(locale, id, entry.getChanges().values(), entry.getUserIdLong()));
		}

		public void onEmojiUpdate(AuditLogEntry entry) {
			final Guild guild = entry.getGuild();
			final long id = entry.getTargetIdLong();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.emojiUpdate(locale, id, entry.getChanges().values(), entry.getUserIdLong()));
		}

		public void onEmojiDelete(AuditLogEntry entry) {
			final Guild guild = entry.getGuild();
			final long id = entry.getTargetIdLong();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			// animated=true serves animated emoji as animated webp, static ones as plain webp
			final Map<String, String> removed = Map.of("emoji", "https://cdn.discordapp.com/emojis/%s.webp?animated=true".formatted(id));
			sendLogWithMedia(guild, type, removed, Map.of(),
				media -> logUtil.emojiDelete(locale, id, entry.getChanges().values(), media.get("emoji"), entry.getUserIdLong()));
		}

		public void onStickerCreate(AuditLogEntry entry) {
			final Guild guild = entry.getGuild();
			final long id = entry.getTargetIdLong();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.stickerCreate(locale, id, entry.getChanges().values(), entry.getUserIdLong()));
		}

		public void onStickerUpdate(AuditLogEntry entry) {
			final Guild guild = entry.getGuild();
			final long id = entry.getTargetIdLong();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.stickerUpdate(locale, id, entry.getChanges().values(), entry.getUserIdLong()));
		}

		public void onStickerDelete(AuditLogEntry entry) {
			final Guild guild = entry.getGuild();
			final long id = entry.getTargetIdLong();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			final String stickerUrl = stickerUrl(entry);
			final Map<String, String> removed = stickerUrl == null ? Map.of() : Map.of("sticker", stickerUrl);
			sendLogWithMedia(guild, type, removed, Map.of(),
				media -> logUtil.stickerDelete(locale, id, entry.getChanges().values(), media.get("sticker"), entry.getUserIdLong()));
		}

		@Nullable
		private String stickerUrl(AuditLogEntry entry) {
			final long id = entry.getTargetIdLong();
			AuditLogChange change = entry.getChangeByKey("format_type");
			Integer format = change == null ? null : change.getOldValue();
			if (format == null) format = 1;
			return switch (format) {
				case 1, 2 -> "https://cdn.discordapp.com/stickers/%s.png".formatted(id); // PNG, APNG
				case 4 -> "https://media.discordapp.net/stickers/%s.gif".formatted(id); // GIF
				default -> null; // Lottie (JSON) - not an image
			};
		}

		public void onRoleCreate(AuditLogEntry entry) {
			final Guild guild = entry.getGuild();
			final long id = entry.getTargetIdLong();
			var change = entry.getChangeByKey(AuditLogKey.ROLE_NAME); assert change != null;
			final String name = change.getNewValue();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			final ImageLinks links = imageLinks(entry, Map.of("icon_hash", "role-icons/"+id));
			sendLog(guild, type, () -> logUtil.roleCreated(locale, id, name, entry.getChanges().values(), links.current(), entry.getUserIdLong(), entry.getReason()));
		}

		public void onRoleDelete(AuditLogEntry entry) {
			final Guild guild = entry.getGuild();
			final long id = entry.getTargetIdLong();
			var change = entry.getChangeByKey(AuditLogKey.ROLE_NAME); assert change != null;
			final String name = change.getOldValue();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			final ImageLinks links = imageLinks(entry, Map.of("icon_hash", "role-icons/"+id));
			sendLogWithMedia(guild, type, links.removed(), links.current(),
				media -> logUtil.roleDeleted(locale, id, name, entry.getChanges().values(), media, entry.getUserIdLong(), entry.getReason()));
		}

		public void onRoleUpdate(AuditLogEntry entry) {
			final Guild guild = entry.getGuild();
			final long id = entry.getTargetIdLong();
			var role = guild.getRoleById(id);
			if (role == null) return;
			final String name = role.getName();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			final ImageLinks links = imageLinks(entry, Map.of("icon_hash", "role-icons/"+id));
			sendLogWithMedia(guild, type, links.removed(), links.current(),
				media -> logUtil.roleUpdate(locale, id, name, entry.getChanges().values(), media, entry.getUserIdLong()));
		}

	}

	// Channel actions
	public class ChannelLogs {
		private final LogType type = LogType.CHANNEL;

		public void onChannelCreate(AuditLogEntry entry) {
			final Guild guild = entry.getGuild();
			final long id = entry.getTargetIdLong();
			var change = entry.getChangeByKey(AuditLogKey.CHANNEL_NAME); assert change != null;
			final String name = change.getNewValue();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.channelCreated(locale, id, name, entry.getChanges().values(), entry.getUserIdLong()));
		}

		public void onChannelDelete(AuditLogEntry entry) {
			final Guild guild = entry.getGuild();
			final long id = entry.getTargetIdLong();
			var change = entry.getChangeByKey(AuditLogKey.CHANNEL_NAME); assert change != null;
			final String name = change.getOldValue();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.channelDeleted(locale, id, name, entry.getChanges().values(), entry.getUserIdLong(), entry.getReason()));
		}

		public void onChannelUpdate(AuditLogEntry entry) {
			final Guild guild = entry.getGuild();
			final long id = entry.getTargetIdLong();
			var channel = guild.getGuildChannelById(id);
			if (channel == null) return;
			final String name = channel.getName();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.channelUpdate(locale, id, name, entry.getChanges().values(), entry.getUserIdLong()));
		}

		public void onOverrideCreate(AuditLogEntry entry) {
			final Guild guild = entry.getGuild();
			final long id = entry.getTargetIdLong();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.overrideCreate(locale, id, entry, entry.getUserIdLong()));
		}

		public void onOverrideUpdate(AuditLogEntry entry) {
			final Guild guild = entry.getGuild();
			final long id = entry.getTargetIdLong();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.overrideUpdate(locale, id, entry, entry.getUserIdLong(), guild.getId()));
		}

		public void onOverrideDelete(AuditLogEntry entry) {
			final Guild guild = entry.getGuild();
			final long id = entry.getTargetIdLong();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.overrideDelete(locale, id, entry, entry.getUserIdLong()));
		}
	}

	// Member actions
	public class MemberLogs {
		private final LogType type = LogType.MEMBER;

		public void onNickChange(Member target, String oldNick, String newNick) {
			final Guild guild = target.getGuild();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.memberNickUpdate(locale, target.getUser(), oldNick, newNick));
		}

		public void onRoleChange(AuditLogEntry entry) {
			final Guild guild = entry.getGuild();
			final long id = entry.getTargetIdLong();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.rolesChange(locale, id, entry.getChanges().values(), entry.getUserIdLong()));
		}

		public void onJoined(Member member) {
			onJoined(member, null);
		}

		/** @param invite Resolved invite information, or {@code null} when the guild does not track invites. */
		public void onJoined(Member member, @Nullable InviteInfo invite) {
			final Guild guild = member.getGuild();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.memberJoin(locale, member, invite));
		}

		public void onLeft(Guild guild, Member cachedMember, User user) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.memberLeave(locale, cachedMember, user, cachedMember!=null ? cachedMember.getRoles() : List.of()));
		}
	}

	// Voice actions
	public class VoiceLogs {
		private final LogType type = LogType.VOICE;

		public void onVoiceMute(Member target, boolean isMuted, Long modId) {
			final Guild guild = target.getGuild();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.voiceMute(locale, target.getIdLong(), target.getUser().getName(), target.getEffectiveAvatarUrl(), isMuted, modId));
		}

		public void onVoiceDeafen(Member target, boolean isDeafen, Long modId) {
			final Guild guild = target.getGuild();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.voiceDeafen(locale, target.getIdLong(), target.getUser().getName(), target.getEffectiveAvatarUrl(), isDeafen, modId));
		}
	}

	// Message actions
	public class MessageLogs {
		private final LogType type = LogType.MESSAGE;

		public void onMessageUpdate(Member author, GuildChannel channel, long messageId, MessageData oldData, MessageData newData) {
			if (oldData == null || newData == null) return;

			final Guild guild = channel.getGuild();
			IncomingWebhookClientImpl client = getWebhookClient(type, guild);
			if (client == null) return;

			MessageData.DiffData diff = MessageData.getDiffContent(oldData.getContentStripped(), newData.getContentStripped());

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			MessageEmbed embed = logUtil.messageUpdate(locale, author, channel.getIdLong(), messageId, oldData, newData, diff);
			if (embed == null) return;
			// Create changes file only if there are significant changes
			FileUpload fileUpload = (diff!=null && diff.manyChanges()) ? uploadContentUpdate(oldData, newData, messageId) : null;
			if (fileUpload != null) {
				client.sendMessageEmbeds(embed)
					.addFiles(fileUpload)
					.queue();
			} else {
				client.sendMessageEmbeds(embed).queue();
			}
		}

		public void onMessageDelete(GuildChannel channel, long messageId, MessageData data, Long modId) {
			final Guild guild = channel.getGuild();
			IncomingWebhookClientImpl client = getWebhookClient(type, guild);
			if (client == null) return;

			if ((data == null || data.isEmpty()) && modId == null) return;

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			FileUpload fileUpload = uploadContent(data, messageId);
			if (fileUpload != null) {
				client.sendMessageEmbeds(logUtil.messageDelete(locale, channel.getIdLong(), messageId, data, modId))
					.addFiles(fileUpload)
					.queue();
			} else {
				client.sendMessageEmbeds(logUtil.messageDelete(locale, channel.getIdLong(), messageId, data, modId)).queue();
			}
		}

		public void onMessageBulkDelete(GuildChannel channel, String count, List<MessageData> messages, Long modId) {
			final Guild guild = channel.getGuild();
			IncomingWebhookClientImpl client = getWebhookClient(type, guild);
			if (client == null) return;

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			if (!messages.isEmpty()) {
				FileUpload fileUpload = uploadContentBulk(messages, channel.getIdLong());
				if (fileUpload != null) {
					client.sendMessageEmbeds(logUtil.messageBulkDelete(locale, channel.getIdLong(), count, modId))
						.addFiles(fileUpload)
						.queue();
					return;
				}
			}
			client.sendMessageEmbeds(logUtil.messageBulkDelete(locale, channel.getIdLong(), count, modId)).queue();
		}

		@Nullable
		private FileUpload uploadContentUpdate(MessageData oldData, MessageData newData, long messageId) {
			try {
				ByteArrayOutputStream baos = new ByteArrayOutputStream();
				baos.write("[%s (%s)]\n".formatted(newData.getAuthorName(), newData.getAuthorId()).getBytes());

				baos.write("------- OLD MESSAGE\n\n".getBytes());
				baos.write(oldData.getContent().getBytes(StandardCharsets.UTF_8));
				baos.write("\n\n------- NEW MESSAGE\n\n".getBytes());
				baos.write(newData.getContent().getBytes(StandardCharsets.UTF_8));

				return FileUpload.fromData(baos.toByteArray(), EncodingUtil.encodeMessage(messageId, Instant.now().getEpochSecond()));
			} catch (IOException ex) {
				log.error("Error at updated message content upload.", ex);
				return null;
			}
		}

		@Nullable
		private FileUpload uploadContent(@Nullable MessageData data, long messageId) {
			if (data == null || data.getContent().length() < 1000) return null;
			try {
				ByteArrayOutputStream baos = new ByteArrayOutputStream();
				baos.write("[%s (%s)]\n".formatted(data.getAuthorName(), data.getAuthorId()).getBytes());

				baos.write("------- CONTENT\n\n".getBytes());
				baos.write(data.getContent().getBytes(StandardCharsets.UTF_8));

				return FileUpload.fromData(baos.toByteArray(), EncodingUtil.encodeMessage(messageId, Instant.now().getEpochSecond()));
			} catch (IOException ex) {
				log.error("Error at deleted message content upload.", ex);
				return null;
			}
		}

		@Nullable
		private FileUpload uploadContentBulk(List<MessageData> messages, long channelId) {
			try {
				ByteArrayOutputStream baos = new ByteArrayOutputStream();
				baos.write("Channel ID: %s\n\n".formatted(channelId).getBytes());
				int cached = 0;
				for (MessageData data : messages) {
					if (data.isEmpty()) continue;
					cached++;
					baos.write("[%s (%s)]:\n".formatted(data.getAuthorName(), data.getAuthorId()).getBytes());
					if (data.hasAttachment())
						baos.write("[Attachment removed]\n".getBytes(StandardCharsets.UTF_8));
					baos.write(data.getContent().getBytes(StandardCharsets.UTF_8));
					baos.write("\n\n-------===-------\n\n".getBytes());
				}
				if (cached == 0) return null;
				return FileUpload.fromData(baos.toByteArray(), EncodingUtil.encodeMessage(channelId, Instant.now().getEpochSecond()));
			} catch (IOException ex) {
				log.error("Error at bulk deleted messages content upload.", ex);
				return null;
			}
		}
	}

	// Level actions
	public class LevelLogs {
		private final LogType type = LogType.LEVEL;

		public void onLevelUp(Member target, int level, ExpType expType) {
			final Guild guild = target.getGuild();

			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.levelUp(locale, target, level, expType));
		}
	}

	// Bot actions
	public class BotLogs {
		private final LogType type = LogType.BOT;

		public void onModuleEnabled(Guild guild, User mod, CmdModule module) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.moduleEnabled(locale, mod, module));
		}

		public void onModuleDisabled(Guild guild, User mod, CmdModule module) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.moduleDisabled(locale, mod, module));
		}

		public void onCustomRoleRequested(Guild guild, long userId, String roleName,
		                                  String color1, @Nullable String color2, long requestId, boolean isEdit) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.customRoleRequestedEmbed(locale, userId, roleName, color1, color2, requestId, isEdit));
		}

		public void onCustomRoleAccepted(Guild guild, long reviewerId, long userId, String roleMention, boolean isEdit) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.customRoleAcceptedEmbed(locale, reviewerId, userId, roleMention, isEdit));
		}

		public void onCustomRoleRejected(Guild guild, long reviewerId, long userId, String roleName, String reason) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.customRoleRejectedEmbed(locale, reviewerId, userId, roleName, reason));
		}

		public void onCustomRoleGranted(Guild guild, User mod, long targetId, long expiresAt) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.customRoleGranted(locale, mod, targetId, expiresAt));
		}

		public void onCustomRoleRevoked(Guild guild, User mod, long targetId) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.customRoleRevoked(locale, mod, targetId));
		}

		public void onAccessGroupCreated(Guild guild, User mod, String groupName) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.accessGroupCreated(locale, mod, groupName));
		}

		public void onAccessGroupDeleted(Guild guild, User mod, String groupName) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.accessGroupDeleted(locale, mod, groupName));
		}

		public void onAccessAdded(Guild guild, User mod, @Nullable User userTarget, @Nullable Role roleTarget, String groupName) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.accessAdded(locale, mod, userTarget, roleTarget, groupName));
		}

		public void onAccessRemoved(Guild guild, User mod, @Nullable User userTarget, @Nullable Role roleTarget, String groupName) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.accessRemoved(locale, mod, userTarget, roleTarget, groupName));
		}

		public void onAutopunishAdded(Guild guild, User mod, int strikeCount, String actions) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.autopunishAdded(locale, mod, strikeCount, actions));
		}

		public void onAutopunishRemoved(Guild guild, User mod, int strikeCount) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.autopunishRemoved(locale, mod, strikeCount));
		}

		public void onPersistentRoleAdded(Guild guild, User mod, Role role) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.persistentRoleAdded(locale, mod, role));
		}

		public void onPersistentRoleRemoved(Guild guild, User mod, Role role) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.persistentRoleRemoved(locale, mod, role));
		}

		public void onAutoRoleAdded(Guild guild, User mod, Role trigger, Role secondary) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.autoRoleAdded(locale, mod, trigger, secondary));
		}

		public void onAutoRoleRemoved(Guild guild, User mod, Role trigger, Role secondary) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.autoRoleRemoved(locale, mod, trigger, secondary));
		}

		public void onRankGroupCreated(Guild guild, User mod, String groupName) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.rankGroupCreated(locale, mod, groupName));
		}

		public void onRankGroupDeleted(Guild guild, User mod, String groupName) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.rankGroupDeleted(locale, mod, groupName));
		}

		public void onRankRoleAdded(Guild guild, User mod, Role role, String groupName) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.rankRoleAdded(locale, mod, role, groupName));
		}

		public void onRankRoleRemoved(Guild guild, User mod, Role role, String groupName) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.rankRoleRemoved(locale, mod, role, groupName));
		}

		public void onManagedRoleAdded(Guild guild, long modId, Role role, RoleType roleType) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.managedRoleAdded(locale, modId, role, roleType));
		}

		public void onManagedRoleUpdated(Guild guild, long modId, Role role) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.managedRoleUpdated(locale, modId, role));
		}

		public void onManagedRoleRemoved(Guild guild, long modId, long roleId) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.managedRoleRemoved(locale, modId, roleId));
		}

		public void onLevelRoleSet(Guild guild, User mod, int level, Role role, ExpType expType) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.levelRoleSet(locale, mod, level, role, expType));
		}

		public void onLevelRoleRemoved(Guild guild, User mod, int level) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.levelRoleRemoved(locale, mod, level));
		}

		public void onVerifyRoleSet(Guild guild, User mod, Role role) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.verifyRoleSet(locale, mod, role));
		}

		public void onVerifyAdditionalSet(Guild guild, User mod, String roles) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.verifyAdditionalSet(locale, mod, roles));
		}

		public void onVerifyAdditionalCleared(Guild guild, User mod) {
			final DiscordLocale locale = App.getInstance().getLocaleUtil().getGuildLocale(guild);
			sendLog(guild, type, () -> logUtil.verifyAdditionalCleared(locale, mod));
		}
	}
}
