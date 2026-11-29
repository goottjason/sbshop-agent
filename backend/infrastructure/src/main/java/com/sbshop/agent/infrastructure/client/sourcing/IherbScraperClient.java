package com.sbshop.agent.infrastructure.client.sourcing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sbshop.agent.core.application.product.dto.StockCheckResult;
import com.sbshop.agent.core.application.product.port.ProductInfoCrawlerPort;
import com.sbshop.agent.core.application.product.port.VendorAwareStockCrawler;
import com.sbshop.agent.core.application.sourcing.dto.ScrapedProductDto;
import com.sbshop.agent.core.application.sourcing.dto.SourcingCrawlResult;
import com.sbshop.agent.core.domain.product.enums.StockStatus;
import com.sbshop.agent.core.domain.product.enums.VendorType;
import com.sbshop.agent.infrastructure.client.sourcing.dto.IherbProductInfo;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@Primary
@RequiredArgsConstructor
public class IherbScraperClient implements VendorAwareStockCrawler, ProductInfoCrawlerPort {

	private final HttpClient httpClient = HttpClient.newBuilder()
		.connectTimeout(Duration.ofSeconds(10))
		.build();
	private final ObjectMapper objectMapper;

	@Override
	public VendorType vendor() {
		return VendorType.IHB;
	}

	@Override
	public StockStatus checkStockStatus(String sourceUrl) {
		StockCheckResult result = checkStockWithDetails(sourceUrl);
		return result != null ? result.status() : StockStatus.OUT_OF_STOCK;
	}

	@Override
	public StockCheckResult checkStockWithDetails(String sourceUrl) {
		String productId = extractProductId(sourceUrl);
		if (productId == null) {
			throw new IllegalStateException("아이허브 재고 판정 불가 — 상품 ID 를 뽑을 수 없는 URL 이다: "
				+ sourceUrl + " (아이허브 상품이 맞는지 확인 필요. 품절로 단정하지 않는다)");
		}

		String apiUrl = "https://catalog.app.iherb.com/product/" + productId;
		int maxRetries = 3;

		for (int i = 0; i <= maxRetries; i++) {
			try {
				HttpRequest request = HttpRequest.newBuilder()
					.uri(URI.create(apiUrl))
					.header("User-Agent",
						"Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
					.header("Accept", "application/json")
					.header("Accept-Language", "en-US,en;q=0.9")
					.header("Referer", "https://www.iherb.com/")
					.GET()
					.build();

				HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

				if (response.statusCode() == 200) {
					return parseResponse(response.body());
				} else if (response.statusCode() == 403) {
					log.warn("아이허브 403 차단. 재시도 중... ({}/{})", i + 1, maxRetries);
					Thread.sleep(2000L * (i + 1));
				} else if (response.statusCode() == 404) {
					log.warn("아이허브 상품 없음 (404) — 원본 소멸로 기록: {}", productId);
					return new StockCheckResult(StockStatus.OUT_OF_STOCK, null, 0, null, true, null,
						com.sbshop.agent.core.domain.product.enums.SourceGoneReason.LINK_DEAD);
				} else {
					if (i == maxRetries) {
						throw new RuntimeException("HTTP 상태 코드 에러: " + response.statusCode());
					}
				}
			} catch (Exception e) {
				if (i == maxRetries) {
					throw new IllegalStateException("아이허브 재고 판정 불가 — 조회가 끝내 실패했다: "
						+ productId + " (차단·순단일 수 있다. 품절로 단정하지 않는다)", e);
				}
			}
		}
		throw new IllegalStateException("아이허브 재고 판정 불가 — 재시도를 모두 소진했다: " + productId
			+ " (품절로 단정하지 않는다)");
	}

	public IherbProductInfo crawlProductInfo(String url) {
		return crawlProductInfo(url, this::parseProductInfo, false);
	}

	private <T> T crawlProductInfo(String url, java.util.function.BiFunction<String, String, T> parser,
		boolean contentReview) {
		String productId = extractProductId(url);
		if (productId == null) {
			log.error("아이허브 상품 ID 추출 실패. url={}", url);
			return null;
		}

		String apiUrl = "https://catalog.app.iherb.com/product/" + productId;
		for (int i = 0; i <= 3; i++) {
			try {
				HttpRequest request = HttpRequest.newBuilder()
					.uri(URI.create(apiUrl))
					.timeout(Duration.ofSeconds(30))
					.header("User-Agent",
						"Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
					.header("Accept", "application/json")
					.header("Accept-Language", "en-US,en;q=0.9")
					.header("Referer", "https://www.iherb.com/")
					.GET()
					.build();

				if (contentReview)
					com.sbshop.agent.core.application.product.source.ProductSourceHttpGuard.check();
				HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
				if (response.statusCode() == 200) {
					return parser.apply(response.body(), url);
				} else if (response.statusCode() == 429) {
					throw new com.sbshop.agent.core.application.product.content.ProductContentThrottledException(
						com.sbshop.agent.infrastructure.client.smartstore.client.InspectionRetryAfter.parse(
							response.headers().firstValue("Retry-After").orElse(null), java.time.Instant.now()));
				} else if (contentReview) {
					throw com.sbshop.agent.core.application.product.content.ProductContentFailureException
						.http(response.statusCode());
				} else if (response.statusCode() == 403) {
					log.warn("아이허브 403 차단. 재시도 중... ({}/3)", i + 1);
					Thread.sleep(2000L * (i + 1));
				}
			} catch (com.sbshop.agent.core.application.product.content.ProductContentThrottledException e) {
				throw e;
			} catch (com.sbshop.agent.core.application.product.content.ProductContentFailureException e) {
				throw e;
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException("아이허브 콘텐츠 수집 중단", e);
			} catch (Exception e) {
				if (i == 3) {
					if (contentReview)
						throw new com.sbshop.agent.core.application.product.content.ProductContentFailureException(
							com.sbshop.agent.core.application.product.content.ProductContentFailureException.Code.SOURCE_REQUEST_FAILED);
					log.error("아이허브 상품 정보 크롤링 실패: {}", url, e);
				}
			}
		}
		return null;
	}

	@Override
	public ScrapedProductDto crawlProductInfoAsDto(String url) {
		IherbProductInfo info = crawlProductInfo(url);
		return info != null ? toScrapedDto(info) : null;
	}

	/** Refresh reviews must see every source image; the registration path retains its legacy five-image cap. */
	public ScrapedProductDto crawlProductContentAsDto(String url) {
		return crawlProductInfo(url,
			new com.sbshop.agent.infrastructure.client.sourcing.content.IherbContentCatalogParser(objectMapper)::parse,
			true);
	}

	@Override
	public SourcingCrawlResult crawlProducts(List<String> urls) {
		List<ScrapedProductDto> succeeded = new ArrayList<>();
		List<SourcingCrawlResult.SourcingFailure> failed = new ArrayList<>();
		for (String url : urls) {
			try {
				ScrapedProductDto dto = crawlProductInfoAsDto(url);
				if (dto != null) {
					succeeded.add(dto);
				} else {
					failed.add(new SourcingCrawlResult.SourcingFailure(url, "크롤 결과를 가져오지 못했습니다"));
				}
				Thread.sleep(500 + (long)(Math.random() * 500));
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				break;
			} catch (Exception e) {
				log.error("소싱 실패: {}", url, e);
				failed.add(new SourcingCrawlResult.SourcingFailure(url, e.getMessage()));
			}
		}
		return new SourcingCrawlResult(succeeded, failed);
	}

	IherbProductInfo parseProductInfo(String body, String sourceUrl) {
		return parseProductInfo(body, sourceUrl, true);
	}

	IherbProductInfo parseProductInfo(String body, String sourceUrl, boolean limitImages) {
		try {
			JsonNode root = objectMapper.readTree(body);

			// D-372: 현행 응답(2026-11-29 실측)은 productName·englishName 대신 displayName(현지화 이름)을 준다.
			String displayName = nonBlankText(root.path("displayName"));
			String legacyName = root.path("productName").asText("");
			String brandName = koreanBrand(root.path("brandName").asText(""));
			String productName = displayName != null ? suggestBaseName(displayName, brandName) : legacyName;
			String englishName = nonBlankText(root.path("englishName"));
			if (englishName == null)
				englishName = displayName != null ? displayName : root.path("englishName").asText(legacyName);

			BigDecimal listPrice = BigDecimal.valueOf(root.path("listPriceAmount").asDouble(0));
			BigDecimal discountPrice = BigDecimal.valueOf(root.path("discountPriceAmount").asDouble(0));
			int discountType = root.path("discountType").asInt(0);
			int couponRate = root.path("couponDiscountPercentage").asInt(0);
			int salesDiscount = root.path("salesDiscountPercentage").asInt(0);

			boolean isAvailable = root.path("isAvailableToPurchase").asBoolean(false);

			List<String> imageLinks = new ArrayList<>();
			String partNumber = root.path("partNumber").asText(null);
			JsonNode imageIndices = root.path("imageIndices");
			if (partNumber != null && imageIndices.isArray()) {
				String brandLike = partNumber.split("-")[0].toLowerCase();
				String part = partNumber.toLowerCase().replace("-", "");
				int count = 0;
				for (JsonNode idxNode : imageIndices) {
					if (limitImages && count >= 5)
						break;
					if (!limitImages
						&& (!idxNode.isIntegralNumber() || !idxNode.canConvertToInt() || idxNode.intValue() < 0))
						throw new IllegalArgumentException("아이허브 이미지 인덱스 형식을 확인할 수 없습니다.");
					imageLinks.add(String.format(
						"https://cloudinary.images-iherb.com/image/upload/f_auto,q_auto:eco/images/%s/%s/l/%d.jpg",
						brandLike, part, idxNode.asInt()));
					count++;
				}
				if (!limitImages && new java.util.HashSet<>(imageLinks).size() != imageLinks.size())
					throw new IllegalArgumentException("아이허브 이미지 인덱스가 중복되었습니다.");
			}

			String categoryPath = root.path("userCategoryPath").asText("");
			String htmlDescription = root.path("htmlDescription").asText("");

			BigDecimal capacity = BigDecimal.ZERO;
			String unit = root.path("unit").asText("");
			Matcher quantity = packageQuantity(root.path("packageQuantities").path("metric"));
			if (quantity == null)
				quantity = packageQuantity(root.path("packageQuantity"));
			if (quantity != null) {
				capacity = new BigDecimal(quantity.group(1).replace(",", ""));
				unit = quantity.group(2);
			} else {
				try {
					String servingSize = root.path("servingSize").asText("");
					if (!servingSize.isEmpty()) {
						capacity = new BigDecimal(servingSize.replaceAll("[^0-9.]", ""));
					}
				} catch (Exception ignored) {}
			}

			return new IherbProductInfo(
				productName, englishName, brandName,
				listPrice, discountPrice, discountType, couponRate, salesDiscount,
				isAvailable, imageLinks, categoryPath, htmlDescription,
				capacity, unit, sourceUrl);
		} catch (Exception e) {
			log.error("아이허브 상품 정보 파싱 실패", e);
			return null;
		}
	}

	// ── D-372 기본명 제안 규칙(사용자 확정 2026-11-29) ──
	/** 천 단위 쉼표만(뒤에 숫자가 정확히 3자리): "1,000mg" → "1000mg". "3,6,9" 는 공백으로 간다. */
	private static final Pattern DIGIT_GROUP_COMMA = Pattern.compile("(?<=\\d),(?=\\d{3}(?!\\d))");
	/** 같은 양의 영미 단위 괄호 표기: "454g(1lb)" → "454g", "473ml(16fl oz)" → "473ml". */
	private static final Pattern IMPERIAL_IN_PARENTHESES = Pattern.compile(
		"\\s*\\(\\s*[0-9][0-9.,/]*\\s*(?:fl\\.?\\s*oz|oz|lbs?)\\.?\\s*\\)", Pattern.CASE_INSENSITIVE);
	/** 영미 단위가 앞이고 한국 단위가 괄호인 꼴: "16fl oz(473ml)" → "473ml", "1lb(454g)" → "454g". */
	private static final Pattern IMPERIAL_BEFORE_METRIC = Pattern.compile(
		"(?<![0-9.])[0-9][0-9.,/]*\\s*(?:fl\\.?\\s*oz|oz|lbs?)\\.?\\s*\\(\\s*([0-9][0-9.,]*\\s*(?:kg|mg|ml|g|l))\\s*\\)",
		Pattern.CASE_INSENSITIVE);
	/** 캡슐류 제형 단어(긴 것부터). 갯수 앞에 오면 지우고 "N정"을 "N캡슐"로 쓴다. */
	private static final String CAPSULE_FORMS = "베지 소프트젤|소프트젤|베지 캡슐|베지캡슐|식물성 캡슐|캡슐";
	/** 타블렛류 제형 단어. 갯수 앞에 오면 지우고 "N정"은 그대로 둔다. */
	private static final String TABLET_FORMS = "베지 타블렛|타블렛";
	private static final Pattern CAPSULE_FORM_COUNT = Pattern.compile(
		"(?<!\\S)(?:" + CAPSULE_FORMS + ")\\s*([0-9]+)\\s*정");
	private static final Pattern FORM_BEFORE_COUNT = Pattern.compile(
		"(?<!\\S)(?:" + CAPSULE_FORMS + "|" + TABLET_FORMS + ")\\s*(?=[0-9])");
	/** 기본명 제안에서 지우는 수식어(단어 단위). 브랜드에는 쓰지 않는다. 늘릴 때는 여기에만 더한다. */
	static final List<String> BASE_NAME_MODIFIERS = List.of(
		"순수 성분", "순수", "프리미엄", "오리지널", "고함량", "엑스트라 스트렝스", "일수화물");
	private static final Pattern MODIFIERS = Pattern.compile(BASE_NAME_MODIFIERS.stream()
		.sorted(Comparator.comparingInt(String::length).reversed())
		.map(Pattern::quote)
		// 바로 뒤에 "맛"이 오면 맛 표기("오리지널 맛")이므로 지우지 않는다.
		.collect(Collectors.joining("|", "(?<!\\S)(?:", ")(?!\\S)(?!\\s+맛(?!\\S))")));
	/** 브랜드별 서브 브랜드 — 기본명 맨 앞에 오면 뺀다. */
	static final Map<String, List<String>> SUB_BRANDS = Map.of("캘리포니아골드뉴트리션", List.of("스포츠"));
	/** 브랜드 고정 표기 — 영문 이름(소문자) → 표기. 괄호 안 한글이 다르게 와도 이 표기를 쓴다. */
	static final Map<String, String> FIXED_BRANDS = Map.of("california gold nutrition", "캘리포니아골드뉴트리션");
	private static final Pattern TRAILING_PARENTHESES = Pattern.compile("\\s*\\([^()]*\\)\\s*$");
	private static final Pattern BRAND_WITH_KOREAN = Pattern.compile("^.*\\(([^()]*\\p{IsHangul}[^()]*)\\)\\s*$");
	private static final Pattern PACKAGE_QUANTITY = Pattern.compile("^\\s*([0-9][0-9,]*(?:\\.[0-9]+)?)\\s*(\\S.*?)\\s*$");

	private static String nonBlankText(JsonNode node) {
		return node.isTextual() && !node.textValue().isBlank() ? node.textValue() : null;
	}

	/**
	 * "스포츠, 순수 성분 크레아틴 일수화물, 무맛, 454g(1lb)"(CGN) → "크레아틴 무맛 454g",
	 * "오메가3 피쉬 오일, 1,000mg, 소프트젤 500정" → "오메가3 피쉬 오일 1000mg 500캡슐". 맛 표기는 남긴다.
	 */
	static String suggestBaseName(String displayName, String brand) {
		String name = DIGIT_GROUP_COMMA.matcher(displayName).replaceAll("").replace(',', ' ').replace('+', ' ');
		name = IMPERIAL_BEFORE_METRIC.matcher(name).replaceAll("$1");
		name = IMPERIAL_IN_PARENTHESES.matcher(name).replaceAll("");
		name = CAPSULE_FORM_COUNT.matcher(name).replaceAll("$1캡슐");
		name = FORM_BEFORE_COUNT.matcher(name).replaceAll("");
		name = MODIFIERS.matcher(name).replaceAll(" ");
		name = name.replaceAll("\\s+", " ").trim();
		for (String subBrand : SUB_BRANDS.getOrDefault(brand, List.of())) {
			if (name.startsWith(subBrand + " "))
				name = name.substring(subBrand.length()).trim();
		}
		return name;
	}

	/**
	 * "California Gold Nutrition (캘리포니아골드뉴트리션)" → "캘리포니아골드뉴트리션".
	 * 고정 표기 브랜드는 늘 그 표기, 그 밖에는 괄호 안에 한글이 있을 때만 한글, 없으면 그대로.
	 */
	static String koreanBrand(String brandName) {
		String english = TRAILING_PARENTHESES.matcher(brandName).replaceFirst("").trim();
		String fixed = FIXED_BRANDS.get(english.toLowerCase(Locale.ROOT));
		if (fixed != null)
			return fixed;
		Matcher matcher = BRAND_WITH_KOREAN.matcher(brandName);
		return matcher.matches() ? matcher.group(1).trim() : brandName;
	}

	/** "454 g" → (454, g), "500 개" → (500, 개). 형식이 다르면 null. */
	private static Matcher packageQuantity(JsonNode node) {
		String text = nonBlankText(node);
		if (text == null)
			return null;
		Matcher matcher = PACKAGE_QUANTITY.matcher(text);
		return matcher.matches() ? matcher : null;
	}

	StockCheckResult parseResponse(String body) {
		try {
			JsonNode root = objectMapper.readTree(body);
			if (root == null || !root.isObject()) {
				throw new IllegalStateException("응답이 JSON 객체가 아니다");
			}

			JsonNode availableNode = root.path("isAvailableToPurchase");
			if (!availableNode.isBoolean()) {
				throw new IllegalStateException("판매 가능 여부(isAvailableToPurchase)가 boolean이 아니다");
			}
			boolean isAvailable = availableNode.booleanValue();
			StockStatus status = isAvailable ? StockStatus.IN_STOCK : StockStatus.OUT_OF_STOCK;

			BigDecimal costPrice = null;
			double discountAmount = root.path("discountPriceAmount").asDouble(0);
			double listAmount = root.path("listPriceAmount").asDouble(0);
			if (discountAmount > 0 && (listAmount <= 0 || discountAmount >= listAmount)) {
				costPrice = BigDecimal.valueOf(discountAmount);
			} else if (listAmount > 0) {
				costPrice = BigDecimal.valueOf(listAmount);
			}
			if (costPrice == null) {
				JsonNode priceNode = root.path("price");
				if (!priceNode.isMissingNode()) {
					JsonNode discountNode = priceNode.path("discount");
					if (!discountNode.isMissingNode() && discountNode.has("amount")) {
						costPrice = new BigDecimal(discountNode.path("amount").asText("0"));
					} else if (priceNode.has("listPrice")) {
						costPrice = new BigDecimal(priceNode.path("listPrice").asText("0"));
					}
				}
			}

			Integer stock = null;
			JsonNode stockNode = root.path("stockQuantity");
			if (!stockNode.isMissingNode() && !stockNode.isNull()) {
				if (!stockNode.isIntegralNumber() || !stockNode.canConvertToInt() || stockNode.intValue() < 0) {
					throw new IllegalStateException("재고 수량(stockQuantity)이 유효한 비음수 정수가 아니다");
				}
				stock = stockNode.intValue();
			}

			LocalDate restockDate = null;
			JsonNode availabilityNode = root.path("expectedAvailability");
			if (!availabilityNode.isMissingNode() && !availabilityNode.isNull()) {
				try {
					restockDate = LocalDate.parse(availabilityNode.asText().substring(0, 10),
						DateTimeFormatter.ISO_LOCAL_DATE);
				} catch (Exception e) {
					log.debug("입고예정일 파싱 실패: {}", availabilityNode.asText());
				}
			}
			if (restockDate == null) {
				JsonNode backOrderNode = root.path("backOrderDate");
				if (!backOrderNode.isMissingNode() && !backOrderNode.isNull()) {
					try {
						restockDate = LocalDate.parse(backOrderNode.asText().substring(0, 10),
							DateTimeFormatter.ISO_LOCAL_DATE);
					} catch (Exception e) {
						log.debug("backOrderDate 파싱 실패: {}", backOrderNode.asText());
					}
				}
			}

			log.info("아이허브 크롤링 결과 - status: {}, costPrice: {}, stock: {}, restockDate: {}",
				status, costPrice, stock, restockDate);

			return new StockCheckResult(status, costPrice, stock, restockDate);
		} catch (Exception e) {
			throw new IllegalStateException("아이허브 재고 판정 불가 — 응답을 해석하지 못했다"
				+ " (품절로 단정하지 않는다): " + snippet(body), e);
		}
	}

	private static String snippet(String body) {
		if (body == null) {
			return "null";
		}
		String flat = body.replaceAll("\\s+", " ").trim();
		return flat.length() <= 120 ? flat : flat.substring(0, 120) + "…";
	}

	private String extractProductId(String url) {
		if (url == null)
			return null;
		Pattern pattern = Pattern.compile("/product/(\\d+)");
		Matcher matcher = pattern.matcher(url);
		if (matcher.find())
			return matcher.group(1);

		pattern = Pattern.compile("/pr/[^/]+/(\\d+)");
		matcher = pattern.matcher(url);
		return matcher.find() ? matcher.group(1) : null;
	}

	private ScrapedProductDto toScrapedDto(IherbProductInfo info) {
		return ScrapedProductDto.builder()
			.sourceUrl(info.sourceUrl())
			.baseName(info.productName())
			.originalName(info.englishName())
			.brand(info.brandName())
			.costPrice(info.discountPrice() != null && info.discountPrice().compareTo(BigDecimal.ZERO) > 0
				? info.discountPrice() : info.listPrice())
			.listPrice(info.listPrice())
			.discountPrice(info.discountPrice())
			.discountType(info.discountType())
			.couponRate(info.couponRate())
			.salesDiscount(info.salesDiscount())
			.isAvailable(info.isAvailable())
			.sourceImages(info.imageLinks())
			.rawSourceHtml(info.htmlDescription())
			.rawCategory(info.categoryPath())
			.capacity(info.capacity())
			.unit(info.unit())
			.vendor(VendorType.IHB)
			.build();
	}
}
