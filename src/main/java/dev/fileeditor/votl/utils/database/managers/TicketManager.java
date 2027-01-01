package dev.fileeditor.votl.utils.database.managers;

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import dev.fileeditor.votl.objects.constants.Constants;
import dev.fileeditor.votl.utils.CastUtil;
import dev.fileeditor.votl.utils.database.ConnectionUtil;
import dev.fileeditor.votl.utils.database.LiteBase;
import org.jspecify.annotations.Nullable;

public class TicketManager extends LiteBase {

	// Checked on every message in threads - most are not tickets
	private static final int NOT_TICKET = -1;
	// Channel ID -> tag ID, or NOT_TICKET. Tag never changes after creation.
	private final Cache<Long, Integer> tagCache = Caffeine.newBuilder()
		.maximumSize(Constants.DEFAULT_CACHE_SIZE)
		.expireAfterAccess(1, TimeUnit.HOURS)
		.build();
	// Role tickets with no reviewer ping pending - already pinged or closed. Both are final, tickets are never reopened.
	private final Cache<Long, Boolean> pingedCache = Caffeine.newBuilder()
		.maximumSize(Constants.DEFAULT_CACHE_SIZE)
		.expireAfterAccess(1, TimeUnit.HOURS)
		.build();

	// Tickets that need no first staff reply recorded anymore - already have one, closed, or older than the tracking. All are final.
	private final Cache<Long, Boolean> answeredCache = Caffeine.newBuilder()
		.maximumSize(Constants.DEFAULT_CACHE_SIZE)
		.expireAfterAccess(1, TimeUnit.HOURS)
		.build();

	// Channels of open tickets. Checked on every message in threads, most of which are not tickets.
	private final Set<Long> openChannels = ConcurrentHashMap.newKeySet();

	public TicketManager(ConnectionUtil cu) {
		super(cu, "ticket");
		openChannels.addAll(select("SELECT channelId FROM %s WHERE (closed=0)".formatted(table), "channelId", Long.class));
	}

	/** Whether this channel belongs to an open ticket, without a DB query. */
	public boolean isOpenChannel(long channelId) {
		return openChannels.contains(channelId);
	}

	/** Channels of all open tickets, as a copy - closing a ticket while iterating is safe. */
	public Set<Long> getOpenChannelIds() {
		return Set.copyOf(openChannels);
	}

	/* tags:
	 *  0 - role request ticket
	 *  1+ - custom tags
	 */

	// add new ticket
	public void addRoleTicket(int ticketId, long userId, long guildId, long channelId, String roleIds, Duration replyTime, boolean pinged) {
		try {
			execute("INSERT INTO %s(ticketId, userId, guildId, channelId, tagId, roleIds, replyWait, rolePinged, createdAt) VALUES (%d, %s, %s, %s, 0, %s, %d, %d, %d)"
				.formatted(table, ticketId, userId, guildId, channelId, quote(roleIds), replyTime.isPositive() ? Instant.now().plus(replyTime).getEpochSecond() : 0, pinged ? 1 : 0, Instant.now().getEpochSecond()));
			openChannels.add(channelId);
		} catch (SQLException ignored) {}
		tagCache.invalidate(channelId);
	}

	public void addTicket(int ticketId, long userId, long guildId, long channelId, int tagId, Duration replyTime) {
		try {
			execute("INSERT INTO %s(ticketId, userId, guildId, channelId, tagId, replyWait, createdAt) VALUES (%d, %s, %s, %s, %d, %d, %d)"
				.formatted(table, ticketId, userId, guildId, channelId, tagId, replyTime.isPositive() ? Instant.now().plus(replyTime).getEpochSecond() : 0, Instant.now().getEpochSecond()));
			openChannels.add(channelId);
		} catch (SQLException ignored) {}
		tagCache.invalidate(channelId);
	}

	// get last ticket's ID
	public int lastIdByTag(long guildId, int tagId) {
		Integer data = selectOne("SELECT ticketId FROM %s WHERE (guildId=%s AND tagId=%d) ORDER BY ticketId DESC LIMIT 1"
			.formatted(table, guildId, tagId), "ticketId", Integer.class);
		return data == null ? 0 : data;
	}

	// update mod
	public void setClaimed(long channelId, long modId) {
		try {
			execute("UPDATE %s SET modId=%s WHERE (channelId=%s)".formatted(table, modId, channelId));
		} catch (SQLException ignored) {}
	}

	public void setUnclaimed(long channelId) {
		try {
			execute("UPDATE %s SET modId=NULL WHERE (channelId=%s)".formatted(table, channelId));
		} catch (SQLException ignored) {}
	}

	public Long getClaimer(long channelId) {
		return selectOne("SELECT modId FROM %s WHERE (channelId=%s)".formatted(table, channelId), "modId", Long.class);
	}

	// set status
	public void closeTicket(Instant timeClosed, long channelId, String reason) throws SQLException {
		execute("UPDATE %s SET closed=1, timeClosed=%d, reasonClosed=%s WHERE (channelId=%s)".formatted(table, timeClosed.getEpochSecond(), quote(reason), channelId));
		openChannels.remove(channelId);
	}

	public void forceCloseTicket(long channelId) {
		try {
			execute("UPDATE %s SET closed=1 WHERE (channelId=%s)".formatted(table, channelId));
			openChannels.remove(channelId);
		} catch (SQLException ignored) {}
	}

	// get status
	public boolean isClosed(long channelId) {
		Integer data = selectOne("SELECT closed FROM %s WHERE (channelId=%s)".formatted(table, channelId), "closed", Integer.class);
		return data == null || data != 0;
	}

	public Long getOpenedChannel(long userId, long guildId, int tagId) {
		return selectOne("SELECT channelId FROM %s WHERE (userId=%s AND guildId=%s AND tagId=%s AND closed=0)".formatted(table, userId, guildId, tagId),
			"channelId", Long.class);
	}

	public List<Long> getOpenedChannel(long userId, long guildId) {
		return select("SELECT channelId FROM %s WHERE (userId=%s AND guildId=%s AND closed=0)".formatted(table, userId, guildId),
			"channelId", Long.class);
	}

	public List<Long> getOpenedChannels() {
		return select("SELECT channelId FROM %s WHERE (closed=0 AND closeRequested=0)".formatted(table), "channelId", Long.class);
	}

	public List<Long> getCloseMarkedTickets() {
		return select("SELECT channelId FROM %s WHERE (closed=0 AND closeRequested>0 AND closeRequested<=%d)".formatted(table, Instant.now().getEpochSecond()),
			"channelId", Long.class);
	}

	public List<Long> getReplyExpiredTickets() {
		return select("SELECT channelId FROM %s WHERE (closed=0 AND replyWait>0 AND replyWait<=%d)".formatted(table, Instant.now().getEpochSecond()),
			"channelId", Long.class);
	}

	/** Stored among a role request's role IDs when the requester asked for a role not on the list. */
	public static final String OTHER_ROLE = "0";

	public List<String> getRoleIds(long channelId) {
		String data = selectOne("SELECT roleIds FROM %s WHERE (channelId=%s)".formatted(table, channelId), "roleIds", String.class);
		if (data == null) return Collections.emptyList();
		return Stream.of(data.split(";")).toList();
	}

	public Long getUserId(long channelId) {
		return selectOne("SELECT userId FROM %s WHERE (channelId=%s)".formatted(table, channelId), "userId", Long.class);
	}

	public Long getGuildId(long channelId) {
		return selectOne("SELECT guildId FROM %s WHERE (channelId=%s)".formatted(table, channelId), "guildId", Long.class);
	}

	public Integer getTicketId(long channelId) {
		return selectOne("SELECT ticketId FROM %s WHERE (channelId=%s)".formatted(table, channelId), "ticketId", Integer.class);
	}

	public boolean isRoleTicket(long channelId) {
		Integer tagId = getTag(channelId);
		return tagId != null && tagId == 0;
	}

	/**
	 * Requester of a role ticket whose reviewers are still waiting for the delayed ping, meaning it is
	 * open and not pinged yet, or {@code null} when no ping is pending. One read per message instead of
	 * separate rolePinged/closed/userId lookups, and none once the answer is final.
	 */
	public @Nullable Long getPendingRolePing(long channelId) {
		if (pingedCache.getIfPresent(channelId) != null) return null;
		Long userId = selectOne("SELECT userId FROM %s WHERE (channelId=%s AND rolePinged=0 AND closed=0)".formatted(table, channelId), "userId", Long.class);
		if (userId == null) pingedCache.put(channelId, true);
		return userId;
	}

	public void setRolePinged(long channelId) {
		try {
			execute("UPDATE %s SET rolePinged=1 WHERE (channelId=%s)".formatted(table, channelId));
			pingedCache.put(channelId, true);
		} catch (SQLException ignored) {}
	}

	/**
	 * @return tag ID, or null if the channel is not a ticket
	 */
	public @Nullable Integer getTag(long channelId) {
		Integer tagId = tagCache.get(channelId, id -> Objects.requireNonNullElse(
			selectOne("SELECT tagId FROM %s WHERE (channelId=%s)".formatted(table, id), "tagId", Integer.class),
			NOT_TICKET
		));
		return (tagId == null || tagId == NOT_TICKET) ? null : tagId;
	}

	// Role ticket claims - who is reviewing a request. Separate from modId, which on a role ticket is
	// the approver only and is what the stats count.

	private static final Set<String> ROLE_STATE_COLUMNS = Set.of(
		"ticketId", "userId", "guildId", "channelId", "modId", "closed", "roleIds",
		"claimedBy", "claimTime", "cardChannelId", "cardMessageId", "controlMessageId", "reminders", "waitingOnRequester"
	);

	/**
	 * Review state of a role ticket.
	 * @param modId approver, {@code null} until approved
	 * @param claimedBy reviewer that took the request, {@code null} if nobody did
	 * @param claimTime when the request was last taken, released, reminded about, or when the claimer last wrote - epoch seconds
	 * @param cardChannelId channel of the triage card, {@code null} without one
	 * @param reminders how many times reviewers were reminded about it waiting
	 * @param waitingOnRequester the claimer wrote last, so the request waits for the requester and not for the claimer
	 */
	public record RoleTicket(int ticketId, long userId, long guildId, long channelId, @Nullable Long modId, boolean closed,
							 List<String> roleIds, @Nullable Long claimedBy, long claimTime,
							 @Nullable Long cardChannelId, @Nullable Long cardMessageId, @Nullable Long controlMessageId, int reminders,
							 boolean waitingOnRequester) {
		public boolean isApproved() {
			return modId != null;
		}
	}

	private static RoleTicket toRoleTicket(Map<String, Object> data) {
		String roles = (String) data.get("roleIds");
		return new RoleTicket(
			CastUtil.getOrDefault(data.get("ticketId"), 0), CastUtil.castLong(data.get("userId")), CastUtil.castLong(data.get("guildId")),
			CastUtil.castLong(data.get("channelId")), CastUtil.castLong(data.get("modId")),
			CastUtil.getOrDefault(data.get("closed"), 0) != 0,
			roles == null || roles.isBlank() ? List.of() : List.of(roles.split(";")),
			CastUtil.castLong(data.get("claimedBy")), CastUtil.getOrDefault(data.get("claimTime"), 0L),
			CastUtil.castLong(data.get("cardChannelId")), CastUtil.castLong(data.get("cardMessageId")), CastUtil.castLong(data.get("controlMessageId")),
			CastUtil.getOrDefault(data.get("reminders"), 0),
			CastUtil.getOrDefault(data.get("waitingOnRequester"), 0) != 0
		);
	}

	public @Nullable RoleTicket getRoleTicket(long channelId) {
		Map<String, Object> data = selectOne("SELECT * FROM %s WHERE (channelId=%d AND tagId=0)".formatted(table, channelId), ROLE_STATE_COLUMNS);
		return data == null ? null : toRoleTicket(data);
	}

	/** Open, not yet approved role tickets that have a triage card - the ones the reminder job looks after. */
	public List<RoleTicket> getOpenRoleTicketsWithCard() {
		return select("SELECT * FROM %s WHERE (tagId=0 AND closed=0 AND modId IS NULL AND cardMessageId IS NOT NULL)".formatted(table), ROLE_STATE_COLUMNS)
			.stream().map(TicketManager::toRoleTicket).toList();
	}

	/**
	 * Takes the request, if nobody has. Atomic, so of two simultaneous clicks only one wins.
	 * @return whether this user now holds the claim - also when they already did
	 */
	public boolean claimRole(long channelId, long userId) {
		try {
			execute("UPDATE %s SET claimedBy=%d, claimTime=%d, reminders=0, waitingOnRequester=0 WHERE (channelId=%d AND tagId=0 AND closed=0 AND modId IS NULL AND claimedBy IS NULL)"
				.formatted(table, userId, Instant.now().getEpochSecond(), channelId));
		} catch (SQLException ignored) {}
		Long claimer = selectOne("SELECT claimedBy FROM %s WHERE (channelId=%d)".formatted(table, channelId), "claimedBy", Long.class);
		return claimer != null && claimer == userId;
	}

	public void releaseRole(long channelId) {
		try {
			execute("UPDATE %s SET claimedBy=NULL, claimTime=%d, reminders=0, waitingOnRequester=0 WHERE (channelId=%d AND tagId=0)"
				.formatted(table, Instant.now().getEpochSecond(), channelId));
		} catch (SQLException ignored) {}
	}

	/**
	 * Whose turn it is on a held request. The clock restarts with every change of turn, and with every message of the claimer.
	 * @param waitingOnRequester {@code true} once the claimer wrote - the request waits for the requester
	 */
	public void setRoleTurn(long channelId, boolean waitingOnRequester) {
		try {
			execute("UPDATE %s SET claimTime=%d, waitingOnRequester=%d WHERE (channelId=%d AND tagId=0 AND closed=0)"
				.formatted(table, Instant.now().getEpochSecond(), waitingOnRequester ? 1 : 0, channelId));
		} catch (SQLException ignored) {}
	}

	/** Another reminder went out for a request nobody took. */
	public void addRoleReminder(long channelId) {
		try {
			execute("UPDATE %s SET reminders=reminders+1, claimTime=%d WHERE (channelId=%d AND tagId=0)"
				.formatted(table, Instant.now().getEpochSecond(), channelId));
		} catch (SQLException ignored) {}
	}

	public void setRoleCard(long channelId, long cardChannelId, long cardMessageId) {
		try {
			execute("UPDATE %s SET cardChannelId=%d, cardMessageId=%d, claimTime=%d WHERE (channelId=%d AND tagId=0)"
				.formatted(table, cardChannelId, cardMessageId, Instant.now().getEpochSecond(), channelId));
		} catch (SQLException ignored) {}
	}

	public void setRoleControlMessage(long channelId, long messageId) {
		try {
			execute("UPDATE %s SET controlMessageId=%d WHERE (channelId=%d AND tagId=0)".formatted(table, messageId, channelId));
		} catch (SQLException ignored) {}
	}

	// First reply, reminders and ratings. Tickets opened before these were tracked have no createdAt and are left out.

	/** Author of a ticket still waiting for its first staff reply, or {@code null} when there is nothing to wait for. */
	public @Nullable Long getUnansweredAuthor(long channelId) {
		if (answeredCache.getIfPresent(channelId) != null) return null;
		Long userId = selectOne("SELECT userId FROM %s WHERE (channelId=%d AND closed=0 AND createdAt IS NOT NULL AND staffRepliedAt IS NULL)"
			.formatted(table, channelId), "userId", Long.class);
		if (userId == null) answeredCache.put(channelId, true);
		return userId;
	}

	/** Records the first staff reply, later ones change nothing. */
	public void setStaffReplied(long channelId, long staffId) {
		try {
			execute("UPDATE %s SET staffRepliedAt=%d, staffRepliedBy=%d WHERE (channelId=%d AND createdAt IS NOT NULL AND staffRepliedAt IS NULL)"
				.formatted(table, Instant.now().getEpochSecond(), staffId, channelId));
			answeredCache.put(channelId, true);
		} catch (SQLException ignored) {}
	}

	/**
	 * Open ticket, not a role request, that no staff member has replied to.
	 * @param waitingSince when it was opened, or when staff was last reminded about it - epoch seconds
	 */
	public record UnansweredTicket(long channelId, long guildId, int tagId, long createdAt, long waitingSince, @Nullable Long claimedBy) {}

	public List<UnansweredTicket> getUnansweredTickets(int maxReminders) {
		return select("SELECT * FROM %s WHERE (closed=0 AND tagId>0 AND createdAt IS NOT NULL AND staffRepliedAt IS NULL AND reminders<%d)"
				.formatted(table, maxReminders), Set.of("channelId", "guildId", "tagId", "createdAt", "claimTime", "modId"))
			.stream()
			.map(data -> {
				long createdAt = CastUtil.castLong(data.get("createdAt"));
				return new UnansweredTicket(
					CastUtil.castLong(data.get("channelId")), CastUtil.castLong(data.get("guildId")), (Integer) data.get("tagId"),
					createdAt, Math.max(createdAt, CastUtil.getOrDefault(data.get("claimTime"), 0L)), CastUtil.castLong(data.get("modId"))
				);
			})
			.toList();
	}

	public void addReplyReminder(long channelId) {
		try {
			execute("UPDATE %s SET reminders=reminders+1, claimTime=%d WHERE (channelId=%d AND tagId>0)"
				.formatted(table, Instant.now().getEpochSecond(), channelId));
		} catch (SQLException ignored) {}
	}

	/**
	 * @param staffId who the rating is about - the claimer, or else whoever replied first. {@code null} if nobody replied
	 */
	public record RatedTicket(int ticketId, int tagId, long guildId, long userId, @Nullable Long staffId, @Nullable Integer rating) {
		/** There is somebody to rate other than the author, and it was not done yet. */
		public boolean canRate() {
			return rating == null && staffId != null && staffId != userId;
		}
	}

	public @Nullable RatedTicket getRatedTicket(long channelId) {
		Map<String, Object> data = selectOne(
			"SELECT ticketId, tagId, guildId, userId, rating, CASE WHEN staffRepliedBy IS NULL THEN NULL ELSE COALESCE(modId, staffRepliedBy) END AS staffId FROM %s WHERE (channelId=%d)"
				.formatted(table, channelId), Set.of("ticketId", "tagId", "guildId", "userId", "rating", "staffId"));
		return data == null ? null : new RatedTicket(
			(Integer) data.get("ticketId"), (Integer) data.get("tagId"),
			CastUtil.castLong(data.get("guildId")), CastUtil.castLong(data.get("userId")),
			CastUtil.castLong(data.get("staffId")), (Integer) data.get("rating")
		);
	}

	/** Only the author's first rating counts. */
	public void setRating(long channelId, long userId, int rating) throws SQLException {
		execute("UPDATE %s SET rating=%d WHERE (channelId=%d AND userId=%d AND rating IS NULL)".formatted(table, rating, channelId, userId));
	}

	/**
	 * What the ticket statistics are made of. Times are epoch seconds, {@code null} if it did not happen.
	 * @param modId claimer, on a role request the approver
	 */
	public record TicketTimes(int tagId, long createdAt, @Nullable Long repliedAt, @Nullable Long repliedBy,
							  @Nullable Long modId, @Nullable Long closedAt, @Nullable Integer rating) {}

	/**
	 * Tickets of the guild opened within [fromEpoch, toEpoch).
	 * @param staffId only the ones this member claimed or replied to first, {@code null} for all
	 */
	public List<TicketTimes> getTicketTimes(long guildId, @Nullable Long staffId, long fromEpoch, long toEpoch) {
		String staffFilter = staffId == null ? "" : " AND (modId=%1$d OR staffRepliedBy=%1$d)".formatted(staffId);
		return select("SELECT * FROM %s WHERE (guildId=%d AND createdAt>=%d AND createdAt<%d%s)"
				.formatted(table, guildId, fromEpoch, toEpoch, staffFilter),
				Set.of("tagId", "createdAt", "staffRepliedAt", "staffRepliedBy", "modId", "timeClosed", "rating"))
			.stream()
			.map(data -> new TicketTimes(
				(Integer) data.get("tagId"), CastUtil.castLong(data.get("createdAt")),
				CastUtil.castLong(data.get("staffRepliedAt")), CastUtil.castLong(data.get("staffRepliedBy")),
				CastUtil.castLong(data.get("modId")), CastUtil.castLong(data.get("timeClosed")), (Integer) data.get("rating")
			))
			.toList();
	}

	public int countTicketsByMod(long guildId, long modId, long afterEpoch, long beforeEpoch, boolean roleTag) {
		String tagType = roleTag ? "tagId=0" : "tagId>=1";
		return count("SELECT COUNT(*) FROM %s WHERE (guildId=%s AND modId=%s AND timeClosed>=%d AND timeClosed<=%d AND %s)"
			.formatted(table, guildId, modId, afterEpoch, beforeEpoch, tagType));
	}

	public int countTicketsByMod(long guildId, long modId, Instant afterTime, boolean roleTag) {
		String tagType = roleTag ? "tagId=0" : "tagId>=1";
		return count("SELECT COUNT(*) FROM %s WHERE (guildId=%s AND modId=%s AND timeClosed>=%d AND %s)"
			.formatted(table, guildId, modId, afterTime.getEpochSecond(), tagType));
	}

	public int countTicketsByMod(long guildId, long modId, boolean roleTag) {
		String tagType = roleTag ? "tagId=0" : "tagId>=1";
		return count("SELECT COUNT(*) FROM %s WHERE (guildId=%s AND modId=%s AND %s)"
				.formatted(table, guildId, modId, tagType));
	}

	/**
	 * Close requested:<p>
	 *  0 - not requested;
	 *  >1 - requested, await, close when time expires;  
	 *  <-1 - closure canceled, do not request.
	 * @param channelId Ticket's channel ID
	 * @param closeRequested Time in epoch seconds
	 */
	public void setRequestStatus(long channelId, long closeRequested) {
		try {
			execute("UPDATE %s SET closeRequested=%d WHERE (channelId=%s)".formatted(table, closeRequested, channelId));
		} catch (SQLException ignored) {}
	}

	public void setRequestStatus(long channelId, long closeRequested, String reason) {
		try {
			execute("UPDATE %s SET closeRequested=%d, reasonClosed=%s WHERE (channelId=%s)".formatted(table, closeRequested, quote(reason), channelId));
		} catch (SQLException ignored) {}
	}

	public long getTimeClosing(long channelId) {
		Long data = selectOne("SELECT closeRequested FROM %s WHERE (channelId=%s);".formatted(table, channelId), "closeRequested", Long.class);
		return data == null ? 0L : data;
	}

	public void setWaitTime(long channelId, long time) {
		try {
			execute("UPDATE %s SET replyWait=%d WHERE (channelId=%s)".formatted(table, time, channelId));
		} catch (SQLException ignored) {}
	}

}
