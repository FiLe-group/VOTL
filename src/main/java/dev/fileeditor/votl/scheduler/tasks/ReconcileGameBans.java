package dev.fileeditor.votl.scheduler.tasks;

import dev.fileeditor.votl.App;
import dev.fileeditor.votl.contracts.scheduler.Task;
import dev.fileeditor.votl.utils.StrikeUtil;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.PermissionOverride;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;

/**
 * Brings game channels in line with the saved ban flags, restoring restrictions that were lost
 * (override edited, permissions synced with the category, or the first apply failed).
 */
public class ReconcileGameBans implements Task {

	@Override
	public void handle(App bot) {
		for (long[] ban : bot.getDBUtil().games.getAllBans()) {
			final GuildChannel channel = bot.JDA.getChannelById(GuildChannel.class, ban[0]);
			if (channel == null) continue;
			// Users who left have no member to restrict, the ban is restored when they rejoin
			final Member member = channel.getGuild().getMemberById(ban[1]);
			if (member == null) continue;

			final PermissionOverride override = channel.getPermissionContainer().getPermissionOverride(member);
			if (override != null && (override.getDeniedRaw() & StrikeUtil.GAME_DENY_PERMS) == StrikeUtil.GAME_DENY_PERMS) continue;

			bot.getStrikeUtil().applyGameBan(channel, member);
		}
	}

}
