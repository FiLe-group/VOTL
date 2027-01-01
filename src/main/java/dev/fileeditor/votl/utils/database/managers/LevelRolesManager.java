package dev.fileeditor.votl.utils.database.managers;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import dev.fileeditor.votl.objects.ExpType;
import dev.fileeditor.votl.objects.constants.Constants;
import dev.fileeditor.votl.utils.database.ConnectionUtil;
import dev.fileeditor.votl.utils.database.LiteBase;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.sql.SQLException;
import java.util.*;
import java.util.function.LongPredicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static dev.fileeditor.votl.utils.CastUtil.requireNonNull;

public class LevelRolesManager extends LiteBase {
	// cache
	@SuppressWarnings("NullableProblems")
	private final Cache<Long, LevelRoleData> cache = Caffeine.newBuilder()
		.maximumSize(Constants.DEFAULT_CACHE_SIZE)
		.build();

	public LevelRolesManager(ConnectionUtil cu) {
		super(cu, "levelRoles");
	}

	public void add(long guildId, int level, String roleIds, ExpType type) throws SQLException {
		execute("INSERT INTO %s(guildId, level, roles, type) VALUES (%d, %d, %s, %d) ON CONFLICT(guildId, level, type) DO UPDATE SET roles=%4$s"
			.formatted(table, guildId, level, quote(roleIds), type.ordinal()));
		invalidateCache(guildId);
	}

	public void removeGuild(long guildId) throws SQLException {
		execute("DELETE FROM %s WHERE (guildId=%d)".formatted(table, guildId));
		invalidateCache(guildId);
	}

	/**
	 * @param type entry to remove, or {@code null} to remove every type at this level
	 */
	public void remove(long guildId, int level, @Nullable ExpType type) throws SQLException {
		String typeFilter = type == null ? "" : " AND type=%d".formatted(type.ordinal());
		execute("DELETE FROM %s WHERE (guildId=%d AND level=%d%s)".formatted(table, guildId, level, typeFilter));
		invalidateCache(guildId);
	}

	@NotNull
	public LevelRoleData getAllLevels(long guildId) {
		return Objects.requireNonNullElse(cache.get(guildId, this::getData), new LevelRoleData());
	}

	private LevelRoleData getData(long guildId) {
		List<Map<String, Object>> data = select("SELECT * FROM %s WHERE (guildId=%d)".formatted(table, guildId), Set.of("level", "roles", "type"));
		if (data.isEmpty()) return new LevelRoleData();
		return new LevelRoleData(data);
	}

	private void invalidateCache(long guildId) {
		cache.invalidate(guildId);
	}

	/**
	 * Level roles of one guild. Entries of type {@link ExpType#TOTAL} apply to both text and voice levels.
	 */
	public static class LevelRoleData {
		// type -> level -> roles
		private final Map<ExpType, NavigableMap<Integer, Set<Long>>> entries = new EnumMap<>(ExpType.class);

		public LevelRoleData() {
			for (ExpType type : ExpType.values()) {
				entries.put(type, new TreeMap<>());
			}
		}

		public LevelRoleData(List<Map<String, Object>> data) {
			this();
			data.forEach(map -> {
				int typeValue = requireNonNull(map.get("type"));
				int level = requireNonNull(map.get("level"));
				Set<Long> roleIds = Stream.of(String.valueOf(map.get("roles")).split(";"))
					.map(Long::parseLong)
					.collect(Collectors.toSet());
				entries.get(ExpType.values()[typeValue]).put(level, roleIds);
			});
		}

		/** Roles of this type only, sorted by level. */
		public NavigableMap<Integer, Set<Long>> getRoles(ExpType type) {
			return Collections.unmodifiableNavigableMap(entries.get(type));
		}

		/**
		 * Roles a member should have at these levels.
		 * <p>
		 * Stacking - every role of every reached level.<br>
		 * Replacing - a higher level's role replaces the lower ones, which are to be removed.
		 * Only text and voice roles do not replace each other.<br>
		 * Roles of levels that are not reached are never part of the result.
		 * @param assignable roles that can be given - others are ignored, so that a level
		 * whose roles cannot be given does not replace the one below it
		 */
		public RoleSelection select(int textLevel, int voiceLevel, boolean replace, LongPredicate assignable) {
			List<Entry> reached = new ArrayList<>();
			entries.forEach((type, levels) -> {
				int memberLevel = switch (type) {
					case TEXT -> textLevel;
					case VOICE -> voiceLevel;
					case TOTAL -> Math.max(textLevel, voiceLevel);
				};
				levels.headMap(memberLevel, true).forEach((level, roleIds) -> {
					Set<Long> usable = roleIds.stream().filter(assignable::test).collect(Collectors.toSet());
					if (!usable.isEmpty()) reached.add(new Entry(level, type, usable));
				});
			});
			// Highest first, so each entry is compared with those that are kept above it
			reached.sort(Comparator.comparingInt(Entry::level).reversed());

			List<Entry> kept = new ArrayList<>();
			Set<Long> keep = new HashSet<>();
			Set<Long> drop = new HashSet<>();
			for (Entry entry : reached) {
				if (replace && kept.stream().anyMatch(higher -> higher.replaces(entry))) {
					drop.addAll(entry.roleIds());
				} else {
					kept.add(entry);
					keep.addAll(entry.roleIds());
				}
			}
			// Same role may be set at several levels
			drop.removeAll(keep);
			return new RoleSelection(keep, drop);
		}

		private record Entry(int level, ExpType type, Set<Long> roleIds) {
			boolean replaces(Entry other) {
				return level > other.level && (type == other.type || type == ExpType.TOTAL || other.type == ExpType.TOTAL);
			}
		}

		public boolean exists(int level, ExpType type) {
			return entries.get(type).containsKey(level);
		}

		public boolean existsAtLevel(int level) {
			return entries.values().stream().anyMatch(levels -> levels.containsKey(level));
		}

		/** Number of configured entries. */
		public int size() {
			return entries.values().stream().mapToInt(Map::size).sum();
		}

		public boolean isEmpty() {
			return size() == 0;
		}
	}

	public record RoleSelection(Set<Long> keep, Set<Long> drop) {}
}
