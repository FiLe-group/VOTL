package dev.fileeditor.votl.commands.strike;

import java.sql.SQLException;
import java.time.Instant;
import java.util.List;

import dev.fileeditor.votl.base.command.SlashCommand;
import dev.fileeditor.votl.base.command.SlashCommandEvent;
import dev.fileeditor.votl.objects.CaseType;
import dev.fileeditor.votl.objects.AccessPermission;
import dev.fileeditor.votl.objects.CmdModule;
import dev.fileeditor.votl.objects.constants.CmdCategory;
import dev.fileeditor.votl.objects.constants.Constants;
import dev.fileeditor.votl.objects.constants.Limits;
import dev.fileeditor.votl.utils.CaseProofUtil;
import dev.fileeditor.votl.utils.database.managers.CaseManager.CaseData;
import dev.fileeditor.votl.utils.exception.AttachmentParseException;

import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.MessageEmbed.Field;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.Command.Choice;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.utils.TimeFormat;

public class StrikeCmd extends SlashCommand {

	public StrikeCmd() {
		this.name = "strike";
		this.path = "bot.moderation.strike";
		this.options = List.of(
			new OptionData(OptionType.USER, "member", lu.getText(path+".member.help"), true),
			new OptionData(OptionType.INTEGER, "severity", lu.getText(path+".severity.help"), true).addChoices(
				new Choice(lu.getText(path+".severity.minor"), 1).setNameLocalizations(lu.getLocaleMap(path+".severity.minor")),
				new Choice(lu.getText(path+".severity.severe"), 2).setNameLocalizations(lu.getLocaleMap(path+".severity.severe")),
				new Choice(lu.getText(path+".severity.extreme"), 3).setNameLocalizations(lu.getLocaleMap(path+".severity.extreme"))
			),
			new OptionData(OptionType.STRING, "reason", lu.getText(path+".reason.help"), true)
				.setMaxLength(Limits.REASON_CHARS),
			new OptionData(OptionType.ATTACHMENT, "proof", lu.getText(path+".proof.help"))
		);
		this.category = CmdCategory.MODERATION;
		this.module = CmdModule.STRIKES;
		this.requiredPermission = AccessPermission.CMD_STRIKE;
		addMiddlewares(
			"throttle:user,1,10",
			"throttle:guild,2,20"
		);
	}

	@Override
	protected void execute(SlashCommandEvent event) {
		Guild guild = event.getGuild();
		assert guild != null;
		// Check member
		Member target = event.optMember("member");
		if (target == null) {
			editError(event, "errors.option.member");
			return;
		}
		Member mod = event.getMember();
		assert mod != null;
		if (target.getUser().isBot()
			|| target.equals(guild.getSelfMember())
			|| target.equals(mod)) {
			editError(event, "errors.option.user_self");
			return;
		}
		if (!guild.getSelfMember().canInteract(target)
			|| !mod.canInteract(target)) {
			editError(event, "errors.option.member_interact");
			return;
		}

		// Check if target has strike cooldown
		Instant cooldown = bot.getStrikeUtil().getCooldownEnd(guild, target);
		if (cooldown != null) {
			editEmbed(event, bot.getEmbedUtil().getEmbed(Constants.COLOR_FAILURE)
				.setDescription(lu.getGuildText(event, path+".cooldown", TimeFormat.RELATIVE.format(cooldown)))
				.build()
			);
			return;
		}

		// Get proof
		final CaseProofUtil.ProofData proofData;
		try {
			proofData = CaseProofUtil.getData(event);
		} catch (AttachmentParseException e) {
			editError(event, e.getPath(), e.getMessage());
			return;
		}

		String reason = bot.getModerationUtil().parseReasonMentions(event);
		Integer strikeAmount = event.optInteger("severity", 1);
		CaseType type = CaseType.byType(20 + strikeAmount);

		// inform
		bot.getStrikeUtil().informTarget(guild, target, mod.getUser(), type, reason, lu.getLocale(event));

		// add info to db
		CaseData caseData;
		try {
			caseData = bot.getDBUtil().cases.add(
				type, target.getIdLong(), target.getUser().getName(),
				mod.getIdLong(), mod.getUser().getName(),
				guild.getIdLong(), reason, null
			);
		} catch (SQLException ex) {
			editErrorDatabase(event, ex, "Failed to create new case.");
			return;
		}
		// add strikes
		final Field action;
		try {
			action = bot.getStrikeUtil().executeStrike(lu.getLocale(event), guild, target, strikeAmount, caseData.getRowId());
		} catch (Exception e) {
			editErrorOther(event, e.getMessage());
			return;
		}
		// log
		bot.getGuildLogger().mod.onNewCase(guild, target.getUser(), caseData, proofData).thenAccept(logUrl -> {
			// Add log url to db
			bot.getDBUtil().cases.setLogUrl(caseData.getRowId(), logUrl);
			// send reply
			EmbedBuilder builder = bot.getModerationUtil().actionEmbed(lu.getLocale(event), caseData.getLocalIdInt(),
				path+".success", type.getPath(), target.getUser(), mod.getUser(), reason, logUrl);
			if (action != null) builder.addField(action);

			editEmbed(event, builder.build());
		});
	}

}
