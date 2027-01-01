package dev.fileeditor.votl.utils.database.managers;

import static dev.fileeditor.votl.utils.CastUtil.getOrDefault;
import static dev.fileeditor.votl.utils.CastUtil.resolveOrDefault;

import java.sql.SQLException;
import java.time.Duration;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import dev.fileeditor.votl.objects.constants.Constants;
import dev.fileeditor.votl.utils.database.ConnectionUtil;
import dev.fileeditor.votl.utils.database.LiteBase;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class TicketSettingsManager extends LiteBase {
	
	private final Set<String> columns = Set.of(
		"autocloseTime", "autocloseLeft", "timeToReply",
		"rowName1", "rowName2", "rowName3",
		"otherRole", "roleSupport", "deletePing",
		"allowClose", "transcripts", "delayRolePing",
		"zipline", "triageChannel", "claimTimeout",
		"ratings", "replyReminder"
	);

	// Cache
	@SuppressWarnings("NullableProblems")
	private final Cache<Long, TicketSettings> cache = Caffeine.newBuilder()
		.maximumSize(Constants.DEFAULT_CACHE_SIZE)
		.build();
	private final TicketSettings defaultSettings = new TicketSettings();

	public TicketSettingsManager(ConnectionUtil cu) {
		super(cu, "ticketSettings");
	}

	public TicketSettings getSettings(long guildId) {
		return cache.get(guildId, id -> applyOrDefault(getData(id), TicketSettings::new, defaultSettings));
	}

	private Map<String, Object> getData(long guildId) {
		return selectOne("SELECT * FROM %s WHERE (guildId=%d)".formatted(table, guildId), columns);
	}

	public void remove(long guildId) throws SQLException {
		invalidateCache(guildId);
		execute("DELETE FROM %s WHERE (guildId=%d)".formatted(table, guildId));
	}

	public void setRowText(long guildId, int row, String text) throws SQLException {
		if (row < 1 || row > 3)
			throw new IndexOutOfBoundsException(row);
		invalidateCache(guildId);
		execute("INSERT INTO %1$s(guildId, rowName%2$d) VALUES (%3$d, %4$s) ON CONFLICT(guildId) DO UPDATE SET rowName%2$d=%4$s".formatted(table, row, guildId, quote(text)));
	}

	public void setAutocloseTime(long guildId, int hours) throws SQLException {
		invalidateCache(guildId);
		execute("INSERT INTO %s(guildId, autocloseTime) VALUES (%d, %d) ON CONFLICT(guildId) DO UPDATE SET autocloseTime=%<d".formatted(table, guildId, hours));
	}

	public void setAutocloseLeft(long guildId, boolean close) throws SQLException {
		invalidateCache(guildId);
		execute("INSERT INTO %s(guildId, autocloseLeft) VALUES (%d, %d) ON CONFLICT(guildId) DO UPDATE SET autocloseLeft=%<d".formatted(table, guildId, close ? 1 : 0));
	}

	public void setTimeToReply(long guildId, int hours) throws SQLException {
		invalidateCache(guildId);
		execute("INSERT INTO %s(guildId, timeToReply) VALUES (%d, %d) ON CONFLICT(guildId) DO UPDATE SET timeToReply=%<d".formatted(table, guildId, hours));
	}

	public void setOtherRoles(long guildId, boolean otherRoles) throws SQLException {
		invalidateCache(guildId);
		execute("INSERT INTO %s(guildId, otherRole) VALUES (%d, %d) ON CONFLICT(guildId) DO UPDATE SET otherRole=%<d".formatted(table, guildId, otherRoles ? 1 : 0));
	}

	public void setSupportRoles(long guildId, @NotNull List<Long> roleIds) throws SQLException {
		invalidateCache(guildId);
		final String text = roleIds.stream().map(String::valueOf).collect(Collectors.joining(";"));
		execute("INSERT INTO %s(guildId, roleSupport) VALUES (%d, %s) ON CONFLICT(guildId) DO UPDATE SET roleSupport=%<s".formatted(table, guildId, quote(text)));
	}

	public void setDeletePings(long guildId, boolean deletePing) throws SQLException {
		invalidateCache(guildId);
		execute("INSERT INTO %s(guildId, deletePing) VALUES (%d, %d) ON CONFLICT(guildId) DO UPDATE SET deletePing=%<d".formatted(table, guildId, deletePing ? 1 : 0));
	}

	public void setAllowClose(long guildId, AllowClose value) throws SQLException {
		invalidateCache(guildId);
		execute("INSERT INTO %s(guildId, allowClose) VALUES (%d, %d) ON CONFLICT(guildId) DO UPDATE SET allowClose=%<d".formatted(table, guildId, value.getValue()));
	}

	public void setTranscript(long guildId, TranscriptsMode value) throws SQLException {
		invalidateCache(guildId);
		execute("INSERT INTO %s(guildId, transcripts) VALUES (%d, %d) ON CONFLICT(guildId) DO UPDATE SET transcripts=%<d".formatted(table, guildId, value.getValue()));
	}

	public void setZipline(long guildId, boolean zipline) throws SQLException {
		invalidateCache(guildId);
		execute("INSERT INTO %s(guildId, zipline) VALUES (%d, %d) ON CONFLICT(guildId) DO UPDATE SET zipline=%<d".formatted(table, guildId, zipline ? 1 : 0));
	}

	public void setDelayRolePing(long guildId, boolean delayRolePing) throws SQLException {
		invalidateCache(guildId);
		execute("INSERT INTO %s(guildId, delayRolePing) VALUES (%d, %d) ON CONFLICT(guildId) DO UPDATE SET delayRolePing=%<d".formatted(table, guildId, delayRolePing ? 1 : 0));
	}


	/** @param channelId channel where role requests are announced to reviewers, {@code null} to ping them in the ticket */
	public void setTriageChannel(long guildId, @Nullable Long channelId) throws SQLException {
		invalidateCache(guildId);
		execute("INSERT INTO %s(guildId, triageChannel) VALUES (%d, %s) ON CONFLICT(guildId) DO UPDATE SET triageChannel=%<s".formatted(table, guildId, channelId == null ? "NULL" : channelId));
	}

	/** @param minutes how long a request may wait or sit idle with its reviewer before reviewers are reminded, {@code 0} - off */
	public void setClaimTimeout(long guildId, int minutes) throws SQLException {
		invalidateCache(guildId);
		execute("INSERT INTO %s(guildId, claimTimeout) VALUES (%d, %d) ON CONFLICT(guildId) DO UPDATE SET claimTimeout=%<d".formatted(table, guildId, minutes));
	}

	/** @param ratings ask the author to rate the support once a ticket is closed */
	public void setRatings(long guildId, boolean ratings) throws SQLException {
		invalidateCache(guildId);
		execute("INSERT INTO %s(guildId, ratings) VALUES (%d, %d) ON CONFLICT(guildId) DO UPDATE SET ratings=%<d".formatted(table, guildId, ratings ? 1 : 0));
	}

	/** @param minutes how long a ticket may wait for its first staff reply before support is pinged again, {@code 0} - off */
	public void setReplyReminder(long guildId, int minutes) throws SQLException {
		invalidateCache(guildId);
		execute("INSERT INTO %s(guildId, replyReminder) VALUES (%d, %d) ON CONFLICT(guildId) DO UPDATE SET replyReminder=%<d".formatted(table, guildId, minutes));
	}

	private void invalidateCache(long guildId) {
		cache.invalidate(guildId);
	}

	public static class TicketSettings {
		private final int autocloseTime, timeToReply, claimTimeout, replyReminder;
		private final Long triageChannelId;
		private final boolean autocloseLeft, otherRoles, deletePings, delayRolePing, zipline, ratings;
		private final List<String> rowText;
		private final List<Long> roleSupportIds;
		private final AllowClose allowClose;
		private final TranscriptsMode transcriptsMode;

		public TicketSettings() {
			this.autocloseTime = 0;
			this.autocloseLeft = false;
			this.timeToReply = 0;
			this.otherRoles = true;
			this.rowText = Collections.nCopies(3, "Select roles");
			this.roleSupportIds = List.of();
			this.deletePings = true;
			this.allowClose = AllowClose.EVERYONE;
			this.transcriptsMode = TranscriptsMode.EXCEPT_ROLES;
			this.delayRolePing = false;
			this.zipline = false;
			this.triageChannelId = null;
			this.claimTimeout = 0;
			this.ratings = false;
			this.replyReminder = 0;
		}

		public TicketSettings(Map<String, Object> data) {
			this.autocloseTime = getOrDefault(data.get("autocloseTime"), 0);
			this.autocloseLeft = getOrDefault(data.get("autocloseLeft"), 0) == 1;
			this.timeToReply = getOrDefault(data.get("timeToReply"), 0);
			this.otherRoles = getOrDefault(data.get("otherRole"), 0) == 1;
			this.rowText = List.of(
				getOrDefault(data.get("rowName1"), "Select roles"),
				getOrDefault(data.get("rowName2"), "Select roles"),
				getOrDefault(data.get("rowName3"), "Select roles")
			);
			this.roleSupportIds = resolveOrDefault(
				data.get("roleSupport"),
				obj -> {
					String value = String.valueOf(obj);
					if (value.isBlank()) return List.of();
					return Stream.of(value.split(";"))
						.map(Long::parseLong)
						.toList();
					},
				List.of()
			);
			this.deletePings = getOrDefault(data.get("deletePing"), 1) == 1;
			this.allowClose = AllowClose.valueOf(getOrDefault(data.get("allowClose"), AllowClose.EVERYONE.value));
			this.transcriptsMode = TranscriptsMode.valueOf(getOrDefault(data.get("transcripts"), TranscriptsMode.EXCEPT_ROLES.value));
			this.delayRolePing = getOrDefault(data.get("delayRolePing"), 0) == 1;
			this.zipline = getOrDefault(data.get("zipline"), 0) == 1;
			this.triageChannelId = data.get("triageChannel") == null ? null : getOrDefault(data.get("triageChannel"), 0L);
			this.claimTimeout = getOrDefault(data.get("claimTimeout"), 0);
			this.ratings = getOrDefault(data.get("ratings"), 0) == 1;
			this.replyReminder = getOrDefault(data.get("replyReminder"), 0);
		}

		/** Channel where role requests are announced, {@code null} if reviewers are pinged in the ticket instead. */
		@Nullable
		public Long getTriageChannelId() {
			return triageChannelId;
		}

		/** Minutes a request may wait or sit idle with its reviewer, {@code 0} when off. */
		public int getClaimTimeoutMinutes() {
			return claimTimeout;
		}

		public boolean ratingsEnabled() {
			return ratings;
		}

		/** Minutes a ticket may wait for its first staff reply, {@code 0} when off. */
		public int getReplyReminderMinutes() {
			return replyReminder;
		}

		public Duration getAutocloseTime() {
			return Duration.ofHours(autocloseTime);
		}

		public boolean autocloseLeftEnabled() {
			return autocloseLeft;
		}

		public Duration getTimeToReply() {
			return Duration.ofHours(timeToReply);
		}

		public boolean otherRoleEnabled() {
			return otherRoles;
		}

		@NotNull
		public String getRowText(int n) {
			if (n < 1 || n > 3)
				throw new IndexOutOfBoundsException(n);
			return rowText.get(n-1);
		}

		@NotNull
		public List<Long> getRoleSupportIds() {
			return roleSupportIds;
		}

		public boolean deletePingsEnabled() {
			return deletePings;
		}

		public boolean delayRolePingEnabled() {
			return delayRolePing;
		}

		/**
		 * Upload transcripts (and their avatars) to Zipline. Only has effect if Zipline is configured.
		 */
		public boolean ziplineEnabled() {
			return zipline;
		}

		@NotNull
		public AllowClose getAllowClose() {
			return allowClose;
		}

		@NotNull
		public TranscriptsMode getTranscriptsMode() {
			return transcriptsMode;
		}
	}

	public enum AllowClose {
		EVERYONE(0),
		SUPPORT_PERMISSION(1),
		DIRECT_SUPPORT_ROLES(2);

		private final int value;
		private final static Map<Integer, AllowClose> BY_VALUE = new HashMap<>(values().length);

		static {
			for (AllowClose c : values()) {
				BY_VALUE.put(c.value, c);
			}
		}

		AllowClose(int value) {
			this.value = value;
		}

		public int getValue() {
			return value;
		}

		public static AllowClose valueOf(int value) {
			return BY_VALUE.get(value);
		}
	}

	public enum TranscriptsMode {
		ALL(0),
		EXCEPT_ROLES(1),
		NONE(2);

		private final int value;
		private final static Map<Integer, TranscriptsMode> BY_VALUE = new HashMap<>(values().length);

		static {
			for (TranscriptsMode c : values()) {
				BY_VALUE.put(c.value, c);
			}
		}

		TranscriptsMode(int value) {
			this.value = value;
		}

		public int getValue() {
			return value;
		}

		public static TranscriptsMode valueOf(int value) {
			return BY_VALUE.get(value);
		}
	}

}
