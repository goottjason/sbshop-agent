package com.sbshop.agent.api.dto.product;

import com.sbshop.agent.core.application.sourcing.dto.ScrapedProductDto;
import com.sbshop.agent.core.domain.product.Product;
import java.math.BigDecimal;
import java.util.List;

public record ProductSourcingResponse(
	String sourceUrl,
	String baseName,
	String originalName,
	String brand,
	BigDecimal costPrice,
	BigDecimal listPrice,
	BigDecimal discountPrice,
	int discountType,
	int couponRate,
	int salesDiscount,
	boolean isAvailable,
	List<String> sourceImages,
	String rawCategory,
	BigDecimal capacity,
	String unit,
	String measureUnit,
	String assembledNamePreview) {

	public static ProductSourcingResponse from(ScrapedProductDto dto) {
		String preview = "";
		if (dto.brand() != null && dto.baseName() != null) {
			// D-372: 미리보기 = 실제 생성 이름(등록 화면 기본 묶음 1개).
			preview = Product.composeMarketName(dto.brand(), dto.baseName(), 1);
		}
		return new ProductSourcingResponse(
			dto.sourceUrl(), dto.baseName(), dto.originalName(), dto.brand(),
			dto.costPrice(), dto.listPrice(), dto.discountPrice(),
			dto.discountType(), dto.couponRate(), dto.salesDiscount(),
			dto.isAvailable(), dto.sourceImages(), dto.rawCategory(),
			dto.capacity(), dto.unit(), dto.inferMeasureUnit().name(), preview);
	}
}
