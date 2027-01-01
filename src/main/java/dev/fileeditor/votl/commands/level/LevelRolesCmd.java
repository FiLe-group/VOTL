package dev.fileeditor.votl.commands.level;

import dev.fileeditor.votl.base.command.SlashCommand;
import dev.fileeditor.votl.base.command.SlashCommandEvent;
import dev.fileeditor.votl.objects.AccessPermission;
import dev.fileeditor.votl.objects.ExpType;
import dev.fileeditor.votl.objects.constants.Limits;
import dev.fileeditor.votl.objects.constants.CmdCategory;
import dev.fileeditor.votl.objects.constants.Constants;
import dev.fileeditor.votl.utils.database.managers.LevelRolesManager;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public class LevelRolesCmd extends SlashCommand {

	public LevelRolesCmd() {
		this.name = "level_roles";
		this.path = "bot.level.level_roles";
		this.children = new SlashCommand[]{
			new SetLevelRoles(), new RemoveLevelRoles(), new ViewLevelRoles(),
		};
		this.category = CmdCategory.LEVELS;
		this.requiredPermission = AccessPermission.ADMIN;
	}

	@Override
	protected void execute(SlashCommandEvent event) {}

	private class SetLevelRoles extends SlashCommand {
		public SetLevelRoles() {
			this.name = "set";
			this.path = "bot.level.level_roles.set";
			this.options = List.of(
				new OptionData(OptionType.INTEGER, "level", lu.getText(path+".level.help"), true)
					.setRequiredRange(1, 10_000),
				new OptionData(OptionType.ROLE, "role", lu.getText(path+".role.help"), true),
				new OptionData(OptionType.INTEGER, "type", lu.getText(path+".type.help"), true)
					.addChoice("ALL", 0)
					.addChoice("Text levels", 1)
					.addChoice("Voice levels", 2)
			);
		}

		@Override
		protected void execute(SlashCommandEvent event) {
			assert event.getGuild() != null && event.getMember() != null;
			int level = event.optInteger("level");
			Role role = event.optRole("role");
			if (role == null) {
				editError(event, "errors.option.role");
				return;
			}

			String denyReason = bot.getCheckUtil().denyRole(role, event.getGuild(), event.getMember(), true);
			if (denyReason != null) {
				editError(event, "errors.option.role_interact", denyReason);
				return;
			}
			int typeValue = event.optInteger("type", 0);
			ExpType type = ExpType.values()[typeValue];
			LevelRolesManager.LevelRoleData data = bot.getDBUtil().levelRoles.getAllLevels(event.getGuild().getIdLong());
			// Replacing an existing entry does not add to the count
			if (!data.exists(level, type) && data.size() >= Limits.LEVEL_ROLES) {
				editErrorLimit(event, "level roles", Limits.LEVEL_ROLES);
				return;
			}

			try {
				bot.getDBUtil().levelRoles.add(event.getGuild().getIdLong(), level, role.getId(), type);
			} catch (SQLException ex) {
				editErrorDatabase(event, ex, "level roles set");
				return;
			}
			bot.getGuildLogger().botLogs.onLevelRoleSet(event.getGuild(), event.getUser(), level, role, type);

			editEmbed(event, bot.getEmbedUtil().getEmbed(Constants.COLOR_SUCCESS)
				.setDescription(lu.getGuildText(event, path+".done", role.getAsMention(), level))
				.build()
			);
		}
	}

	private class RemoveLevelRoles extends SlashCommand {
		public RemoveLevelRoles() {
			this.name = "remove";
			this.path = "bot.level.level_roles.remove";
			this.options = List.of(
				new OptionData(OptionType.INTEGER, "level", lu.getText(path+".level.help"), true)
					.setRequiredRange(1, 10_000),
				new OptionData(OptionType.INTEGER, "type", lu.getText(path+".type.help"))
					.addChoice("ALL", 0)
					.addChoice("Text levels", 1)
					.addChoice("Voice levels", 2)
			);
		}

		@Override
		protected void execute(SlashCommandEvent event) {
			assert event.getGuild() != null;
			int level = event.optInteger("level");

			// Without a type, every entry at this level is removed
			ExpType type = event.hasOption("type") ? ExpType.values()[event.optInteger("type")] : null;

			LevelRolesManager.LevelRoleData data = bot.getDBUtil().levelRoles.getAllLevels(event.getGuild().getIdLong());
			if (type == null ? !data.existsAtLevel(level) : !data.exists(level, type)) {
				editError(event, path+".empty");
				return;
			}

			try {
				bot.getDBUtil().levelRoles.remove(event.getGuild().getIdLong(), level, type);
			} catch (SQLException ex) {
				editErrorDatabase(event, ex, "level roles remove");
				return;
			}
			bot.getGuildLogger().botLogs.onLevelRoleRemoved(event.getGuild(), event.getUser(), level);

			editEmbed(event, bot.getEmbedUtil().getEmbed(Constants.COLOR_SUCCESS)
				.setDescription(lu.getGuildText(event, path+".done", level))
				.build()
			);
		}
	}

	private class ViewLevelRoles extends SlashCommand {
		public ViewLevelRoles() {
			this.name = "view";
			this.path = "bot.level.level_roles.view";
			this.ephemeral = true;
		}

		@Override
		protected void execute(SlashCommandEvent event) {
			assert event.getGuild() != null;
			LevelRolesManager.LevelRoleData data = bot.getDBUtil().levelRoles.getAllLevels(event.getGuild().getIdLong());
			if (data.isEmpty()) {
				editError(event, path+".empty");
				return;
			}

			StringBuilder response = new StringBuilder();
			appendRoles(response, "All", data.getRoles(ExpType.TOTAL));
			appendRoles(response, "Text", data.getRoles(ExpType.TEXT));
			appendRoles(response, "Voice", data.getRoles(ExpType.VOICE));

			editEmbed(event, bot.getEmbedUtil().getEmbed()
				.setTitle(lu.getGuildText(event, path+".title"))
				.setDescription(response.toString())
				.build()
			);
		}

		private void appendRoles(StringBuilder response, String title, Map<Integer, Set<Long>> roles) {
			if (!response.isEmpty()) response.append("\n\n");
			response.append("**").append(title).append(":**");
			if (roles.isEmpty()) {
				response.append("\n*none*");
				return;
			}
			roles.forEach((level, roleIds) ->
				response.append("\n> `%5d` - ".formatted(level))
					.append(roleIds.stream().map("<@&%s>"::formatted).collect(Collectors.joining(", ")))
			);
		}
	}

}
