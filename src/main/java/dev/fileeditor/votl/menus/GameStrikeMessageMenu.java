package dev.fileeditor.votl.menus;

import dev.fileeditor.votl.base.command.MessageContextMenu;
import dev.fileeditor.votl.base.command.MessageContextMenuEvent;
import dev.fileeditor.votl.objects.AccessPermission;
import dev.fileeditor.votl.objects.CmdModule;

import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.exceptions.ErrorHandler;
import net.dv8tion.jda.api.requests.ErrorResponse;

/**
 * Game strikes the author of a message in a game channel: asks the moderator for a free-text reason,
 * then deletes the message, logs its content and issues the game strike.
 * <p>
 * The form is the first response to the interaction, so the interaction is not deferred.
 */
public class GameStrikeMessageMenu extends MessageContextMenu {

	public GameStrikeMessageMenu() {
		this.name = "game_strike_message";
		this.path = "menus.game_strike_message";
		this.module = CmdModule.GAMES;
		this.requiredPermission = AccessPermission.CMD_GAME_STRIKE;
		this.deferReply = false;
		addMiddlewares(
			"throttle:user,1,5"
		);
	}

	private static final String STRIKE_PATH = "menus.strike_message";

	@Override
	protected void execute(MessageContextMenuEvent event) {
		final Guild guild = event.getGuild();
		assert guild != null && event.getMember() != null;
		final Message target = event.getTarget();

		if (target.getAuthor().isBot() || target.isWebhookMessage() || target.getAuthor().isSystem()
			|| target.getAuthor().equals(event.getUser())) {
			event.replyEmbeds(bot.getEmbedUtil().getError(event, "errors.option.user_self")).setEphemeral(true).queue();
			return;
		}
		if (bot.getDBUtil().games.getMaxStrikes(target.getChannelIdLong()) == null) {
			event.replyEmbeds(bot.getEmbedUtil().getError(event, STRIKE_PATH+".not_game_channel")).setEphemeral(true).queue();
			return;
		}
		if (!guild.getSelfMember().hasPermission(event.getGuildChannel(), Permission.VIEW_CHANNEL, Permission.MESSAGE_MANAGE)) {
			event.replyEmbeds(bot.getEmbedUtil().getError(event, STRIKE_PATH+".no_delete")).setEphemeral(true).queue();
			return;
		}
		bot.getStrikeUtil().cacheMessage(target);
		event.replyModal(bot.getStrikeUtil().buildGameMessageModal(lu.getLocale(event), target))
			.queue(null, new ErrorHandler().ignore(ErrorResponse.UNKNOWN_INTERACTION));
	}

}
