package dev.fileeditor.votl.utils;

import java.io.IOException;
import java.net.UnknownHostException;

import dev.fileeditor.votl.utils.message.MessageUtil;
import net.dv8tion.jda.api.entities.MessageEmbed;
import org.jetbrains.annotations.NotNull;
import org.json.JSONObject;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.UnsynchronizedAppenderBase;
import ch.qos.logback.core.encoder.Encoder;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

public class WebhookAppender extends UnsynchronizedAppenderBase<ILoggingEvent> {

	/** ntfy turns longer messages into attachments, or rejects them if the server has those disabled. */
	private static final int NTFY_MAX_BYTES = 4096;

	private final Logger logger = (Logger) LoggerFactory.getLogger(WebhookAppender.class);
	
	private Encoder<ILoggingEvent> encoder;

	private String url;
	private String ntfyPanicUrl;
	private String ntfyConsoleUrl;

	private long lastSend = 0L;

	private final OkHttpClient client = new OkHttpClient();

	@Override
	protected void append(ILoggingEvent event) {
		if (url == null && ntfyPanicUrl == null) return;

		// Not Error level
		if (!event.getLevel().isGreaterOrEqual(Level.ERROR)) return;

		// Ignore unknown interaction and ContextException, as those have little meaning and importance.
		var throwable = event.getThrowableProxy();
		if (throwable != null) {
			String className = throwable.getClassName();

			if (className.equals("net.dv8tion.jda.api.exceptions.ContextException")) return;
			if (className.equals("net.dv8tion.jda.api.exceptions.ErrorResponseException")
				&& throwable.getMessage() != null
				&& throwable.getMessage().contains("Unknown Interaction")) {
				return;
			}
		}

		// Limit send rate
		if (event.getTimeStamp() < lastSend + 50L) return; // wait 50ms

		// Encode message
		String message = new String(encoder.encode(event));

		// Send message
		send(message);
		sendNtfy(ntfyPanicUrl, "VOTL panic", "urgent", "rotating_light", message);
		lastSend = event.getTimeStamp();
	}

	/**
	 * Sends a status message (not an error) to the webhook.
	 */
	public void sendStatus(@NotNull String message) {
		if (url != null) send(message, 5763719); // green
		sendNtfy(ntfyConsoleUrl, "VOTL console", "default", "information_source", message);
	}

	private void send(@NotNull String message) {
		if (url == null) return;
		send(message, 16711680); // red
	}

	private void sendNtfy(String target, String title, String priority, String tags, @NotNull String message) {
		if (target == null) return;

		Request request = new Request.Builder()
			.url(target)
			.header("Title", title)
			.header("Priority", priority)
			.header("Tags", tags)
			.post(RequestBody.create(MessageUtil.limitBytes(message, NTFY_MAX_BYTES), MediaType.parse("text/plain; charset=utf-8")))
			.build();

		client.newCall(request).enqueue(new Callback() {
			@Override
			public void onFailure(@NotNull Call call, @NotNull IOException ex) {
				if (ex instanceof UnknownHostException) {
					logger.warn("ntfy call failed. Can't resolve URL.");
				} else {
					logger.warn("ntfy call failed.", ex);
				}
			}

			@Override
			public void onResponse(@NotNull Call call, @NotNull Response response) {
				response.close();
			}
		});
	}

	private void send(@NotNull String message, int color) {
		// Replace json variables
		String json = "{\"embeds\": [{\"color\": {color}, \"description\": {message}}]}";
		String payload = json.replace("{color}", String.valueOf(color))
			.replace("{message}", JSONObject.quote(MessageUtil.limitString(message, MessageEmbed.DESCRIPTION_MAX_LENGTH)));

		// Create HTTP POST request
		Request request = new Request.Builder()
			.url(url)
			.post(RequestBody.create(payload, MediaType.parse("application/json; charset=utf-8")))
			.build();

		// Execute HTTP POST request
		client.newCall(request).enqueue(new Callback() {
			@Override
			public void onFailure(@NotNull Call call, @NotNull IOException ex) {
				if (ex instanceof UnknownHostException) {
					logger.warn("Webhook call failed. Can't resolve URL.");
				} else {
					logger.warn("Webhook call failed. Payload:\n{}", payload, ex);
				}
			}

			@Override
			public void onResponse(@NotNull Call call, @NotNull Response response) {
				// Ignore
			}
		});
	}

	public void setEncoder(Encoder<ILoggingEvent> encoder) {
		this.encoder = encoder;
	}

	public String getUrl() {
		return url;
	}

	public void setUrl(String url) {
		this.url = url;
	}

	public void setNtfyPanicUrl(String ntfyPanicUrl) {
		this.ntfyPanicUrl = ntfyPanicUrl;
	}

	public void setNtfyConsoleUrl(String ntfyConsoleUrl) {
		this.ntfyConsoleUrl = ntfyConsoleUrl;
	}

}
