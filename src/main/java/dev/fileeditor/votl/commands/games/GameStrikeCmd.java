package dev.fileeditor.votl.commands.games;

import java.sql.SQLException;
import java.time.Instant;
import java.util.List;

import dev.fileeditor.votl.base.command.SlashCommand;
import dev.fileeditor.votl.base.command.SlashCommandEvent;
import dev.fileeditor.votl.objects.AccessPermission;
import dev.fileeditor.votl.objects.CmdModule;
import dev.fileeditor.votl.objects.constants.CmdCategory;
import dev.fileeditor.votl.objects.constants.Constants;
import dev.fileeditor.votl.objects.constants.Limits;
import dev.fileeditor.votl.utils.CaseProofUtil;
import dev.fileeditor.votl.utils.StrikeUtil;
import dev.fileeditor.votl.utils.database.managers.CaseManager;
import dev.fileeditor.votl.utils.exception.AttachmentParseException;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.ChannelType;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;

public class GameStrikeCmd extends SlashCommand {

	public GameStrikeCmd() {
		this.name = "gamestrike";
		this.path = "bot.games.gamestrike";
		this.options = List.of(
			new OptionData(OptionType.CHANNEL, "channel", lu.getText(path+".channel.help"), true)
				.setChannelTypes(ChannelType.TEXT),
			new OptionData(OptionType.USER, "member", lu.getText(path+".member.help"), true),
			new OptionData(OptionType.STRING, "reason", lu.getText(path+".reason.help"), true)
				.setMaxLength(Limits.REASON_CHARS),
			new OptionData(OptionType.ATTACHMENT, "proof", lu.getText(path+".proof.help"))
		);
		this.category = CmdCategory.GAMES;
		this.module = CmdModule.GAMES;
		this.requiredPermission = AccessPermission.CMD_GAME_STRIKE;
		addMiddlewares(
			"throttle:user,1,10",
			"throttle:guild,2,20"
		);
	}

	@Override
	protected void execute(SlashCommandEvent event) {
		var guild = event.getGuild();
		assert guild != null && event.getMember() != null;
		GuildChannel channel = event.optGuildChannel("channel");
		assert channel != null;

		long channelId = channel.getIdLong();
		final Integer maxStrikes = bot.getDBUtil().games.getMaxStrikes(channelId);
		if (maxStrikes == null) {
			editError(event, path+".error_channel", "Channel: %s".formatted(channel.getAsMention()));
			return;
		}

		// Member check
		Member target = event.optMember("member");
		if (target == null) {
			editError(event, "errors.option.member");
			return;
		}
		final String error = bot.getStrikeUtil().validateTarget(guild, event.getMember(), target);
		if (error != null) {
			editError(event, error);
			return;
		}

		// Check strike cooldown
		final Instant cooldown = bot.getStrikeUtil().getGameCooldownEnd(guild, channelId, target);
		if (cooldown != null) {
			editEmbed(event, bot.getStrikeUtil().cooldownEmbed(lu.getLocale(event), cooldown));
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
		final StrikeUtil.GameStrikeResult result;
		try {
			result = bot.getStrikeUtil().issueGameStrike(guild, channel, event.getMember(), target, reason, maxStrikes);
		} catch (SQLException e) {
			editErrorDatabase(event, e, "game add strike");
			return;
		}
		final CaseManager.CaseData strikeData = result.caseData();

		// Log
		bot.getGuildLogger().mod.onNewCase(guild, target.getUser(), strikeData, proofData, result.strikeCount()+"/"+maxStrikes);

		// Reply
		editEmbed(event, bot.getEmbedUtil().getEmbed(Constants.COLOR_SUCCESS)
			.setDescription(lu.getGuildText(event, path+".done", target.getAsMention(), channel.getAsMention()))
			.setFooter("#"+strikeData.getLocalId())
			.build());
	}
}