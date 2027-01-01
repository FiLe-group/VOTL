package dev.fileeditor.votl.scheduler.tasks;

import dev.fileeditor.votl.App;
import dev.fileeditor.votl.contracts.scheduler.Task;

/**
 * Unarchives threads of tickets that are not closed. Archive events are handled as they arrive,
 * this catches threads archived while the bot was offline.
 */
public class UnarchiveTickets implements Task {

	@Override
	public void handle(App bot) {
		// All open tickets, whether or not closure was requested or canceled
		bot.getDBUtil().tickets.getOpenChannelIds().forEach(channelId -> {
			if (bot.JDA.getGuildChannelById(channelId) == null) {
				bot.getTicketUtil().handleMissingChannel(channelId);
			}
		});
	}

}
