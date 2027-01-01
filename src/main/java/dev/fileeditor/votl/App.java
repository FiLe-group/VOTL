package dev.fileeditor.votl;

import java.io.IOException;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.Executors;

import dev.fileeditor.votl.base.command.CommandClient;
import dev.fileeditor.votl.base.command.CommandClientBuilder;
import dev.fileeditor.votl.base.command.SlashCommand;
import dev.fileeditor.votl.base.waiter.EventWaiter;
import dev.fileeditor.votl.blacklist.Blacklist;
import dev.fileeditor.votl.contracts.scheduler.Job;
import dev.fileeditor.votl.listeners.*;
import dev.fileeditor.votl.menus.ActiveModlogsMenu;
import dev.fileeditor.votl.menus.GameStrikeMessageMenu;
import dev.fileeditor.votl.menus.ModlogsMenu;
import dev.fileeditor.votl.menus.ReportMenu;
import dev.fileeditor.votl.menus.StrikeMessageMenu;
import dev.fileeditor.votl.metrics.Metrics;
import dev.fileeditor.votl.metrics.MetricsRateLimiter;
import dev.fileeditor.votl.middleware.MiddlewareHandler;
import dev.fileeditor.votl.middleware.PermissionsCheck;
import dev.fileeditor.votl.middleware.ThrottleMiddleware;
import dev.fileeditor.votl.middleware.HasAccess;
import dev.fileeditor.votl.objects.ExitCodes;
import dev.fileeditor.votl.objects.constants.Constants;
import dev.fileeditor.votl.objects.constants.Names;
import dev.fileeditor.votl.scheduler.ScheduleHandler;
import dev.fileeditor.votl.utils.*;
import dev.fileeditor.votl.utils.database.DBUtil;
import dev.fileeditor.votl.utils.file.FileManager;
import dev.fileeditor.votl.utils.file.lang.LocaleUtil;
import dev.fileeditor.votl.utils.imagegen.UserBackgroundHandler;
import dev.fileeditor.votl.utils.invite.InviteTracker;
import dev.fileeditor.votl.utils.level.LevelUtil;
import dev.fileeditor.votl.utils.logs.GuildLogger;
import dev.fileeditor.votl.utils.logs.LogEmbedUtil;
import dev.fileeditor.votl.utils.message.EmbedUtil;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.OnlineStatus;
import net.dv8tion.jda.api.entities.Activity;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.exceptions.InvalidTokenException;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.requests.RestConfig;
import net.dv8tion.jda.api.utils.ChunkingFilter;
import net.dv8tion.jda.api.utils.MemberCachePolicy;
import net.dv8tion.jda.api.utils.cache.CacheFlag;

import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;

import static java.lang.Long.parseLong;

public class App {
	protected static App instance;
	private final CliSettings cliSettings;
	
	private static final Logger LOG = (Logger) LoggerFactory.getLogger(App.class);

	public final JDA JDA;
	private final CommandClient commandClient;
	private final EventWaiter eventWaiter;

	private final FileManager fileManager = new FileManager();

	private final GuildLogger guildLogger;
	private final LogEmbedUtil logEmbedUtil;

	private final DBUtil dbUtil;
	private final EmbedUtil embedUtil;
	private final CheckUtil checkUtil;
	private final LocaleUtil localeUtil;
	private final TicketUtil ticketUtil;
	private final GroupHelper groupHelper;
	private final AutoModSyncHelper autoModSyncHelper;
	private final ModerationUtil moderationUtil;
	private final StrikeUtil strikeUtil;
	private final LevelUtil levelUtil;
	private final InviteTracker inviteTracker;
	private final ZiplineUtil ziplineUtil;

	private final Blacklist blacklist;

	private Instant shutdownTime = null;
	private ExitCodes shutdownCode = ExitCodes.RESTART;

	private WebhookAppender webhookAppender = null;

	@SuppressWarnings("BusyWait")
	public App(CliSettings cliSettings) {
		App.instance = this;
		this.cliSettings = cliSettings;

		//noinspection JavaPrintToLogpoint
		System.out.println(AppInfo.getVersionInfo());

		LOG.debug("Starting VOTL instance with debug logging enabled!\n");

		try {
			fileManager.addFile("config", "/config.example.json", Constants.DATA_PATH + "config.json")
				.addFile("database", "/server.db", Constants.DATA_PATH + "server.db")
				.addFileUpdate("backgrounds", "/backgrounds/index.json", Constants.DATA_PATH + "backgrounds" + Constants.SEPAR + "main.json")
				.addLang("en-GB")
				.addLang("ru");
		} catch (IOException e) {
			LOG.error("File manager encountered an exception. Exiting!", e);
			System.exit(ExitCodes.ERROR.v);
		}

		if (fileManager.getNullableString("config", "bot-token") == null) {
			LOG.error("Bot token not set inside config.json");
			System.exit(ExitCodes.ERROR.v);
		}
		String ownerIdString = fileManager.getNullableString("config", "owner-id");
		if (ownerIdString == null) {
			LOG.error("Owner ID not set inside config.json");
			System.exit(ExitCodes.ERROR.v);
		}
		final long ownerId = parseLong(ownerIdString);

		// Define for default
		dbUtil			= new DBUtil(fileManager);
		localeUtil		= new LocaleUtil(fileManager);
		embedUtil		= new EmbedUtil(localeUtil);
		checkUtil		= new CheckUtil(this, ownerId);
		ticketUtil		= new TicketUtil(this);
		moderationUtil	= new ModerationUtil(dbUtil, localeUtil);
		strikeUtil		= new StrikeUtil(this);
		levelUtil		= new LevelUtil(this);
		inviteTracker	= new InviteTracker();
		ziplineUtil		= new ZiplineUtil(fileManager);

		logEmbedUtil	= new LogEmbedUtil();
		guildLogger		= new GuildLogger(this);
		groupHelper		= new GroupHelper(this);
		autoModSyncHelper = new AutoModSyncHelper(this);

		eventWaiter		= new EventWaiter();

		CommandListener commandListener = new CommandListener(localeUtil);
		InteractionListener interactionListener = new InteractionListener(this, eventWaiter);

		GuildListener guildListener = new GuildListener(this);
		VoiceListener voiceListener = new VoiceListener(this);
		ModerationListener moderationListener = new ModerationListener(this);
		AuditListener auditListener = new AuditListener(dbUtil, guildLogger);
		MemberListener memberListener = new MemberListener(this);
		MessageListener messageListener = new MessageListener(this);
		EventListener eventListener = new EventListener(this);
		AutoModListener autoModListener = new AutoModListener(this);

		LOG.info("Preparing blacklist");
		blacklist = new Blacklist(this);
		blacklist.syncBlacklistWithDatabase();

		// Define a command client
		LOG.info("Preparing command client");
		CommandClientBuilder commandClientBuilder = new CommandClientBuilder()
			.setOwnerId(ownerId)
			.setStatus(OnlineStatus.ONLINE)
			.setActivity(Activity.customStatus("/help"))
			.addContextMenus(
				new ReportMenu(),
				new ModlogsMenu(),
				new ActiveModlogsMenu(),
				new StrikeMessageMenu(),
				new GameStrikeMessageMenu()
			)
			.setListener(commandListener)
			.setBlacklist(blacklist)
			.setDevGuildIds(fileManager.getStringList("config", "dev-servers").toArray(new String[0]));

		LOG.info("Registering default middlewares");
		MiddlewareHandler.initialize(this);
		MiddlewareHandler.register("throttle", new ThrottleMiddleware(this));
		MiddlewareHandler.register("hasAccess", new HasAccess(this));
		MiddlewareHandler.register("permissions", new PermissionsCheck(this));

		LOG.info("Registering commands");
		AutoloaderUtil.load(Names.PACKAGE_COMMANDS_PATH, command -> commandClientBuilder.addSlashCommands((SlashCommand) command), false);

		commandClient = commandClientBuilder.build();

		final Set<GatewayIntent> intents = Set.of(
			GatewayIntent.AUTO_MODERATION_CONFIGURATION, // for detecting AutoMod rule updates/deletes made outside the bot, to keep group sync current
			GatewayIntent.GUILD_EXPRESSIONS,
			GatewayIntent.GUILD_INVITES,
			GatewayIntent.GUILD_MEMBERS, // PRIVILEGED: for guild member add/remove/update, cache
			GatewayIntent.GUILD_MESSAGES,
			GatewayIntent.GUILD_MODERATION,
			GatewayIntent.GUILD_VOICE_STATES,
			GatewayIntent.GUILD_WEBHOOKS,
			GatewayIntent.MESSAGE_CONTENT // PRIVILEGED: for message moderation
		);
		final Set<CacheFlag> enabledCacheFlags = Set.of(
			CacheFlag.EMOJI,
			CacheFlag.MEMBER_OVERRIDES,
			CacheFlag.STICKER,
			CacheFlag.ROLE_TAGS,
			CacheFlag.VOICE_STATE
		);
		final Set<CacheFlag> disabledCacheFlags = Set.of(
			CacheFlag.ACTIVITY,
			CacheFlag.CLIENT_STATUS,
			CacheFlag.ONLINE_STATUS,
			CacheFlag.SCHEDULED_EVENTS
		);

		JDABuilder mainBuilder = JDABuilder.create(fileManager.getNullableString("config", "bot-token"), intents)
			.setMemberCachePolicy(MemberCachePolicy.ALL)	// cache all members
			.setChunkingFilter(ChunkingFilter.ALL)			// enable chunking
			.enableCache(enabledCacheFlags)
			.disableCache(disabledCacheFlags)
			.setBulkDeleteSplittingEnabled(false)
			.setEventPool(Executors.newSingleThreadExecutor(new CountingThreadFactory("VOTL", "Events")), true)
			.setRestConfig(new RestConfig().setRateLimiterFactory(MetricsRateLimiter::new))	// REST metrics
			.addEventListeners(
				commandClient, eventWaiter, interactionListener,
				guildListener, voiceListener, moderationListener, messageListener,
				auditListener, memberListener, eventListener, autoModListener
			);

		JDA tempJda;

		// try to log in
		int retries = 4; // how many times will it try to build
		int cooldown = 8; // in seconds; cooldown amount, will doubles after each retry
		while (true) {
			try {
				tempJda = mainBuilder.build();
				break;
			} catch (IllegalArgumentException | InvalidTokenException ex) {
				LOG.error("Login failed due to Token", ex);
				System.exit(ExitCodes.ERROR.v);
			} catch (ErrorResponseException ex) { // Tries to reconnect to discord x times with some delay, else exits
				if (retries > 0) {
					retries--;
					LOG.info("Retrying connecting in {} seconds... {} more attempts", cooldown, retries);
					try {
						Thread.sleep(cooldown*1000L);
					} catch (InterruptedException e) {
						LOG.error("Thread sleep interrupted", e);
					}
					cooldown*=2;
				} else {
					LOG.error("No network connection or couldn't connect to DNS", ex);
					System.exit(ExitCodes.ERROR.v);
				}
			}
		}

		this.JDA = tempJda;

		// logger
		createWebhookAppender();


		AutoloaderUtil.load(Names.PACKAGE_JOBS_PATH, job -> ScheduleHandler.registerJob((Job) job));
		LOG.info("Registered {} jobs successfully!", ScheduleHandler.entrySet().size());

		LOG.info("Preparing and setting up metrics.");
		Metrics.setup();

		LOG.info("Loading user backgrounds");
		UserBackgroundHandler.getInstance().start();

		LOG.info("Completed building\n");
	}

	public static App getInstance() {
		return instance;
	}

	public CliSettings getCliSettings() {
		return cliSettings;
	}

	public CommandClient getClient() {
		return commandClient;
	}

	public static Logger getLogger() {
		return LOG;
	}

	public FileManager getFileManager() {
		return fileManager;
	}

	public DBUtil getDBUtil() {
		return dbUtil;
	}

	public EmbedUtil getEmbedUtil() {
		return embedUtil;
	}

	public CheckUtil getCheckUtil() {
		return checkUtil;
	}

	public LocaleUtil getLocaleUtil() {
		return localeUtil;
	}

	public GuildLogger getGuildLogger() {
		return guildLogger;
	}

	public LogEmbedUtil getLogEmbedUtil() {
		return logEmbedUtil;
	}

	public ZiplineUtil getZiplineUtil() {
		return ziplineUtil;
	}

	public TicketUtil getTicketUtil() {
		return ticketUtil;
	}

	public GroupHelper getHelper() {
		return groupHelper;
	}

	public AutoModSyncHelper getAutoModSyncHelper() {
		return autoModSyncHelper;
	}

	public StrikeUtil getStrikeUtil() {
		return strikeUtil;
	}

	public ModerationUtil getModerationUtil() {
		return moderationUtil;
	}

	public LevelUtil getLevelUtil() {
		return levelUtil;
	}

	public InviteTracker getInviteTracker() {
		return inviteTracker;
	}

	public Blacklist getBlacklist() {
		return blacklist;
	}

	public EventWaiter getEventWaiter() {
		return eventWaiter;
	}

	public void scheduleShutdown(Instant time, ExitCodes exitCode) {
		shutdownTime = time;
		shutdownCode = exitCode;
	}

	public Instant getShutdownTime() {
		return shutdownTime;
	}

	public ExitCodes getShutdownCode() {
		return shutdownCode;
	}

	public void shutdown() {
		shutdown(ExitCodes.RESTART);
	}

	public void shutdown(ExitCodes exitCode) {
		getLogger().info("Shutting down instance with exit code {}", exitCode.v);

		JDA.shutdown();

		for (var future : ScheduleHandler.entrySet()) {
			future.cancel(false);
		}

		try {
			Thread.sleep(3000L);
		} catch (InterruptedException e) {
			getLogger().error("Thread sleep interrupted", e);
		}

		JDA.shutdownNow();

		for (var future : ScheduleHandler.entrySet()) {
			future.cancel(true);
		}

		System.exit(exitCode.v);
	}

	/**
	 * Sends a status message to the error log webhook, if it is configured.
	 */
	public void sendWebhookStatus(String message) {
		if (webhookAppender != null) webhookAppender.sendStatus(message);
	}

	private void createWebhookAppender() {
		String url = getFileManager().getNullableString("config", "webhook");
		String ntfyPanic = getFileManager().getNullableString("config", "ntfy-panic");
		String ntfyConsole = getFileManager().getNullableString("config", "ntfy-console");
		if (url == null && ntfyPanic == null && ntfyConsole == null) return;
		
		LoggerContext lc = (LoggerContext) LoggerFactory.getILoggerFactory();
		PatternLayoutEncoder ple = new PatternLayoutEncoder();
		ple.setPattern("%d{dd.MM.yyyy HH:mm:ss} [%thread] [%logger{0}] %msg%n%ex{10}");
		ple.setContext(lc);
		ple.start();
		webhookAppender = new WebhookAppender();
		webhookAppender.setUrl(url);
		webhookAppender.setNtfyPanicUrl(ntfyPanic);
		webhookAppender.setNtfyConsoleUrl(ntfyConsole);
		webhookAppender.setEncoder(ple);
		webhookAppender.setContext(lc);
		webhookAppender.start();

		Logger logbackLogger = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
		logbackLogger.addAppender(webhookAppender);
		logbackLogger.setAdditive(false);
	}
}
