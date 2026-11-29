package com.sbshop.agent.infrastructure.client.coupang;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sbshop.agent.core.domain.market.MarketCredential;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/**
 * D-368: 쿠팡 교환·반품 조회는 최근 30일을 7일 구간으로 나눠 부른다. 구간 사이에 쉬지 않아 429를 받고,
 * 실패한 구간을 결과 없이 넘겨 "0건 완료"와 구별되지 않았다.
 */
class CoupangOrderApiClientClaimQueryTest {
	private HttpServer server;
	private final List<Long> requestNanos = new CopyOnWriteArrayList<>();
	private final List<String> requested = new CopyOnWriteArrayList<>();
	private final ConcurrentHashMap<String, AtomicInteger> hits = new ConcurrentHashMap<>();
	private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

	@BeforeEach
	void attachLogs() {
		logs.start();
		((Logger)LoggerFactory.getLogger(CoupangOrderApiClient.class)).addAppender(logs);
	}

	@AfterEach
	void stop() {
		((Logger)LoggerFactory.getLogger(CoupangOrderApiClient.class)).detachAppender(logs);
		if (server != null)
			server.stop(0);
	}

	@Test
	@DisplayName("D-368: 교환조회 한 구간이 429를 한 번 받으면 다시 불러 그 구간의 교환요청을 놓치지 않는다")
	void exchangeWindowIsRetriedAfterTooManyRequests() throws Exception {
		CoupangOrderApiClient client = startServer(exchange -> {
			String window = windowStart(exchange);
			if (window.equals("2026-11-08") && hit("ex-" + window) == 1) {
				respond(exchange, 429, "{\"code\":429,\"message\":\"Too Many Requests\"}");
				return;
			}
			respond(exchange, 200, exchangeBody(window));
		});

		JsonNode result = client.queryExchanges(credential(), "2026-11-01", "2026-11-21");

		assertThat(orderIds(result)).containsExactlyInAnyOrder("ex-2026-11-01", "ex-2026-11-08", "ex-2026-11-15");
	}

	@Test
	@DisplayName("D-368: 반품·취소조회도 한 구간이 504를 한 번 받으면 다시 불러 그 구간을 놓치지 않는다")
	void returnWindowIsRetriedAfterGatewayTimeout() throws Exception {
		CoupangOrderApiClient client = startServer(exchange -> {
			String window = windowStart(exchange);
			String type = exchange.getRequestURI().getQuery().contains("cancelType=CANCEL") ? "CANCEL" : "RETURN";
			if (type.equals("RETURN") && window.equals("2026-11-08") && hit("rt-" + window) == 1) {
				respond(exchange, 504, "{\"code\":504,\"message\":\"Gateway Timeout\"}");
				return;
			}
			respond(exchange, 200, "{\"code\":200,\"data\":[{\"orderId\":\"" + type + "-" + window
				+ "\",\"receiptType\":\"" + type + "\",\"receiptStatus\":\"RETURNS_COMPLETED\"}]}");
		});

		JsonNode result = client.queryReturns(credential(), "2026-11-01", "2026-11-14");

		assertThat(orderIds(result)).containsExactlyInAnyOrder(
			"RETURN-2026-11-01", "RETURN-2026-11-08", "CANCEL-2026-11-01", "CANCEL-2026-11-08");
	}

	@Test
	@DisplayName("D-368: 다시 불러도 실패한 구간이 남으면 실패 구간 수를 ERROR로 남겨 '0건 완료'와 구별한다")
	void persistentFailureIsReportedAsIncompleteNotAsEmpty() throws Exception {
		CoupangOrderApiClient client = startServer(exchange -> {
			String window = windowStart(exchange);
			if (window.equals("2026-11-08")) {
				respond(exchange, 429, "{\"code\":429,\"message\":\"Too Many Requests\"}");
				return;
			}
			respond(exchange, 200, exchangeBody(window));
		});

		JsonNode result = client.queryExchanges(credential(), "2026-11-01", "2026-11-21");

		assertThat(orderIds(result)).containsExactlyInAnyOrder("ex-2026-11-01", "ex-2026-11-15");
		assertThat(requested).filteredOn(u -> u.contains("createdAtFrom=2026-11-08")).hasSize(3);
		assertThat(logs.list)
			.filteredOn(e -> e.getLevel() == Level.ERROR)
			.extracting(ILoggingEvent::getFormattedMessage)
			.anyMatch(m -> m.contains("교환조회 불완전") && m.contains("1/3"));
	}

	@Test
	@DisplayName("D-368: 반품·취소조회도 구간 사이에 쉬고, 다시 불러도 실패한 구간은 실패 구간 수를 ERROR로 남긴다")
	void returnQueryIsPacedAndReportsPersistentFailure() throws Exception {
		CoupangOrderApiClient client = startServerWithProductionTimingAndFastRetry(exchange -> {
			String window = windowStart(exchange);
			String type = exchange.getRequestURI().getQuery().contains("cancelType=CANCEL") ? "CANCEL" : "RETURN";
			if (type.equals("RETURN") && window.equals("2026-11-08")) {
				respond(exchange, 503, "{\"code\":503,\"message\":\"Service Unavailable\"}");
				return;
			}
			respond(exchange, 200, "{\"code\":200,\"data\":[{\"orderId\":\"" + type + "-" + window
				+ "\",\"receiptType\":\"" + type + "\",\"receiptStatus\":\"RETURNS_COMPLETED\"}]}");
		});

		JsonNode result = client.queryReturns(credential(), "2026-11-01", "2026-11-14");

		assertThat(orderIds(result)).containsExactlyInAnyOrder(
			"RETURN-2026-11-01", "CANCEL-2026-11-01", "CANCEL-2026-11-08");
		assertThat(requested)
			.filteredOn(u -> u.contains("cancelType=RETURN") && u.contains("createdAtFrom=2026-11-08"))
			.hasSize(3);
		assertThat(logs.list)
			.filteredOn(e -> e.getLevel() == Level.ERROR)
			.extracting(ILoggingEvent::getFormattedMessage)
			.anyMatch(m -> m.contains("반품조회 불완전") && m.contains("1/4"));
		List<String> windowFirstRequests = new ArrayList<>();
		List<Long> windowFirstNanos = new ArrayList<>();
		for (int i = 0; i < requested.size(); i++) {
			String key = requested.get(i).replaceAll(".*cancelType=(\\w+).*", "$1") + windowStart(requested.get(i));
			if (!windowFirstRequests.contains(key)) {
				windowFirstRequests.add(key);
				windowFirstNanos.add(requestNanos.get(i));
			}
		}
		assertThat(windowFirstNanos).hasSize(4);
		for (int i = 1; i < windowFirstNanos.size(); i++) {
			long gapMillis = (windowFirstNanos.get(i) - windowFirstNanos.get(i - 1)) / 1_000_000;
			assertThat(gapMillis).as("반품 구간 %d와 %d 사이 간격", i, i + 1).isGreaterThanOrEqualTo(250);
		}
	}

	@Test
	@DisplayName("D-368: 429·5xx가 아닌 오류(예: 400)는 다시 부르지 않고 그 구간을 실패로 센다")
	void nonTransientFailureIsNotRetried() throws Exception {
		CoupangOrderApiClient client = startServer(exchange -> {
			String window = windowStart(exchange);
			if (window.equals("2026-11-08")) {
				respond(exchange, 400, "{\"code\":400,\"message\":\"Bad Request\"}");
				return;
			}
			respond(exchange, 200, exchangeBody(window));
		});

		JsonNode result = client.queryExchanges(credential(), "2026-11-01", "2026-11-21");

		assertThat(orderIds(result)).containsExactlyInAnyOrder("ex-2026-11-01", "ex-2026-11-15");
		assertThat(requested).filteredOn(u -> u.contains("createdAtFrom=2026-11-08")).hasSize(1);
		assertThat(logs.list)
			.filteredOn(e -> e.getLevel() == Level.ERROR)
			.extracting(ILoggingEvent::getFormattedMessage)
			.anyMatch(m -> m.contains("교환조회 불완전") && m.contains("1/3"));
	}

	@Test
	@DisplayName("D-368: 교환조회는 구간 사이에도 쉬어 연속 호출로 호출 제한에 걸리지 않게 한다")
	void exchangeWindowsArePacedApart() throws Exception {
		CoupangOrderApiClient client = startServerWithProductionTiming(
			exchange -> respond(exchange, 200, exchangeBody(windowStart(exchange))));

		client.queryExchanges(credential(), "2026-11-01", "2026-11-21");

		assertThat(requestNanos).hasSize(3);
		for (int i = 1; i < requestNanos.size(); i++) {
			long gapMillis = (requestNanos.get(i) - requestNanos.get(i - 1)) / 1_000_000;
			assertThat(gapMillis).as("구간 %d와 %d 사이 간격", i, i + 1).isGreaterThanOrEqualTo(250);
		}
	}

	private interface Handler {
		void handle(HttpExchange exchange) throws IOException;
	}

	/** 재시도·간격을 짧게 줄인 클라이언트 — 재시도 동작만 본다. */
	private CoupangOrderApiClient startServer(Handler handler) throws IOException {
		return new CoupangOrderApiClient(new ObjectMapper(), start(handler), 0, 10);
	}

	/** 운영 기본값(구간 간격·재시도 대기)을 쓰는 클라이언트. */
	private CoupangOrderApiClient startServerWithProductionTiming(Handler handler) throws IOException {
		return new CoupangOrderApiClient(new ObjectMapper(), start(handler));
	}

	/** 운영 구간 간격(300ms)에 재시도 대기만 줄인 클라이언트. */
	private CoupangOrderApiClient startServerWithProductionTimingAndFastRetry(Handler handler) throws IOException {
		return new CoupangOrderApiClient(new ObjectMapper(), start(handler), 300, 10);
	}

	private String start(Handler handler) throws IOException {
		server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/", exchange -> {
			requestNanos.add(System.nanoTime());
			requested.add(exchange.getRequestURI().toString());
			handler.handle(exchange);
		});
		server.start();
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	private int hit(String key) {
		return hits.computeIfAbsent(key, k -> new AtomicInteger()).incrementAndGet();
	}

	private static String windowStart(HttpExchange exchange) {
		return windowStart(exchange.getRequestURI().getQuery());
	}

	private static String windowStart(String query) {
		int at = query.indexOf("createdAtFrom=") + "createdAtFrom=".length();
		return query.substring(at, at + 10);
	}

	private static String exchangeBody(String window) {
		return "{\"code\":200,\"data\":[{\"orderId\":\"ex-" + window + "\",\"exchangeStatus\":\"RECEIPT\"}]}";
	}

	private static void respond(HttpExchange exchange, int status, String body) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", "application/json;charset=UTF-8");
		exchange.sendResponseHeaders(status, bytes.length);
		exchange.getResponseBody().write(bytes);
		exchange.close();
	}

	private static List<String> orderIds(JsonNode result) {
		List<String> ids = new ArrayList<>();
		result.forEach(n -> ids.add(n.path("orderId").asText()));
		return ids;
	}

	private static MarketCredential credential() {
		MarketCredential credential = mock(MarketCredential.class);
		when(credential.getClientId()).thenReturn("A00000000");
		when(credential.getAccessKey()).thenReturn("test-access-key");
		when(credential.getSecretKey()).thenReturn("test-secret-key");
		return credential;
	}
}
