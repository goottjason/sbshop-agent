package com.sbshop.agent.core.domain.product;

import com.sbshop.agent.core.domain.product.dto.ProductCreateCommand;
import com.sbshop.agent.core.domain.product.dto.ProductUpdateCommand;
import com.sbshop.agent.core.domain.product.enums.MeasureUnit;
import com.sbshop.agent.core.domain.product.enums.ProductCategory;
import com.sbshop.agent.core.domain.product.enums.VendorType;
import static org.assertj.core.api.Assertions.assertThat;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ProductTest {
	@Test
	@DisplayName("ProductCreateCommand로 상품을 생성하면 모든 필드가 올바르게 설정된다")
	void create_fromCommand_setsAllFields() {
		ProductCreateCommand command = new ProductCreateCommand(
			"https://www.iherb.com/product/12345",
			new BigDecimal("25.00"),
			"Magnesium Taurate",
			"Magnesium Taurate 400mg",
			"KAL",
			"USA",
			new BigDecimal("0.5"),
			new BigDecimal("400"),
			MeasureUnit.TABLET,
			List.of("https://img.iherb.com/1.jpg", "https://img.iherb.com/2.jpg"),
			List.of("https://r2.dev/img1.jpg", "https://r2.dev/img2.jpg"),
			"<div>description</div>",
			"비타민/미네랄",
			true,
			2,
			new BigDecimal("20"),
			VendorType.IHB, null);

		Product product = Product.create("260707IHB001", command);

		assertThat(product.getSbCode()).isEqualTo("260707IHB001");
		assertThat(product.getBrand()).isEqualTo("KAL");
		assertThat(product.getBaseName()).isEqualTo("Magnesium Taurate");
		assertThat(product.getCategory()).isEqualTo(ProductCategory.SUPPLEMENT);
		assertThat(product.getSourcingInfo().getHsCode()).isEqualTo("2106.90.9099");
		assertThat(product.getSourcingInfo().getVendor()).isEqualTo(VendorType.IHB);
		assertThat(product.getLogisticsInfo().getStock()).isEqualTo(999);
		assertThat(product.getLogisticsInfo().getBundleQuantity()).isEqualTo(2);
		assertThat(product.getPriceInfo().getCostPrice()).isEqualByComparingTo("25.00");
		assertThat(product.getPriceInfo().getMarginRate()).isEqualByComparingTo("20");
		assertThat(product.getHostedImages()).hasSize(2);
		assertThat(product.getRepImageUrl()).isEqualTo("https://r2.dev/img1.jpg");
		assertThat(product.getDetailHtml()).contains("KAL");
		assertThat(product.getDetailHtml()).contains("https://r2.dev/img1.jpg");
		assertThat(product.getSearchKeywords()).contains("KAL");
	}

	@Test
	@DisplayName("ProductUpdateCommand로 가격과 재고를 부분 업데이트한다")
	void update_priceStock_updatesOnlyPriceAndStock() {
		ProductCreateCommand createCmd = new ProductCreateCommand(
			"url", new BigDecimal("10"), "base", "orig", "brand", "US",
			BigDecimal.ONE, BigDecimal.TEN, MeasureUnit.TABLET,
			List.of(), List.of("https://r2.dev/img.jpg"), "html", "비타민",
			true, 1, BigDecimal.ZERO, VendorType.IHB, null);
		Product product = Product.create("260707IHB002", createCmd);

		BigDecimal originalCost = product.getPriceInfo().getCostPrice();
		Integer originalStock = product.getLogisticsInfo().getStock();

		ProductUpdateCommand update = new ProductUpdateCommand(
			null, null, null, null, null,
			null, null, null, null, null, null, new BigDecimal("50000"),
			100, null, null,
			null, null, null,
			null, null, null, null, null,
			null, null, null, null, null);
		product.update(update);

		assertThat(product.getPriceInfo().getSalePrice()).isEqualByComparingTo("50000");
		assertThat(product.getPriceInfo().getCostPrice()).isEqualByComparingTo(originalCost);
		assertThat(product.getLogisticsInfo().getStock()).isEqualTo(100);
		assertThat(product.getLogisticsInfo().getBundleQuantity()).isEqualTo(1);
	}

	@Test
	@DisplayName("F-PROD-13: 빈 이미지 리스트로 업데이트하면 기존 이미지가 전부 제거된다")
	void update_emptyImageList_clearsAllImages() {
		ProductCreateCommand createCmd = new ProductCreateCommand(
			"url", new BigDecimal("10"), "base", "orig", "brand", "US",
			BigDecimal.ONE, BigDecimal.TEN, MeasureUnit.TABLET,
			List.of("https://img.iherb.com/1.jpg"), List.of("https://r2.dev/img.jpg"),
			"html", "비타민",
			true, 1, BigDecimal.ZERO, VendorType.IHB, null);
		Product product = Product.create("260707IHB003", createCmd);
		assertThat(product.getSourceImages()).hasSize(1);
		assertThat(product.getHostedImages()).hasSize(1);

		ProductUpdateCommand clearImages = new ProductUpdateCommand(
			null, null, null, null, null,
			null, null, null, null, null, null, null,
			null, null, null,
			null, null, null,
			null, null, null, null, null,
			List.of(), List.of(), null, null, null);
		product.update(clearImages);

		assertThat(product.getSourceImages()).isEmpty();
		assertThat(product.getHostedImages()).isEmpty();
	}

	@Test
	@DisplayName("F-PROD-13: null 이미지 리스트로 업데이트하면 기존 이미지가 유지된다")
	void update_nullImageList_keepsExistingImages() {
		ProductCreateCommand createCmd = new ProductCreateCommand(
			"url", new BigDecimal("10"), "base", "orig", "brand", "US",
			BigDecimal.ONE, BigDecimal.TEN, MeasureUnit.TABLET,
			List.of("https://img.iherb.com/1.jpg"), List.of("https://r2.dev/img.jpg"),
			"html", "비타민",
			true, 1, BigDecimal.ZERO, VendorType.IHB, null);
		Product product = Product.create("260707IHB004", createCmd);

		ProductUpdateCommand keepImages = new ProductUpdateCommand(
			null, "새이름", null, null, null,
			null, null, null, null, null, null, null,
			null, null, null,
			null, null, null,
			null, null, null, null, null,
			null, null, null, null, null);
		product.update(keepImages);

		assertThat(product.getProductName()).isEqualTo("새이름");
		assertThat(product.getSourceImages()).containsExactly("https://img.iherb.com/1.jpg");
		assertThat(product.getHostedImages()).containsExactly("https://r2.dev/img.jpg");
	}

	private static Product createNamed(String brand, String baseName, BigDecimal capacity, MeasureUnit unit,
		int bundle) {
		return Product.create("261129IHB001", new ProductCreateCommand(
			"https://kr.iherb.com/pr/test/1", new BigDecimal("10"), baseName, "orig", brand, "US",
			BigDecimal.ONE, capacity, unit, List.of(), List.of("https://r2.dev/img.jpg"), "html", "비타민",
			true, bundle, BigDecimal.ZERO, VendorType.IHB, null));
	}

	@Test
	@DisplayName("D-372: 새 상품명은 '브랜드 기본명'이고 용량을 넣지 않으며 묶음 1개는 표시하지 않는다")
	void create_namesBrandAndBaseNameWithoutCapacityOrSingleBundle() {
		Product product = createNamed("캘리포니아골드뉴트리션", "오메가3 피쉬 오일 1000mg 500캡슐",
			new BigDecimal("500"), MeasureUnit.EA, 1);

		assertThat(product.getProductName()).isEqualTo("캘리포니아골드뉴트리션 오메가3 피쉬 오일 1000mg 500캡슐");
	}

	@Test
	@DisplayName("D-372: 묶음이 2개 이상이면 상품명 맨 앞에 '(N개) '를 붙인다")
	void create_prefixesBundleCountWhenMoreThanOne() {
		Product product = createNamed("캘리포니아골드뉴트리션", "베이킹소다 454g",
			new BigDecimal("454"), MeasureUnit.G, 2);

		assertThat(product.getProductName()).isEqualTo("(2개) 캘리포니아골드뉴트리션 베이킹소다 454g");
	}

	@Test
	@DisplayName("D-372: 상품명에서 쉼표를 지우고 공백을 정리한다 — 용량이 0이어도 '0'이 들어가지 않는다")
	void create_removesCommasAndCollapsesSpaces() {
		Product product = createNamed("캘리포니아골드뉴트리션", "오메가3 피쉬 오일,  1,000mg, 500정",
			BigDecimal.ZERO, MeasureUnit.UNKNOWN, 3);

		assertThat(product.getProductName()).isEqualTo("(3개) 캘리포니아골드뉴트리션 오메가3 피쉬 오일 1000mg 500정");
	}

	@Test
	@DisplayName("D-372: 천 단위 쉼표(뒤에 숫자 정확히 3자리)만 붙여 지우고 그 밖의 쉼표는 공백으로 바꾼다")
	void composeMarketName_joinsOnlyThousandsSeparators() {
		assertThat(Product.composeMarketName("브랜드", "오메가 3,6,9 1,000mg 10,000IU A, B", 1))
			.isEqualTo("브랜드 오메가 3 6 9 1000mg 10000IU A B");
	}

	@Test
	@DisplayName("D-372: 100자 이하면 줄이지 않는다")
	void composeMarketName_keepsNameUpToHundredChars() {
		String base = "가".repeat(91);

		String name = Product.composeMarketName("브랜드", base, 2);

		assertThat(name).isEqualTo("(2개) 브랜드 " + base).hasSize(100);
	}

	@Test
	@DisplayName("D-372: 100자를 넘으면 1단계로 '(N개) '를 'N개 '로 줄이고, 그것으로 충분하면 '캡슐'은 그대로 둔다")
	void composeMarketName_firstDropsBundleParentheses() {
		String base = "가".repeat(87) + " 500캡슐";

		String name = Product.composeMarketName("브랜드", base, 2);

		assertThat(name).isEqualTo("2개 브랜드 " + base).hasSize(100);
	}

	@Test
	@DisplayName("D-372: 1단계 뒤에도 100자를 넘으면 2단계로 'N캡슐'을 'N정'으로 줄인다")
	void composeMarketName_thenTurnsCapsuleCountIntoJeong() {
		String base = "가".repeat(88) + " 500캡슐";

		String name = Product.composeMarketName("브랜드", base, 2);

		assertThat(name).isEqualTo("2개 브랜드 " + "가".repeat(88) + " 500정").hasSize(100);
	}

	@Test
	@DisplayName("D-372: 묶음 1개 상품도 100자를 넘으면 'N캡슐'을 'N정'으로 줄인다")
	void composeMarketName_singleBundleUsesCapsuleStepOnly() {
		String base = "가".repeat(92) + " 60캡슐";

		String name = Product.composeMarketName("브랜드", base, 1);

		assertThat(name).isEqualTo("브랜드 " + "가".repeat(92) + " 60정").hasSize(100);
	}

	@Test
	@DisplayName("D-372: 두 단계 뒤에도 100자를 넘으면 자르지 않고 줄인 이름을 그대로 둔다")
	void composeMarketName_doesNotTruncateWhenStillTooLong() {
		String base = "가".repeat(120) + " 60캡슐";

		String name = Product.composeMarketName("브랜드", base, 3);

		assertThat(name).isEqualTo("3개 브랜드 " + "가".repeat(120) + " 60정");
		assertThat(name.length()).isGreaterThan(100);
	}
}
