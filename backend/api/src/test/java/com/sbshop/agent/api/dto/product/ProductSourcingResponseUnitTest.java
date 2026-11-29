package com.sbshop.agent.api.dto.product;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sbshop.agent.core.application.sourcing.dto.ScrapedProductDto;
import java.math.BigDecimal;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ProductSourcingResponseUnitTest {
	@ParameterizedTest
	@CsvSource({"capsules, CAPSULE", "정, TABLET", "ml, ML", "g, G", "oz, OZ", ", UNKNOWN"})
	void exposesTheNormalizedUnitNeededToPreserveCapacityOnSave(String raw, String expected) {
		var response = ProductSourcingResponse.from(ScrapedProductDto.builder()
			.brand("브랜드").baseName("상품").capacity(new BigDecimal("60")).unit(raw).build());
		var json = new ObjectMapper().valueToTree(response);

		assertThat(json.path("measureUnit").asText()).isEqualTo(expected);
	}

	@Test
	@DisplayName("D-372: 등록 화면 미리보기는 실제 생성 규칙(Product.composeMarketName, 묶음 1개)과 같은 이름을 보여 준다")
	void previewUsesTheSameNameRuleAsProductCreation() {
		var response = ProductSourcingResponse.from(ScrapedProductDto.builder()
			.brand("캘리포니아골드뉴트리션").baseName("크레아틴 무맛 454g")
			.capacity(new BigDecimal("454")).unit("g").build());

		assertThat(response.assembledNamePreview()).isEqualTo("캘리포니아골드뉴트리션 크레아틴 무맛 454g");
	}
}
