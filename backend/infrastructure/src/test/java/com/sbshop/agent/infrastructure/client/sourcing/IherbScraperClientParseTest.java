package com.sbshop.agent.infrastructure.client.sourcing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sbshop.agent.core.application.sourcing.dto.ScrapedProductDto;
import com.sbshop.agent.core.domain.product.Product;
import com.sbshop.agent.core.domain.product.enums.MeasureUnit;
import com.sbshop.agent.infrastructure.client.sourcing.dto.IherbProductInfo;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

class IherbScraperClientParseTest {

	private final ObjectMapper mapper = new ObjectMapper();
	private IherbScraperClient client;

	@BeforeEach
	void setUp() {
		client = new IherbScraperClient(mapper);
	}

	@Test
	@DisplayName("현행 API: partNumber+imageIndices 3개 → cloudinary URL 3개 조합")
	void parsesCurrentApiImageIndicesIntoCloudinaryUrls() {
		String json = """
			{
			  "partNumber": "NOW-00453",
			  "imageIndices": [1, 2, 3],
			  "displayName": "Test Product",
			  "productName": "나우 테스트",
			  "brandName": "NOW",
			  "listPriceAmount": 12.99,
			  "discountPriceAmount": 10.49,
			  "isAvailableToPurchase": true
			}
			""";

		IherbProductInfo info = client.parseProductInfo(json, "https://www.iherb.com/pr/test/12345");

		assertThat(info).isNotNull();
		assertThat(info.imageLinks()).containsExactly(
			"https://cloudinary.images-iherb.com/image/upload/f_auto,q_auto:eco/images/now/now00453/l/1.jpg",
			"https://cloudinary.images-iherb.com/image/upload/f_auto,q_auto:eco/images/now/now00453/l/2.jpg",
			"https://cloudinary.images-iherb.com/image/upload/f_auto,q_auto:eco/images/now/now00453/l/3.jpg");
	}

	@Test
	@DisplayName("imageIndices 7개 → 5개로 상한 적용")
	void capsImagesAtFiveWhenIndicesExceedFive() {
		String json = """
			{
			  "partNumber": "NOW-00453",
			  "imageIndices": [1, 2, 3, 4, 5, 6, 7],
			  "productName": "나우 테스트",
			  "brandName": "NOW",
			  "listPriceAmount": 12.99,
			  "isAvailableToPurchase": true
			}
			""";

		IherbProductInfo info = client.parseProductInfo(json, "https://www.iherb.com/pr/test/12345");

		assertThat(info).isNotNull();
		assertThat(info.imageLinks()).hasSize(5);
		assertThat(info.imageLinks()).containsExactly(
			"https://cloudinary.images-iherb.com/image/upload/f_auto,q_auto:eco/images/now/now00453/l/1.jpg",
			"https://cloudinary.images-iherb.com/image/upload/f_auto,q_auto:eco/images/now/now00453/l/2.jpg",
			"https://cloudinary.images-iherb.com/image/upload/f_auto,q_auto:eco/images/now/now00453/l/3.jpg",
			"https://cloudinary.images-iherb.com/image/upload/f_auto,q_auto:eco/images/now/now00453/l/4.jpg",
			"https://cloudinary.images-iherb.com/image/upload/f_auto,q_auto:eco/images/now/now00453/l/5.jpg");
	}

	@Test
	@DisplayName("partNumber 없으면 이미지 빈 목록")
	void returnsEmptyImagesWhenPartNumberMissing() {
		String json = """
			{
			  "imageIndices": [1, 2],
			  "productName": "구 API 상품",
			  "brandName": "BRAND",
			  "listPriceAmount": 5.00,
			  "isAvailableToPurchase": true
			}
			""";

		IherbProductInfo info = client.parseProductInfo(json, "https://www.iherb.com/pr/test/99999");

		assertThat(info).isNotNull();
		assertThat(info.imageLinks()).isEmpty();
	}

	@Test
	@DisplayName("partNumber 멀티 세그먼트 — 첫 세그먼트만 brandLike에 사용")
	void useFirstSegmentAsBrandLike() {
		String json = """
			{
			  "partNumber": "GAL-36005",
			  "imageIndices": [1],
			  "productName": "갤럭시 테스트",
			  "brandName": "Galaxy",
			  "listPriceAmount": 9.99,
			  "isAvailableToPurchase": true
			}
			""";

		IherbProductInfo info = client.parseProductInfo(json, "https://www.iherb.com/pr/test/11111");

		assertThat(info).isNotNull();
		assertThat(info.imageLinks()).containsExactly(
			"https://cloudinary.images-iherb.com/image/upload/f_auto,q_auto:eco/images/gal/gal36005/l/1.jpg");
	}

	@Test
	@DisplayName("구 필드 imageGroups는 더 이상 이미지를 생성하지 않음(하위호환 확인)")
	void oldImageGroupsFieldProducesNoImages() {
		String json = """
			{
			  "imageGroups": [{"images": [{"url": "/old/image.jpg"}]}],
			  "productName": "구 API 상품",
			  "brandName": "OLD",
			  "listPriceAmount": 5.00,
			  "isAvailableToPurchase": true
			}
			""";

		IherbProductInfo info = client.parseProductInfo(json, "https://www.iherb.com/pr/test/77777");

		assertThat(info).isNotNull();
		assertThat(info.imageLinks()).isEmpty();
	}

	// D-372: 2026-11-29 실측 응답에는 productName·englishName·servingSize·unit 이 없고
	// displayName(현지화 이름)·brandName("영문 (한글)")·packageQuantity·packageQuantities 가 온다.
	private ObjectNode currentShape(String displayName) {
		ObjectNode node = mapper.createObjectNode();
		node.put("displayName", displayName);
		node.put("brandName", "California Gold Nutrition (캘리포니아골드뉴트리션)");
		node.put("packageQuantity", "454 g");
		node.set("packageQuantities", mapper.createObjectNode().put("imperial", "16 oz").put("metric", "454 g"));
		node.put("listPriceAmount", 12.99);
		node.put("isAvailableToPurchase", true);
		return node;
	}

	@ParameterizedTest(name = "{0} → {1}")
	@CsvSource(delimiter = '|', value = {
		"스포츠, 순수 성분 크레아틴 일수화물, 무맛, 454g(1lb) | 크레아틴 무맛 454g",
		"오메가3 피쉬 오일, 1,000mg, 소프트젤 500정 | 오메가3 피쉬 오일 1000mg 500캡슐",
		"마그네슘 시트레이트, 100mg, 베지 캡슐 100정 | 마그네슘 시트레이트 100mg 100캡슐",
		"베이직 B 복합체, 캡슐 60정 | 베이직 B 복합체 60캡슐",
		"칼슘 마그네슘 아연 + D3, 90정 | 칼슘 마그네슘 아연 D3 90정",
		"베이킹소다, 454g(16oz) | 베이킹소다 454g",
		"비타민 C, 1,000mg, 베지 타블렛 60정 | 비타민 C 1000mg 60정",
		"코엔자임 Q10, 100mg, 식물성 캡슐 120정 | 코엔자임 Q10 100mg 120캡슐",
		"엑스트라 스트렝스 고함량 프리미엄 오리지널 순수 루테인, 베지 소프트젤 60정 | 루테인 60캡슐",
		"아보카도 오일, 473ml(16fl oz) | 아보카도 오일 473ml",
		"초콜릿 맛 유청 단백질, 907g(2lb) | 초콜릿 맛 유청 단백질 907g",
		"오메가 3,6,9, 1,000mg, 소프트젤 120정 | 오메가 3 6 9 1000mg 120캡슐",
		"비타민 D3, 10,000IU, 소프트젤 360정 | 비타민 D3 10000IU 360캡슐",
		"오리지널 맛 유청 단백질, 907g | 오리지널 맛 유청 단백질 907g",
		"아보카도 오일, 16fl oz(473ml) | 아보카도 오일 473ml",
		"베이킹소다, 1lb(454g) | 베이킹소다 454g",
		"유청 단백질, 2lb(907g) | 유청 단백질 907g",
		"순수한 크레아틴, 454g | 순수한 크레아틴 454g",
		"오리지널스 땅콩버터, 454g | 오리지널스 땅콩버터 454g"})
	@DisplayName("D-372: 기본명 제안 — 쉼표·'+' 제거, 영미 단위 괄호 제거, 캡슐류는 N캡슐·타블렛류는 N정, 수식어·CGN 서브 브랜드 제거, 맛은 유지")
	void suggestsBaseNameFromDisplayNameWhenProductNameIsAbsent(String displayName, String expected) {
		IherbProductInfo info = client.parseProductInfo(currentShape(displayName).toString(),
			"https://www.iherb.com/pr/test/12345");

		assertThat(info).isNotNull();
		assertThat(info.productName()).isEqualTo(expected);
	}

	@Test
	@DisplayName("D-372: 서브 브랜드 '스포츠'는 캘리포니아골드뉴트리션 상품에서만 뺀다")
	void removesSportsSubBrandOnlyForCaliforniaGoldNutrition() {
		ObjectNode body = currentShape("스포츠, 크레아틴, 454g");
		body.put("brandName", "NOW Foods (나우푸드)");

		IherbProductInfo info = client.parseProductInfo(body.toString(), "https://www.iherb.com/pr/test/12345");

		assertThat(info.productName()).isEqualTo("스포츠 크레아틴 454g");
	}

	@Test
	@DisplayName("D-372: 수식어는 기본명에서만 지우고 브랜드에서는 지우지 않는다")
	void keepsModifierWordsInBrand() {
		ObjectNode body = currentShape("오리지널 크런치 땅콩버터, 454g(16oz)");
		body.put("brandName", "Original Foods (오리지널)");

		IherbProductInfo info = client.parseProductInfo(body.toString(), "https://www.iherb.com/pr/test/12345");

		assertThat(info.brandName()).isEqualTo("오리지널");
		assertThat(info.productName()).isEqualTo("크런치 땅콩버터 454g");
		assertThat(Product.composeMarketName(info.brandName(), info.productName(), 1))
			.isEqualTo("오리지널 크런치 땅콩버터 454g");
	}

	@ParameterizedTest(name = "{0} → {1}")
	@CsvSource(delimiter = '|', value = {
		"California Gold Nutrition (캘리포니아골드뉴트리션) | 캘리포니아골드뉴트리션",
		"California Gold Nutrition (캘리포니아 골드 뉴트리션) | 캘리포니아골드뉴트리션",
		"California Gold Nutrition | 캘리포니아골드뉴트리션",
		"Original Foods (오리지널푸드) | 오리지널푸드",
		"NOW Foods | NOW Foods",
		"Life Extension (USA) | Life Extension (USA)"})
	@DisplayName("D-372: 브랜드는 '영문 (한글)'이면 한글만, 캘리포니아골드뉴트리션은 늘 고정 표기, 괄호 안에 한글이 없으면 그대로")
	void keepsOnlyKoreanBrandInsideParentheses(String brandName, String expected) {
		ObjectNode body = currentShape("베이킹소다, 454g(16oz)");
		body.put("brandName", brandName);

		IherbProductInfo info = client.parseProductInfo(body.toString(), "https://www.iherb.com/pr/test/12345");

		assertThat(info).isNotNull();
		assertThat(info.brandName()).isEqualTo(expected);
	}

	@Test
	@DisplayName("D-372: englishName 이 없으면 영문명 칸에 정리 전 displayName 원문을 쓰고, 있으면 englishName 을 쓴다")
	void usesRawDisplayNameAsOriginalNameUnlessEnglishNameIsPresent() {
		ObjectNode body = currentShape("오메가3 피쉬 오일, 1,000mg, 소프트젤 500정");
		IherbProductInfo withoutEnglish = client.parseProductInfo(body.toString(), "https://www.iherb.com/pr/t/1");
		body.put("englishName", "Omega-3 Fish Oil, 1,000 mg, 500 Fish Gelatin Softgels");
		IherbProductInfo withEnglish = client.parseProductInfo(body.toString(), "https://www.iherb.com/pr/t/1");

		assertThat(withoutEnglish.englishName()).isEqualTo("오메가3 피쉬 오일, 1,000mg, 소프트젤 500정");
		assertThat(withEnglish.englishName()).isEqualTo("Omega-3 Fish Oil, 1,000 mg, 500 Fish Gelatin Softgels");
	}

	@Test
	@DisplayName("D-372: 용량·단위는 packageQuantities.metric 을 먼저 쓰고, 없으면 packageQuantity 를 쓴다")
	void readsCapacityFromMetricPackageQuantityThenPackageQuantity() {
		ObjectNode metric = currentShape("베이킹소다, 454g(16oz)");
		metric.put("packageQuantity", "999 g");
		ObjectNode countOnly = currentShape("오메가3 피쉬 오일, 1,000mg, 소프트젤 500정");
		countOnly.remove("packageQuantities");
		countOnly.put("packageQuantity", "500 개");

		IherbProductInfo fromMetric = client.parseProductInfo(metric.toString(), "https://www.iherb.com/pr/t/1");
		IherbProductInfo fromPackage = client.parseProductInfo(countOnly.toString(), "https://www.iherb.com/pr/t/2");

		assertThat(fromMetric.capacity()).isEqualByComparingTo("454");
		assertThat(fromMetric.unit()).isEqualTo("g");
		assertThat(fromPackage.capacity()).isEqualByComparingTo("500");
		assertThat(fromPackage.unit()).isEqualTo("개");
	}

	@Test
	@DisplayName("D-372: 옛 응답(productName·englishName·servingSize·unit)은 지금까지처럼 읽는다")
	void legacyShapeKeepsPreviousMapping() {
		String json = """
			{
			  "productName": "나우 테스트",
			  "englishName": "Now Test",
			  "brandName": "NOW",
			  "servingSize": "120",
			  "unit": "Capsules",
			  "listPriceAmount": 5.00,
			  "isAvailableToPurchase": true
			}
			""";

		IherbProductInfo info = client.parseProductInfo(json, "https://www.iherb.com/pr/test/99999");

		assertThat(info.productName()).isEqualTo("나우 테스트");
		assertThat(info.englishName()).isEqualTo("Now Test");
		assertThat(info.brandName()).isEqualTo("NOW");
		assertThat(info.capacity()).isEqualByComparingTo("120");
		assertThat(info.unit()).isEqualTo("Capsules");
	}

	@ParameterizedTest(name = "{0} → {1}")
	@CsvSource(delimiter = '|', value = {"500 개 | 500 | 개 | EA", "454 g | 454 | g | G", "2.27 kg | 2.27 | kg | KG"})
	@DisplayName("D-372: 수동 등록 경로의 ScrapedProductDto 는 새 응답에서 기본명·브랜드·용량·단위를 채운다")
	void manualRegistrationDtoIsFilledFromCurrentShape(String metric, String capacity, String unit, String measureUnit)
		throws Exception {
		ObjectNode body = currentShape("오메가3 피쉬 오일, 1,000mg, 소프트젤 500정");
		body.set("packageQuantities", mapper.createObjectNode().put("metric", metric));
		HttpClient http = mock(HttpClient.class);
		@SuppressWarnings("unchecked")
		HttpResponse<String> response = mock(HttpResponse.class);
		ReflectionTestUtils.setField(client, "httpClient", http);
		when(response.statusCode()).thenReturn(200);
		when(response.body()).thenReturn(body.toString());
		when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);

		ScrapedProductDto dto = client.crawlProductInfoAsDto("https://kr.iherb.com/pr/omega-3/12345");

		assertThat(dto.baseName()).isEqualTo("오메가3 피쉬 오일 1000mg 500캡슐");
		assertThat(dto.brand()).isEqualTo("캘리포니아골드뉴트리션");
		assertThat(dto.originalName()).isEqualTo("오메가3 피쉬 오일, 1,000mg, 소프트젤 500정");
		assertThat(dto.capacity()).isEqualByComparingTo(capacity);
		assertThat(dto.unit()).isEqualTo(unit);
		assertThat(dto.inferMeasureUnit()).isEqualTo(MeasureUnit.valueOf(measureUnit));
	}

	@Test
	@DisplayName("D-372: CGN 크레아틴 예 — 기본명 '크레아틴 무맛 454g', 상품명 '캘리포니아골드뉴트리션 크레아틴 무맛 454g'")
	void californiaGoldCreatineExampleBecomesConfirmedProductName() {
		IherbProductInfo info = client.parseProductInfo(
			currentShape("스포츠, 순수 성분 크레아틴 일수화물, 무맛, 454g(1lb)").toString(),
			"https://www.iherb.com/pr/test/12345");

		assertThat(info.productName()).isEqualTo("크레아틴 무맛 454g");
		assertThat(Product.composeMarketName(info.brandName(), info.productName(), 1))
			.isEqualTo("캘리포니아골드뉴트리션 크레아틴 무맛 454g");
	}
}
