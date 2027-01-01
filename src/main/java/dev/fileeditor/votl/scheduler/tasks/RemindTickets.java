package dev.fileeditor.votl.scheduler.tasks;

import dev.fileeditor.votl.App;
import dev.fileeditor.votl.contracts.scheduler.Task;

/**
 * Role requests that wait for a reviewer get a reminder, and ones whose reviewer went quiet are given back.
 * Support is reminded about other tickets that nobody replied to.
 */
public class RemindTickets implements Task {

	@Override
	public void handle(App bot) {
		bot.getTicketUtil().checkRoleTickets();
		bot.getTicketUtil().checkUnansweredTickets();
	}

}
