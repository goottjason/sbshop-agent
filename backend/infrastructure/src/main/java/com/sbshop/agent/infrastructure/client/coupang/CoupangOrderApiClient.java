package com.sbshop.agent.infrastructure.client.coupang;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sbshop.agent.core.application.order.port.CoupangCancelOrderRequest;
import com.sbshop.agent.core.application.order.port.CoupangInvoiceUploadRequest;
import com.sbshop.agent.core.application.order.port.CoupangOrderApiPort;
import com.sbshop.agent.core.application.order.port.CoupangUpdateInvoiceRequest;
import com.sbshop.agent.core.domain.market.MarketCredential;
import java.net.URI;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

@Slf4j
@Component
public class CoupangOrderApiClient implements CoupangOrderApiPort {

	private final RestClient restClient = RestClient.create();
	private final ObjectMapper objectMapper;
	private final String domain;

	private static final String DOMAIN = "https://api-gateway.coupang.com";

	/** 교환·반품 조회의 7일 구간 사이 대기(D-368 — 연속 호출이 429를 받았다). */
	private static final long CLAIM_WINDOW_PAUSE_MILLIS = 300;
	/** 교환·반품 조회의 429·5xx 재시도 대기 기준. n번째 재시도 전에 기준 × n만큼 쉰다. */
	private static final long CLAIM_RETRY_BASE_MILLIS = 1000;
	private static final int CLAIM_MAX_ATTEMPTS = 3;

	private final long claimWindowPauseMillis;
	private final long claimRetryBaseMillis;

	@Autowired
	public CoupangOrderApiClient(ObjectMapper objectMapper) {
		this(objectMapper, DOMAIN);
	}

	CoupangOrderApiClient(ObjectMapper objectMapper, String domain) {
		this(objectMapper, domain, CLAIM_WINDOW_PAUSE_MILLIS, CLAIM_RETRY_BASE_MILLIS);
	}

	CoupangOrderApiClient(ObjectMapper objectMapper, String domain,
		long claimWindowPauseMillis, long claimRetryBaseMillis) {
		this.objectMapper = objectMapper;
		this.domain = domain;
		this.claimWindowPauseMillis = claimWindowPauseMillis;
		this.claimRetryBaseMillis = claimRetryBaseMillis;
	}

	public JsonNode fetchOrders(MarketCredential credential, String fromDate, String toDate, String status) {
		String vendorId = credential.getClientId();
		String accessKey = credential.getAccessKey();
		String secretKey = credential.getSecretKey();

		List<JsonNode> allOrders = new ArrayList<>();
		String nextToken = "";

		while (true) {
			String path = "/v2/providers/openapi/apis/api/v4/vendors/" + vendorId + "/ordersheets"
				+ "?createdAtFrom=" + fromDate
				+ "&createdAtTo=" + toDate
				+ "&maxPerPage=50"
				+ "&searchType=timeframe"
				+ "&status=" + status;

			if (!nextToken.isEmpty()) {
				path += "&nextToken=" + nextToken;
			}

			String authorization = generateHmacSignature("GET", path, accessKey, secretKey);

			try {
				String response = restClient.get()
					.uri(domain + path)
					.header(HttpHeaders.AUTHORIZATION, authorization)
					.header("X-Requested-By", vendorId)
					.accept(MediaType.APPLICATION_JSON)
					.retrieve()
					.body(String.class);

				JsonNode rootNode = objectMapper.readTree(response);
				if ("SUCCESS".equals(rootNode.path("code").asText()) || "200".equals(rootNode.path("code").asText())) {
					JsonNode dataNode = rootNode.path("data");

					if (dataNode.isArray()) {
						for (JsonNode order : dataNode) {
							allOrders.add(order);
						}
					}

					nextToken = rootNode.path("nextToken").asText("");
					if (nextToken.isEmpty()) {
						break;
					}
					Thread.sleep(300);
				} else {
					log.error("쿠팡 API 오류: {}", rootNode.path("message").asText());
					break;
				}
			} catch (RestClientResponseException e) {
				log.error("쿠팡 API HTTP 오류: {} (상태: {}) - 속도 제한 또는 IP 차단 가능성",
					e.getStatusCode(), status);
				throw new RuntimeException(
					"쿠팡 API HTTP 오류: " + e.getStatusCode() + " (status=" + status + ")", e);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new RuntimeException("쿠팡 주문 조회 중단됨 (status=" + status + ")", e);
			} catch (Exception e) {
				log.error("쿠팡 주문 조회 실패: {}", e.getMessage());
				throw new RuntimeException(
					"쿠팡 주문 조회 실패: " + e.getMessage() + " (status=" + status + ")", e);
			}
		}

		return objectMapper.valueToTree(allOrders);
	}

	@Override
	public JsonNode fetchOrderById(MarketCredential credential, String orderId) {
		String path = "/v2/providers/openapi/apis/api/v4/vendors/" + credential.getClientId()
			+ "/" + orderId + "/ordersheets";
		try {
			String body = restClient.get()
				.uri(URI.create(domain + path))
				.header(HttpHeaders.AUTHORIZATION,
					generateHmacSignature("GET", path, credential.getAccessKey(), credential.getSecretKey()))
				.accept(MediaType.APPLICATION_JSON)
				.retrieve()
				.body(String.class);
			return objectMapper.readTree(body);
		} catch (RestClientResponseException e) {
			try {
				return objectMapper.readTree(e.getResponseBodyAsString());
			} catch (Exception parseFailure) {
				return objectMapper.createObjectNode().put("message", e.getResponseBodyAsString());
			}
		} catch (Exception e) {
			return objectMapper.createObjectNode().put("message", String.valueOf(e.getMessage()));
		}
	}

	@Override
	public JsonNode queryReturns(MarketCredential credential, String fromDate, String toDate) {
		String vendorId = credential.getClientId();
		String accessKey = credential.getAccessKey();
		String secretKey = credential.getSecretKey();

		List<JsonNode> all = new ArrayList<>();
		LocalDate from = LocalDate.parse(fromDate);
		LocalDate to = LocalDate.parse(toDate);
		int windows = 0;
		int failedWindows = 0;

		for (String cancelType : List.of("RETURN", "CANCEL")) {
			for (LocalDate windowStart = from; !windowStart.isAfter(to); windowStart = windowStart.plusDays(7)) {
				LocalDate windowEnd = windowStart.plusDays(6);
				if (windowEnd.isAfter(to)) {
					windowEnd = to;
				}
				String createdAtFrom = windowStart + "T00:00";
				String createdAtTo = windowEnd + "T23:59";
				String nextToken = "";
				if (windows++ > 0) {
					pauseBetweenClaimWindows("쿠팡 반품조회 중단됨");
				}
				boolean windowFailed = false;

				while (true) {
					String path = "/v2/providers/openapi/apis/api/v4/vendors/" + vendorId + "/returnRequests"
						+ "?searchType=timeFrame"
						+ "&createdAtFrom=" + createdAtFrom
						+ "&createdAtTo=" + createdAtTo
						+ "&maxPerPage=50"
						+ "&cancelType=" + cancelType;
					if (!nextToken.isEmpty()) {
						path += "&nextToken=" + nextToken;
					}

					try {
						String response = getClaimPage(path, vendorId, accessKey, secretKey);

						JsonNode root = objectMapper.readTree(response);
						String code = root.path("code").asText();
						if (!"200".equals(code) && !"SUCCESS".equalsIgnoreCase(code)) {
							log.error("쿠팡 반품조회 오류[{}]: {} ({}~{})", cancelType,
								root.path("message").asText(), createdAtFrom, createdAtTo);
							windowFailed = true;
							break;
						}

						JsonNode data = root.path("data");
						if (data.isArray()) {
							for (JsonNode n : data) {
								all.add(n);
							}
						}

						nextToken = root.path("nextToken").asText("");
						if (nextToken.isEmpty()) {
							break;
						}
						Thread.sleep(300);
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
						throw new RuntimeException("쿠팡 반품조회 중단됨", e);
					} catch (Exception e) {
						log.error("쿠팡 반품조회 실패[{}]: {} ({}~{})", cancelType, e.getMessage(), createdAtFrom, createdAtTo);
						windowFailed = true;
						break;
					}
				}
				if (windowFailed) {
					failedWindows++;
				}
			}
		}

		if (failedWindows > 0) {
			log.error("쿠팡 반품조회 불완전: 실패 구간 {}/{} ({}~{}) — 실패 구간의 반품·취소요청은 이번 결과에 없다",
				failedWindows, windows, fromDate, toDate);
		}
		return objectMapper.valueToTree(all);
	}

	@Override
	public JsonNode queryExchanges(MarketCredential credential, String fromDate, String toDate) {
		String vendorId = credential.getClientId();
		String accessKey = credential.getAccessKey();
		String secretKey = credential.getSecretKey();

		List<JsonNode> all = new ArrayList<>();
		LocalDate from = LocalDate.parse(fromDate);
		LocalDate to = LocalDate.parse(toDate);

		int windows = 0;
		int failedWindows = 0;

		for (LocalDate windowStart = from; !windowStart.isAfter(to); windowStart = windowStart.plusDays(7)) {
			LocalDate windowEnd = windowStart.plusDays(6);
			if (windowEnd.isAfter(to)) {
				windowEnd = to;
			}
			String createdAtFrom = windowStart + "T00:00:00";
			String createdAtTo = windowEnd + "T23:59:59";
			String nextToken = "";
			if (windows++ > 0) {
				pauseBetweenClaimWindows("쿠팡 교환조회 중단됨");
			}
			boolean windowFailed = false;

			while (true) {
				String path = "/v2/providers/openapi/apis/api/v4/vendors/" + vendorId + "/exchangeRequests"
					+ "?createdAtFrom=" + createdAtFrom
					+ "&createdAtTo=" + createdAtTo
					+ "&maxPerPage=50";
				if (!nextToken.isEmpty()) {
					path += "&nextToken=" + nextToken;
				}

				try {
					String response = getClaimPage(path, vendorId, accessKey, secretKey);

					JsonNode root = objectMapper.readTree(response);
					String code = root.path("code").asText();
					if (!"200".equals(code) && !"SUCCESS".equalsIgnoreCase(code)) {
						log.error("쿠팡 교환조회 오류: {} ({}~{})",
							root.path("message").asText(), createdAtFrom, createdAtTo);
						windowFailed = true;
						break;
					}

					JsonNode data = root.path("data");
					if (data.isArray()) {
						for (JsonNode n : data) {
							all.add(n);
						}
					}

					nextToken = root.path("nextToken").asText("");
					if (nextToken.isEmpty()) {
						break;
					}
					Thread.sleep(300);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					throw new RuntimeException("쿠팡 교환조회 중단됨", e);
				} catch (Exception e) {
					log.error("쿠팡 교환조회 실패: {} ({}~{})", e.getMessage(), createdAtFrom, createdAtTo);
					windowFailed = true;
					break;
				}
			}
			if (windowFailed) {
				failedWindows++;
			}
		}

		if (failedWindows > 0) {
			log.error("쿠팡 교환조회 불완전: 실패 구간 {}/{} ({}~{}) — 실패 구간의 교환요청은 이번 결과에 없다",
				failedWindows, windows, fromDate, toDate);
		}
		return objectMapper.valueToTree(all);
	}

	/**
	 * 교환·반품 조회 한 페이지. 429·5xx는 쿠팡 쪽 일시 실패라 같은 요청을 다시 보낸다(D-368).
	 * 그 밖의 오류와 마지막 시도의 실패는 그대로 던진다.
	 */
	private String getClaimPage(String path, String vendorId, String accessKey, String secretKey)
		throws InterruptedException {
		for (int attempt = 1;; attempt++) {
			try {
				return restClient.get()
					.uri(URI.create(domain + path))
					.header(HttpHeaders.AUTHORIZATION, generateHmacSignature("GET", path, accessKey, secretKey))
					.header("X-Requested-By", vendorId)
					.accept(MediaType.APPLICATION_JSON)
					.retrieve()
					.body(String.class);
			} catch (RestClientResponseException e) {
				int status = e.getStatusCode().value();
				if ((status != 429 && status < 500) || attempt >= CLAIM_MAX_ATTEMPTS) {
					throw e;
				}
				long waitMillis = claimRetryBaseMillis * attempt;
				log.warn("쿠팡 클레임조회 HTTP {} — {}ms 뒤 다시 시도 ({}/{})", status, waitMillis,
					attempt + 1, CLAIM_MAX_ATTEMPTS);
				Thread.sleep(waitMillis);
			}
		}
	}

	private void pauseBetweenClaimWindows(String interruptedMessage) {
		try {
			Thread.sleep(claimWindowPauseMillis);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new RuntimeException(interruptedMessage, e);
		}
	}

	@Override
	public JsonNode querySalesDetails(MarketCredential credential,
		String recognitionDateFrom, String recognitionDateTo) {
		String vendorId = credential.getClientId();
		String accessKey = credential.getAccessKey();
		String secretKey = credential.getSecretKey();

		List<JsonNode> allItems = new ArrayList<>();
		String nextToken = "";

		while (true) {
			String path = "/v2/providers/openapi/apis/api/v1/revenue-history"
				+ "?vendorId=" + vendorId
				+ "&recognitionDateFrom=" + recognitionDateFrom
				+ "&recognitionDateTo=" + recognitionDateTo
				+ "&token=" + nextToken
				+ "&maxPerPage=50";

			String authorization = generateHmacSignature("GET", path, accessKey, secretKey);

			try {
				String response = restClient.get()
					.uri(domain + path)
					.header(HttpHeaders.AUTHORIZATION, authorization)
					.header("X-Requested-By", vendorId)
					.accept(MediaType.APPLICATION_JSON)
					.retrieve()
					.body(String.class);

				JsonNode rootNode = objectMapper.readTree(response);
				if ("SUCCESS".equals(rootNode.path("code").asText()) || "200".equals(rootNode.path("code").asText())) {
					JsonNode dataNode = rootNode.path("data");

					if (dataNode.isArray()) {
						for (JsonNode item : dataNode) {
							allItems.add(item);
						}
					}

					nextToken = rootNode.path("nextToken").asText("");
					if (nextToken.isEmpty()) {
						break;
					}
					Thread.sleep(300);
				} else {
					throw new IllegalStateException("쿠팡 매출내역 API 오류: " + rootNode.path("message").asText());
				}
			} catch (RestClientResponseException e) {
				throw new IllegalStateException("쿠팡 매출내역 API HTTP " + e.getStatusCode().value() + ": "
					+ e.getResponseBodyAsString(), e);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException("쿠팡 매출내역 조회 중단", e);
			} catch (IllegalStateException e) {
				throw e;
			} catch (Exception e) {
				throw new IllegalStateException("쿠팡 매출내역 조회 실패: " + e.getMessage(), e);
			}
		}

		return objectMapper.valueToTree(allItems);
	}

	@Override
	public JsonNode queryProduct(MarketCredential credential, long sellerProductId) {
		String vendorId = credential.getClientId();
		String accessKey = credential.getAccessKey();
		String secretKey = credential.getSecretKey();

		String path = "/v2/providers/seller_api/apis/api/v1/marketplace/seller-products/" + sellerProductId;
		String authorization = generateHmacSignature("GET", path, accessKey, secretKey);

		try {
			String response = restClient.get()
				.uri(domain + path)
				.header(HttpHeaders.AUTHORIZATION, authorization)
				.header("X-Requested-By", vendorId)
				.accept(MediaType.APPLICATION_JSON)
				.retrieve()
				.body(String.class);

			JsonNode rootNode = objectMapper.readTree(response);
			if ("SUCCESS".equals(rootNode.path("code").asText()) || "200".equals(rootNode.path("code").asText())) {
				return rootNode.path("data");
			} else {
				log.error("쿠팡 상품 API 오류: {}", rootNode.path("message").asText());
				return null;
			}
		} catch (Exception e) {
			log.error("쿠팡 상품 조회 실패 (sellerProductId={}): {}", sellerProductId, e.getMessage());
			return null;
		}
	}

	@Override
	public void shipOrder(MarketCredential credential, CoupangInvoiceUploadRequest request) {
		String vendorId = credential.getClientId();
		String accessKey = credential.getAccessKey();
		String secretKey = credential.getSecretKey();

		String path = "/v2/providers/openapi/apis/api/v4/vendors/" + vendorId + "/orders/invoices";
		String authorization = generateHmacSignature("POST", path, accessKey, secretKey);

		try {
			String payload = objectMapper.writeValueAsString(request);

			String response = restClient.post()
				.uri(domain + path)
				.header(HttpHeaders.AUTHORIZATION, authorization)
				.header("X-Requested-By", vendorId)
				.contentType(MediaType.APPLICATION_JSON)
				.accept(MediaType.APPLICATION_JSON)
				.body(payload)
				.retrieve()
				.body(String.class);

			CoupangInvoiceResponse invoiceResponse = objectMapper.readValue(response, CoupangInvoiceResponse.class);
			if (!invoiceResponse.isSuccessful()) {
				throw new RuntimeException(
					"쿠팡 송장업로드 실패: " + invoiceResponse.failureReason());
			}
		} catch (RuntimeException e) {
			throw e;
		} catch (Exception e) {
			log.error("쿠팡 송장업로드 실패: {}", e.getMessage());
			throw new RuntimeException("Coupang shipOrder failed", e);
		}
	}

	@Override
	public void updateTracking(MarketCredential credential, CoupangUpdateInvoiceRequest request) {
		String vendorId = credential.getClientId();
		String accessKey = credential.getAccessKey();
		String secretKey = credential.getSecretKey();

		String path = "/v2/providers/openapi/apis/api/v4/vendors/" + vendorId + "/orders/updateInvoices";
		String authorization = generateHmacSignature("POST", path, accessKey, secretKey);

		try {
			String payload = objectMapper.writeValueAsString(request);

			String response = restClient.post()
				.uri(domain + path)
				.header(HttpHeaders.AUTHORIZATION, authorization)
				.header("X-Requested-By", vendorId)
				.contentType(MediaType.APPLICATION_JSON)
				.accept(MediaType.APPLICATION_JSON)
				.body(payload)
				.retrieve()
				.body(String.class);

			CoupangInvoiceResponse invoiceResponse = objectMapper.readValue(response, CoupangInvoiceResponse.class);
			if (!invoiceResponse.isSuccessful()) {
				throw new RuntimeException(
					"쿠팡 송장업데이트 실패: " + invoiceResponse.failureReason());
			}
		} catch (RuntimeException e) {
			throw e;
		} catch (Exception e) {
			log.error("쿠팡 송장업데이트 실패: {}", e.getMessage());
			throw new RuntimeException("Coupang updateTracking failed", e);
		}
	}

	@Override
	public void acceptOrders(MarketCredential credential, List<String> shipmentBoxIds) {
		String vendorId = credential.getClientId();
		String accessKey = credential.getAccessKey();
		String secretKey = credential.getSecretKey();

		String path = "/v2/providers/openapi/apis/api/v4/vendors/" + vendorId + "/ordersheets/acknowledgement";
		String authorization = generateHmacSignature("PUT", path, accessKey, secretKey);

		try {
			var request = new CoupangAcceptOrdersRequest(vendorId, shipmentBoxIds);
			String payload = objectMapper.writeValueAsString(request);

			String response = restClient.put()
				.uri(domain + path)
				.header(HttpHeaders.AUTHORIZATION, authorization)
				.header("X-Requested-By", vendorId)
				.contentType(MediaType.APPLICATION_JSON)
				.accept(MediaType.APPLICATION_JSON)
				.body(payload)
				.retrieve()
				.body(String.class);

			JsonNode rootNode = objectMapper.readTree(response);
			if (!("SUCCESS".equals(rootNode.path("code").asText()) || "200".equals(rootNode.path("code").asText()))) {
				throw new RuntimeException(
					"Failed to accept orders via Coupang API: " + rootNode.path("message").asText());
			}
			List<String> rejected = new ArrayList<>();
			for (JsonNode box : rootNode.path("data").path("responseList")) {
				if (box.has("succeed") && !box.path("succeed").asBoolean()) {
					rejected.add(box.path("shipmentBoxId").asText() + " " + box.path("resultMessage").asText());
				}
			}
			if (!rejected.isEmpty()) {
				throw new RuntimeException("쿠팡이 발주확인을 거부했습니다: " + String.join(", ", rejected));
			}
		} catch (RuntimeException e) {
			throw e;
		} catch (Exception e) {
			log.error("쿠팡 주문 접수 실패 (shipmentBoxIds: {}): {}", shipmentBoxIds, e.getMessage());
			throw new RuntimeException("Coupang acceptOrders failed", e);
		}
	}

	@Override
	public void cancelOrder(MarketCredential credential, CoupangCancelOrderRequest request) {
		String vendorId = credential.getClientId();
		String accessKey = credential.getAccessKey();
		String secretKey = credential.getSecretKey();

		String path = "/v2/providers/openapi/apis/api/v5/vendors/" + vendorId
			+ "/orders/" + request.orderId() + "/cancel";
		String authorization = generateHmacSignature("POST", path, accessKey, secretKey);

		try {
			String payload = objectMapper.writeValueAsString(request);

			String response = restClient.post()
				.uri(domain + path)
				.header(HttpHeaders.AUTHORIZATION, authorization)
				.header("X-Requested-By", vendorId)
				.contentType(MediaType.APPLICATION_JSON)
				.accept(MediaType.APPLICATION_JSON)
				.body(payload)
				.retrieve()
				.body(String.class);

			CoupangCancelOrderResponse cancelResponse = objectMapper.readValue(response,
				CoupangCancelOrderResponse.class);
			if (!cancelResponse.isSuccessful()) {
				throw new RuntimeException(
					"쿠팡 주문취소 실패: " + cancelResponse.message());
			}
		} catch (RuntimeException e) {
			throw e;
		} catch (Exception e) {
			log.error("쿠팡 주문취소 실패 (orderId: {}): {}", request.orderId(), e.getMessage());
			throw new RuntimeException("Coupang cancelOrder failed", e);
		}
	}

	private String generateHmacSignature(String method, String url, String accessKey, String secretKey) {
		return CoupangHmacUtil.generateSignatureUtc(method, url, accessKey, secretKey);
	}
}
