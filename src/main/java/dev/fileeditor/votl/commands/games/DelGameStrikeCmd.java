package dev.fileeditor.votl.commands.games;

import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import dev.fileeditor.votl.base.command.SlashCommand;
import dev.fileeditor.votl.base.command.SlashCommandEvent;
import dev.fileeditor.votl.objects.AccessPermission;
import dev.fileeditor.votl.objects.CmdModule;
import dev.fileeditor.votl.objects.constants.CmdCategory;
import dev.fileeditor.votl.objects.constants.Constants;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.ChannelType;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;

public class DelGameStrikeCmd extends SlashCommand {

	public DelGameStrikeCmd() {
		this.name = "delgamestrike";
		this.path = "bot.games.delgamestrike";
		this.options = List.of(
			new OptionData(OptionType.CHANNEL, "channel", lu.getText(path+".channel.help"), true)
				.setChannelTypes(ChannelType.TEXT),
			new OptionData(OptionType.USER, "member", lu.getText(path+".member.help"), true)
		);
		this.category = CmdCategory.GAMES;
		this.module = CmdModule.GAMES;
		this.requiredPermission = AccessPermission.CMD_DEL_GAME_STRIKE;
		addMiddlewares(
			"throttle:guild,2,20"
		);
	}

	@Override
	protected void execute(SlashCommandEvent event) {
		assert event.getGuild() != null;
		GuildChannel channel = event.optGuildChannel("channel");
		assert channel != null;
		Integer maxStrikes = bot.getDBUtil().games.getMaxStrikes(channel.getIdLong());
		if (maxStrikes == null) {
			editError(event, path+".bad_channel", "Channel: %s".formatted(channel.getAsMention()));
			return;
		}
		User tu = event.optUser("member");
		if (tu == null || tu.isBot()) {
			editError(event, "errors.option.user");
			return;
		}

		long channelId = channel.getIdLong();
		Integer strikeCount = bot.getDBUtil().games.countStrikes(channelId, tu.getIdLong());
		if (strikeCount == null || strikeCount <= 0) {
			editError(event, path+".no_strikes");
			return;
		}

		final int newCount = strikeCount - 1;
		// Lift the restriction first, the ban flag is lost together with the row when the last strike is removed
		final var unban = newCount < maxStrikes
			? bot.getStrikeUtil().unbanGame(channel, tu.getIdLong())
			: CompletableFuture.completedFuture(true);

		unban.thenAccept(lifted -> {
			if (!lifted) {
				editError(event, path+".unban_failed");
				return;
			}
			try {
				bot.getDBUtil().games.removeStrike(channelId, tu.getIdLong());
			} catch (SQLException e) {
				editErrorDatabase(event, e, "game remove strike");
				return;
			}

			editEmbed(event, bot.getEmbedUtil().getEmbed(Constants.COLOR_SUCCESS)
				.setDescription(lu.getGuildText(event, path+".done", tu.getAsMention(), channel.getAsMention(), newCount, maxStrikes))
				.build());
		});
	}

}
