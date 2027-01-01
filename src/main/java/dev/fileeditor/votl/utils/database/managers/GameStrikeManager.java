package dev.fileeditor.votl.utils.database.managers;

import dev.fileeditor.votl.utils.database.ConnectionUtil;
import dev.fileeditor.votl.utils.database.LiteBase;
import org.jetbrains.annotations.Nullable;

import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Set;

public class GameStrikeManager extends LiteBase {

	private final String channels = "gameChannels";
	private final String strikes = "gameStrikes";

	public GameStrikeManager(ConnectionUtil cu) {
		super(cu, null);
	}

	public void removeGuild(long guildId) throws SQLException {
		execute("DELETE FROM gameChannels WHERE (guildId=%s); DELETE FROM gameStrikes WHERE (guildId=%<s)".formatted(guildId));
	}

	public void removeChannel(long channelId) throws SQLException {
		execute("DELETE FROM gameChannels WHERE (channelId=%s); DELETE FROM gameStrikes WHERE (channelId=%<s)".formatted(channelId));
	}

	// Channels
	public void addChannel(long guildId, long channelId, int maxStrikes) throws SQLException {
		execute("INSERT INTO %s(guildId, channelId, maxStrikes) VALUES (%s, %s, %s)".formatted(channels, guildId, channelId, maxStrikes));
	}

	public Integer getMaxStrikes(long channelId) {
		return selectOne("SELECT maxStrikes FROM %s WHERE (channelId=%s)".formatted(channels, channelId), "maxStrikes", Integer.class);
	}

	public List<Long> getChannels(long guildId) {
		return select("SELECT channelId FROM %s WHERE (guildId=%s)".formatted(channels, guildId), "channelId", Long.class);
	}

	public int countChannels(long guildId) {
		return count("SELECT COUNT(*) FROM %s WHERE (guildId=%s)".formatted(channels, guildId));
	}

	// Strikes
	public void addStrike(long guildId, long channelId, long userId) throws SQLException {
		execute("INSERT INTO %s(guildId, channelId, userId, count, lastUpdate) VALUES (%s, %s, %s, 1, %s) ON CONFLICT(channelId, userId) DO UPDATE SET count=count+1, lastUpdate=%<s".formatted(
			strikes, guildId, channelId, userId, Instant.now().getEpochSecond()
		));
	}

	@Nullable
	public Instant getLastUpdate(long channelId, long userId) {
		Long data = selectOne("SELECT lastUpdate FROM %s WHERE (channelId=%s AND userId=%s)".formatted(strikes, channelId, userId), "lastUpdate", Long.class);
		return data==null ? null : Instant.ofEpochSecond(data);
	}

	public Integer countStrikes(long channelId, long userId) {
		return selectOne("SELECT count FROM %s WHERE (channelId=%s AND userId=%s)".formatted(strikes, channelId, userId), "count", Integer.class);
	}

	// Bans: persisted state of the channel restriction, the channel permission override follows it
	public void setBanned(long channelId, long userId, boolean banned) throws SQLException {
		execute("UPDATE %s SET banned=%s WHERE (channelId=%s AND userId=%s)".formatted(strikes, banned ? 1 : 0, channelId, userId));
	}

	public boolean isBanned(long channelId, long userId) {
		Integer data = selectOne("SELECT banned FROM %s WHERE (channelId=%s AND userId=%s)".formatted(strikes, channelId, userId), "banned", Integer.class);
		return data != null && data == 1;
	}

	/** Users restricted in the channel. */
	public List<Long> getBannedUsers(long channelId) {
		return select("SELECT userId FROM %s WHERE (channelId=%s AND banned=1)".formatted(strikes, channelId), "userId", Long.class);
	}

	/** Channels of the guild where the user is restricted. */
	public List<Long> getBannedChannels(long guildId, long userId) {
		return select("SELECT channelId FROM %s WHERE (guildId=%s AND userId=%s AND banned=1)".formatted(strikes, guildId, userId), "channelId", Long.class);
	}

	/** All bans of the bot as pairs of channel and user ids. */
	public List<long[]> getAllBans() {
		return select("SELECT channelId, userId FROM %s WHERE (banned=1)".formatted(strikes), Set.of("channelId", "userId")).stream()
			.map(row -> new long[]{ ((Number) row.get("channelId")).longValue(), ((Number) row.get("userId")).longValue() })
			.toList();
	}

	public void clearStrikes(long channelId, long userId) throws SQLException {
		execute("DELETE FROM %s WHERE (channelId=%s AND userId=%s)".formatted(strikes, channelId, userId));
	}

	public void removeStrike(long channelId, long userId) throws SQLException {
		execute("UPDATE %s SET count=count-1 WHERE (channelId=%s AND userId=%s); DELETE FROM %s WHERE (channelId=%s AND userId=%s AND count<=0)".formatted(
			strikes, channelId, userId, strikes, channelId, userId
		));
	}

}