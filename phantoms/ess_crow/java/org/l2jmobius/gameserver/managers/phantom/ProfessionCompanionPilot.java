package org.l2jmobius.gameserver.managers.phantom;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Обмен с локальным процессом пилота Essence 542. В потоке HTTP нет игровых объектов. */
final class ProfessionCompanionPilot
{
	private static final Pattern IDENTIFIER = Pattern.compile("[a-zA-Z0-9_-]{1,64}");
	private static final Pattern ANSWER = Pattern.compile("\\{\"version\":1,\"profile\":\"ess_crow\",\"runId\":\"([a-zA-Z0-9_-]+)\",\"summonId\":\"([a-zA-Z0-9_-]+)\",\"revision\":([0-9]+),\"action\":\"([a-zA-Z0-9_-]+)\",\"source\":\"script\"\\}");
	private static final int TIMEOUT_MS = 250;
	private static final int MAX_RESPONSE = 4096;
	private static final ProfessionCompanionPilot INSTANCE = fromEnvironment();

	private final URI _endpoint;
	private final String _runId;
	private final String _token;
	private final ThreadPoolExecutor _io = new ThreadPoolExecutor(1, 1, 10, TimeUnit.SECONDS, new ArrayBlockingQueue<>(4), task ->
	{
		final Thread thread = new Thread(task, "L2Hub-Essence-CompanionPilot");
		thread.setDaemon(true);
		return thread;
	});

	private ProfessionCompanionPilot(int port, String runId, String token)
	{
		_endpoint = URI.create("http://127.0.0.1:" + port + "/decision");
		_runId = runId;
		_token = token;
		_io.allowCoreThreadTimeOut(true);
	}

	static ProfessionCompanionPilot get()
	{
		return INSTANCE;
	}

	private static ProfessionCompanionPilot fromEnvironment()
	{
		final String port = System.getenv("L2HUB_COMPANIONS_PORT");
		final String runId = System.getenv("L2HUB_COMPANIONS_RUN_ID");
		final String token = System.getenv("L2HUB_COMPANIONS_TOKEN");
		if ((port == null) || (runId == null) || (token == null) || (token.length() < 32)
			|| !IDENTIFIER.matcher(runId).matches() || !IDENTIFIER.matcher(token).matches())
		{
			return null;
		}
		try
		{
			final int number = Integer.parseInt(port);
			return (number > 0) && (number <= 65535) ? new ProfessionCompanionPilot(number, runId, token) : null;
		}
		catch (NumberFormatException e)
		{
			return null;
		}
	}

	CompletableFuture<Boolean> decide(String summonId, long revision, int hp, String action)
	{
		final CompletableFuture<Boolean> answer = new CompletableFuture<>();
		final Runnable request = () ->
		{
			if (answer.isDone())
			{
				return;
			}
			try
			{
				answer.complete(exchange(summonId, revision, hp, action));
			}
			catch (RuntimeException e)
			{
				answer.complete(false);
			}
		};
		answer.whenComplete((result, error) ->
		{
			if (answer.isCancelled())
			{
				_io.remove(request);
			}
		});
		try
		{
			_io.execute(request);
		}
		catch (RejectedExecutionException e)
		{
			answer.complete(false);
		}
		return answer;
	}

	private boolean exchange(String summonId, long revision, int hp, String action)
	{
		HttpURLConnection connection = null;
		try
		{
			connection = (HttpURLConnection) _endpoint.toURL().openConnection(Proxy.NO_PROXY);
			connection.setRequestMethod("POST");
			connection.setInstanceFollowRedirects(false);
			connection.setConnectTimeout(TIMEOUT_MS);
			connection.setReadTimeout(TIMEOUT_MS);
			connection.setDoOutput(true);
			connection.setRequestProperty("Authorization", "Bearer " + _token);
			connection.setRequestProperty("Content-Type", "application/json");
			final byte[] body = ("{\"version\":1,\"profile\":\"ess_crow\",\"runId\":\"" + _runId + "\",\"summonId\":\"" + summonId
				+ "\",\"revision\":" + revision + ",\"hpPercent\":" + hp + ",\"healAction\":\"" + action + "\"}").getBytes(StandardCharsets.US_ASCII);
			connection.setFixedLengthStreamingMode(body.length);
			try (var output = connection.getOutputStream())
			{
				output.write(body);
			}
			if (connection.getResponseCode() != HttpURLConnection.HTTP_OK)
			{
				return false;
			}
			final int length = connection.getContentLength();
			if ((length <= 0) || (length > MAX_RESPONSE))
			{
				return false;
			}
			try (var input = connection.getInputStream())
			{
				final byte[] answer = input.readNBytes(length);
				final var parsed = ANSWER.matcher(new String(answer, StandardCharsets.US_ASCII));
				return (answer.length == length) && parsed.matches() && _runId.equals(parsed.group(1)) && summonId.equals(parsed.group(2))
					&& Long.toString(revision).equals(parsed.group(3)) && action.equals(parsed.group(4));
			}
		}
		catch (IOException e)
		{
			return false;
		}
		finally
		{
			if (connection != null)
			{
				connection.disconnect();
			}
		}
	}
}
