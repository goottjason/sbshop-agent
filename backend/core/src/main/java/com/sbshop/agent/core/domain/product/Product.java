package com.sbshop.agent.core.domain.product;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.sbshop.agent.core.domain.common.BaseEntity;
import com.sbshop.agent.core.domain.product.dto.ProductCreateCommand;
import com.sbshop.agent.core.domain.product.dto.ProductUpdateCommand;
import com.sbshop.agent.core.domain.product.enums.MeasureUnit;
import com.sbshop.agent.core.domain.product.enums.ProductCategory;
import com.sbshop.agent.core.domain.product.enums.StockStatus;
import com.sbshop.agent.core.domain.product.enums.VendorType;
import com.sbshop.agent.core.domain.product.service.BarcodeValidator;
import com.sbshop.agent.core.domain.product.vo.ImageInfo;
import com.sbshop.agent.core.domain.product.vo.LogisticsInfo;
import com.sbshop.agent.core.domain.product.vo.PriceInfo;
import com.sbshop.agent.core.domain.product.vo.ProductSpec;
import com.sbshop.agent.core.domain.product.vo.SourcingInfo;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.annotations.JdbcTypeCode;
import java.sql.Types;

@Slf4j
@Entity
@Table(name = "sb_product")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Product extends BaseEntity {

	@jakarta.persistence.Version
	@Column(name = "revision", nullable = false)
	private long revision;
	public static final int DEFAULT_IN_STOCK_QUANTITY = 999;

	@Column(name = "sb_code", unique = true, nullable = false, length = 50)
	private String sbCode;

	@Column(name = "deleted_at")
	private java.time.LocalDateTime deletedAt;

	@Column(name = "deletion_followup", columnDefinition = "TEXT")
	private String deletionFollowup;

	public void recordDeletionFollowup(String snapshot) {
		// Keep the original evidence when an already soft-deleted product is requested again.
		if (deletedAt == null) this.deletionFollowup = snapshot;
	}

	@Column(name = "source_gone_at")
	private java.time.LocalDateTime sourceGoneAt;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(Types.VARCHAR)
	@Column(name = "source_gone_reason", length = 32)
	private com.sbshop.agent.core.domain.product.enums.SourceGoneReason sourceGoneReason;

	@Column(name = "last_crawl_at")
	private java.time.LocalDateTime lastCrawlAt;

	@Column(name = "last_crawl_error", length = 500)
	private String lastCrawlError;

	@Column(name = "brand", length = 100)
	private String brand;

	@Column(name = "product_name", nullable = false, length = 255)
	private String productName;

	@Column(name = "base_name", length = 255)
	private String baseName;

	@Column(name = "original_name", length = 255)
	private String originalName;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(Types.VARCHAR)
	@Column(name = "category", length = 50)
	private ProductCategory category;

	@Embedded
	private PriceInfo priceInfo;

	@Embedded
	private LogisticsInfo logisticsInfo;

	@Embedded
	private ProductSpec productSpec;

	@Embedded
	private SourcingInfo sourcingInfo;

	@Embedded
	private ImageInfo imageInfo;

	@Column(name = "search_keywords", length = 500)
	private String searchKeywords;

	@Column(name = "detail_html", columnDefinition = "text")
	private String detailHtml;

	@Column(name = "memo", length = 2000)
	private String memo;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(Types.VARCHAR)
	@Column(name = "stock_status", length = 30)
	private StockStatus stockStatus;
	@Column(nullable = false)
	private Integer salesQuantity = 300;

	@Column(name = "restock_date")
	private LocalDate restockDate;

	private Product(
		String sbCode,
		String brand,
		String productName,
		String baseName,
		String originalName,
		ProductCategory category,
		PriceInfo priceInfo,
		LogisticsInfo logisticsInfo,
		ProductSpec productSpec,
		SourcingInfo sourcingInfo,
		ImageInfo imageInfo,
		String searchKeywords,
		String detailHtml,
		String memo) {
		this.sbCode = sbCode;
		this.brand = brand;
		this.productName = productName;
		this.baseName = baseName;
		this.originalName = originalName;
		this.category = category;
		this.priceInfo = priceInfo;
		this.logisticsInfo = logisticsInfo;
		this.productSpec = productSpec;
		this.sourcingInfo = sourcingInfo;
		this.imageInfo = imageInfo;
		this.searchKeywords = searchKeywords;
		this.detailHtml = detailHtml;
		this.memo = memo;
	}

	public static Product create(String sbCode, ProductCreateCommand command) {
		String safeBrand = defaultString(command.brand());
		String safeBaseName = defaultString(command.baseName());
		String safeOriginalName = defaultString(command.originalName());

		ProductCategory category = determineCategory(command.rawCategory());
		String hsCode = determineHsCode(category);

		int bundleQty = defaultIfNull(command.bundleQuantity(), 1);
		BigDecimal cap = defaultIfNull(command.capacity(), BigDecimal.ONE);
		MeasureUnit unit = defaultIfNull(command.measureUnit(), MeasureUnit.UNKNOWN);

		String assembledName = composeMarketName(safeBrand, safeBaseName, bundleQty);
		String searchKeywords = generateSearchKeywords(safeBrand, safeBaseName, safeOriginalName);
		String finalDetailHtml = buildDetailHtml(assembledName, safeOriginalName, bundleQty, cap, unit, command);

		PriceInfo priceInfo = createPriceInfo(command);
		LogisticsInfo logisticsInfo = createLogisticsInfo(command, bundleQty);
		ProductSpec productSpec = createProductSpec(cap, unit, command.barcode(), sbCode);
		ImageInfo imageInfo = createImageInfo(command);
		SourcingInfo sourcingInfo = createSourcingInfo(command, safeBrand, hsCode);

		Product created = new Product(
			sbCode, safeBrand, assembledName, safeBaseName, safeOriginalName,
			category, priceInfo, logisticsInfo, productSpec, sourcingInfo,
			imageInfo, searchKeywords, finalDetailHtml, "{}");
		created.updateStockStatus(command.isAvailable() ? StockStatus.IN_STOCK : StockStatus.OUT_OF_STOCK);
		return created;
	}

	/** A detached candidate: embedded values are replaced, never mutated, by update(). */
	public Product copyForEditPreview() {
		Product copy = new Product(sbCode, brand, productName, baseName, originalName, category,
			priceInfo, logisticsInfo, productSpec, sourcingInfo, imageInfo, searchKeywords, detailHtml, memo);
		copy.stockStatus = stockStatus;
		copy.salesQuantity = salesQuantity;
		copy.restockDate = restockDate;
		return copy;
	}

	public void update(ProductUpdateCommand command) {
		if (command.salesQuantity() != null)
			salesQuantity = command.salesQuantity();
		if (command.brand() != null)
			this.brand = command.brand();
		if (command.name() != null)
			this.productName = command.name();
		if (command.baseName() != null)
			this.baseName = command.baseName();
		if (command.originalName() != null)
			this.originalName = command.originalName();
		if (command.category() != null)
			this.category = command.category();
		if (command.searchKeywords() != null)
			this.searchKeywords = command.searchKeywords();
		if (command.detailHtml() != null)
			this.detailHtml = command.detailHtml();
		if (command.memo() != null)
			this.memo = command.memo();
		if (command.stockStatus() != null)
			this.stockStatus = command.stockStatus();

		updatePriceInfo(command);
		updateLogisticsInfo(command);
		updateProductSpec(command);
		updateSourcingInfo(command);
		updateImageInfo(command);
	}

	public void updateStockStatus(StockStatus status) {
		this.stockStatus = status;
	}

	public void updateRestockDate(LocalDate restockDate) {
		this.restockDate = restockDate;
	}

	public void updateCostPrice(BigDecimal costPrice) {
		if (this.priceInfo == null) {
			this.priceInfo = PriceInfo.builder().costPrice(costPrice).build();
		} else {
			this.priceInfo = this.priceInfo.toBuilder().costPrice(costPrice).build();
		}
	}

	public void updateSourcingStock(Integer stock) {
		if (this.logisticsInfo == null) {
			this.logisticsInfo = LogisticsInfo.builder().stock(stock).build();
		} else {
			this.logisticsInfo = this.logisticsInfo.toBuilder().stock(stock).build();
		}
	}

	public List<String> getHostedImages() {
		if (this.imageInfo == null || this.imageInfo.getHostedImages() == null) {
			return new ArrayList<>();
		}
		return this.imageInfo.getHostedImages();
	}

	public String getRepImageUrl() {
		List<String> images = getHostedImages();
		return images.isEmpty() ? "" : images.get(0);
	}

	public String getSourcingUrl() {
		return sourcingInfo != null ? sourcingInfo.getSourceUrl() : null;
	}

	public BigDecimal getCostPrice() {
		return priceInfo != null ? priceInfo.getCostPrice() : null;
	}

	public BigDecimal getSalePrice() {
		return priceInfo != null ? priceInfo.getSalePrice() : null;
	}

	public Integer getStock() {
		return logisticsInfo != null ? logisticsInfo.getStock() : null;
	}

	public VendorType getVendor() {
		return sourcingInfo != null ? sourcingInfo.getVendor() : null;
	}

	public List<String> getSourceImages() {
		if (this.imageInfo == null || this.imageInfo.getSourceImages() == null) {
			return new ArrayList<>();
		}
		return this.imageInfo.getSourceImages();
	}

	private void updatePriceInfo(ProductUpdateCommand command) {
		boolean hasUpdate = command.costPrice() != null || command.exchangeRate() != null ||
			command.deliveryFee() != null || command.marginRate() != null ||
			command.couponRate() != null || command.minMarginPrice() != null ||
			command.salePrice() != null;
		if (!hasUpdate)
			return;
		PriceInfo.PriceInfoBuilder builder = this.priceInfo != null
			? this.priceInfo.toBuilder() : PriceInfo.builder();
		if (command.costPrice() != null)
			builder.costPrice(command.costPrice());
		if (command.exchangeRate() != null)
			builder.exchangeRate(command.exchangeRate());
		if (command.deliveryFee() != null)
			builder.deliveryFee(command.deliveryFee());
		if (command.marginRate() != null)
			builder.marginRate(command.marginRate());
		if (command.couponRate() != null)
			builder.couponRate(command.couponRate());
		if (command.minMarginPrice() != null)
			builder.minMarginPrice(command.minMarginPrice());
		if (command.salePrice() != null)
			builder.salePrice(command.salePrice());
		this.priceInfo = builder.build();
	}

	private void updateLogisticsInfo(ProductUpdateCommand command) {
		boolean hasUpdate = command.stock() != null || command.weight() != null ||
			command.bundleQuantity() != null;
		if (!hasUpdate)
			return;
		LogisticsInfo.LogisticsInfoBuilder builder = this.logisticsInfo != null
			? this.logisticsInfo.toBuilder() : LogisticsInfo.builder();
		if (command.stock() != null)
			builder.stock(command.stock());
		if (command.weight() != null)
			builder.weight(command.weight());
		if (command.bundleQuantity() != null)
			builder.bundleQuantity(command.bundleQuantity());
		this.logisticsInfo = builder.build();
	}

	private void updateProductSpec(ProductUpdateCommand command) {
		boolean hasUpdate = command.barcode() != null || command.capacity() != null ||
			command.measureUnit() != null;
		if (!hasUpdate)
			return;
		ProductSpec.ProductSpecBuilder builder = this.productSpec != null
			? this.productSpec.toBuilder() : ProductSpec.builder();
		if (command.barcode() != null)
			applyBarcode(builder, command.barcode());
		if (command.capacity() != null)
			builder.capacity(command.capacity());
		if (command.measureUnit() != null)
			builder.measureUnit(command.measureUnit());
		this.productSpec = builder.build();
	}

	private void applyBarcode(ProductSpec.ProductSpecBuilder builder, String rawBarcode) {
		BarcodeValidator.Result checked = BarcodeValidator.validate(rawBarcode);
		if (checked.valid()) {
			builder.barcode(checked.normalized());
			return;
		}
		if (checked.absent()) {
			builder.barcode("");
			return;
		}
		log.warn("[바코드] 수정 시 형식 위반으로 기존 값 유지 sbCode={} 사유={}", this.sbCode, checked.reason());
	}

	private void updateSourcingInfo(ProductUpdateCommand command) {
		boolean hasUpdate = command.vendor() != null || command.sourceUrl() != null ||
			command.manufacturer() != null || command.origin() != null || command.hsCode() != null;
		if (!hasUpdate)
			return;
		SourcingInfo.SourcingInfoBuilder builder = this.sourcingInfo != null
			? this.sourcingInfo.toBuilder() : SourcingInfo.builder();
		if (command.vendor() != null)
			builder.vendor(command.vendor());
		if (command.sourceUrl() != null)
			builder.sourceUrl(command.sourceUrl());
		if (command.manufacturer() != null)
			builder.manufacturer(command.manufacturer());
		if (command.origin() != null)
			builder.origin(command.origin());
		if (command.hsCode() != null)
			builder.hsCode(command.hsCode());
		this.sourcingInfo = builder.build();
	}

	private void updateImageInfo(ProductUpdateCommand command) {
		boolean hasUpdate = command.sourceImages() != null || command.hostedImages() != null;
		if (!hasUpdate)
			return;
		ImageInfo.ImageInfoBuilder builder = this.imageInfo != null
			? this.imageInfo.toBuilder() : ImageInfo.builder();

		if (command.sourceImages() != null)
			builder.sourceImages(command.sourceImages());
		if (command.hostedImages() != null)
			builder.hostedImages(command.hostedImages());
		this.imageInfo = builder.build();
	}

	private static ProductCategory determineCategory(String rawCategory) {
		if (rawCategory == null)
			return ProductCategory.UNKNOWN;
		if (rawCategory.contains("보충제") || rawCategory.contains("미네랄") || rawCategory.contains("비타민")) {
			return ProductCategory.SUPPLEMENT;
		}
		return ProductCategory.UNKNOWN;
	}

	public boolean isDeleted() {
		return deletedAt != null;
	}

	public boolean isSourceGone() {
		return sourceGoneAt != null;
	}

	public void markSourceGone(com.sbshop.agent.core.domain.product.enums.SourceGoneReason reason) {
		if (reason == null) {
			throw new IllegalArgumentException(
				"원본 소멸 사유는 필수다 — 왜 사라졌는지 없이 폐기 후보로 만들지 않는다");
		}
		if (sourceGoneAt == null) {
			this.sourceGoneAt = java.time.LocalDateTime.now();
		}
		this.sourceGoneReason = reason;
	}

	public void clearSourceGone() {
		this.sourceGoneAt = null;
		this.sourceGoneReason = null;
	}

	private static final int MAX_CRAWL_ERROR_LENGTH = 500;

	/**
	 * 크롤 시도가 실패했음을 남긴다 — <b>재고·가격은 건드리지 않는다.</b>
	 *
	 * <p>봇차단·일시 오류로 판매 상태를 흔들면 멀쩡한 상품이 품절이 된다([[D-239]]).
	 * 그렇다고 아무 기록도 안 남기면 그 상품은 조용히 옛 가격으로 굳는다 —
	 * 2026-08-31 F&M 31건이 매 배치마다 실패했는데 상품만 봐서는 알 수 없었다.
	 * 폐기 후보({@code sourceGone})와는 다른 축이다: 폐기는 "원본이 없다", 이쪽은 "확인하지 못했다".
	 */
	public void recordCrawlFailure(String reason) {
		if (reason == null || reason.isBlank()) {
			throw new IllegalArgumentException(
				"크롤 실패 사유는 필수다 — 무엇이 실패했는지 없이 기록하지 않는다");
		}
		this.lastCrawlAt = java.time.LocalDateTime.now();
		this.lastCrawlError = reason.length() > MAX_CRAWL_ERROR_LENGTH
			? reason.substring(0, MAX_CRAWL_ERROR_LENGTH) : reason;
	}

	/** 크롤이 성공했음을 남기고 이전 실패 기록을 지운다 — 복구된 상품이 계속 실패로 보이면 안 된다. */
	public void recordCrawlSuccess() {
		this.lastCrawlAt = java.time.LocalDateTime.now();
		this.lastCrawlError = null;
	}

	public void recordReviewedCrawlSuccess(java.time.Instant collectedAt) {
		this.lastCrawlAt = java.time.LocalDateTime.ofInstant(collectedAt, java.time.ZoneId.systemDefault());
		this.lastCrawlError = null;
	}

	public void markDeleted() {
		if (deletedAt == null) {
			this.deletedAt = java.time.LocalDateTime.now();
		}
	}

	private static String determineHsCode(ProductCategory category) {
		if (category == ProductCategory.SUPPLEMENT) {
			return "2106.90.9099";
		}
		return "";
	}

	private static PriceInfo createPriceInfo(ProductCreateCommand command) {
		BigDecimal cost = defaultIfNull(command.costPrice(), BigDecimal.ZERO);
		BigDecimal margin = defaultIfNull(command.marginRate(), BigDecimal.ZERO);
		BigDecimal sale = cost.multiply(BigDecimal.ONE.add(margin.divide(BigDecimal.valueOf(100))));
		return PriceInfo.builder()
			.costPrice(cost)
			.exchangeRate(BigDecimal.ONE)
			.deliveryFee(BigDecimal.ZERO)
			.marginRate(margin)
			.salePrice(sale)
			.build();
	}

	private static LogisticsInfo createLogisticsInfo(ProductCreateCommand command, int bundleQty) {
		return LogisticsInfo.builder()
			.stock(DEFAULT_IN_STOCK_QUANTITY)
			.weight(defaultIfNull(command.weight(), BigDecimal.ZERO))
			.bundleQuantity(bundleQty)
			.build();
	}

	private static ProductSpec createProductSpec(BigDecimal cap, MeasureUnit unit,
		String rawBarcode, String sbCode) {
		BarcodeValidator.Result checked = BarcodeValidator.validate(rawBarcode);
		if (!checked.valid() && !checked.absent()) {
			log.warn("[바코드] 생성 시 형식 위반으로 저장하지 않음 sbCode={} 사유={}", sbCode, checked.reason());
		}
		return ProductSpec.builder()
			.barcode(checked.valid() ? checked.normalized() : "")
			.capacity(cap)
			.measureUnit(unit)
			.build();
	}

	private static ImageInfo createImageInfo(ProductCreateCommand command) {
		return ImageInfo.builder()
			.sourceImages(command.sourceImages() != null ? command.sourceImages() : new ArrayList<>())
			.hostedImages(command.hostedImages() != null ? command.hostedImages() : new ArrayList<>())
			.build();
	}

	private static SourcingInfo createSourcingInfo(ProductCreateCommand command, String brand, String hsCode) {
		return SourcingInfo.builder()
			.vendor(command.vendor() != null ? command.vendor() : VendorType.IHB)
			.sourceUrl(defaultString(command.sourceUrl()))
			.manufacturer(brand)
			.origin(command.origin() != null ? command.origin() : "상세설명 참조")
			.hsCode(hsCode)
			.build();
	}

	private static String generateSearchKeywords(String brand, String baseName, String originalName) {
		String keywords = String.format("%s,%s,%s", brand, baseName, originalName)
			.replaceAll(",,", ",")
			.replaceAll("^,|,$", "");
		return keywords.length() > 500 ? keywords.substring(0, 499) : keywords;
	}

	private static String buildDetailHtml(String name, String originalName, int bundleCount,
		BigDecimal capacity, MeasureUnit unit, ProductCreateCommand command) {
		List<String> hosted = command.hostedImages() != null ? command.hostedImages() : new ArrayList<>();
		String mainImg = hosted.isEmpty() ? "" : hosted.get(0);
		List<String> addImgs = hosted.size() > 1 ? hosted.subList(1, hosted.size()) : new ArrayList<>();
		return generateTemplateHtml(name, originalName, bundleCount, capacity, unit, mainImg, addImgs,
			command.rawSourceHtml());
	}

	/** Reuses the registered product template with frozen DB inputs and a sanitized source fragment. */
	public static String generateRefreshedDetailHtml(String name, String originalName, int bundleCount,
		BigDecimal capacity, MeasureUnit unit, List<String> images, String sanitizedSourceHtml) {
		List<String> safeImages = images == null ? List.of() : images;
		return generateTemplateHtml(escapeContentText(name), escapeContentText(originalName), bundleCount,
			capacity, unit, safeImages.isEmpty() ? "" : safeImages.getFirst(),
			safeImages.size() > 1 ? safeImages.subList(1, safeImages.size()) : List.of(), sanitizedSourceHtml);
	}

	private static String escapeContentText(String value) {
		return value == null ? "" : value.replace("&", "&amp;").replace("<", "&lt;")
			.replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
	}

	/** 마켓 공통 상품명 상한(쿠팡·스마트스토어·11번가 100, 카페24 250). */
	static final int MARKET_NAME_LIMIT = 100;

	/**
	 * D-372 상품명 규칙(사용자 확정 2026-11-29): "(N개) 브랜드 기본명" — 묶음이 2개 이상일 때만 앞에 "(N개) ".
	 * 용량은 넣지 않는다(주성분 함량·갯수는 기본명에 있다). 쉼표를 지우고 공백을 정리한다.
	 * 100자를 넘으면 (1) "(N개) " → "N개 " (2) "N캡슐" → "N정" 순으로 줄이고, 그래도 넘으면 자르지 않는다
	 * (마켓 등록 준비 단계가 거부한다). 새 상품 생성·편집 재조합(ProductEditPlanner)·등록 화면 미리보기가 함께 쓴다.
	 */
	public static String composeMarketName(String brand, String baseName, int bundleCount) {
		String body = (Objects.toString(brand, "") + " " + Objects.toString(baseName, ""))
			.replaceAll("(?<=\\d),(?=\\d{3}(?!\\d))", "").replace(',', ' ').replaceAll("\\s+", " ").trim();
		String name = bundleCount > 1 ? ("(" + bundleCount + "개) " + body).trim() : body;
		if (name.length() > MARKET_NAME_LIMIT && bundleCount > 1)
			name = (bundleCount + "개 " + body).trim();
		if (name.length() > MARKET_NAME_LIMIT)
			name = name.replaceAll("(?<=\\d)캡슐", "정");
		return name;
	}

	private static String generateTemplateHtml(String name, String originalName, int bundleCount,
		BigDecimal capacity, MeasureUnit measureUnit, String mainImageUrl,
		List<String> additionalImageUrls, String rawSourceHtml) {
		StringBuilder sb = new StringBuilder();
		int capInt = capacity.intValue();

		sb.append(
			"<img src=\"http://ai.esmplus.com/shouldbe2480/notice/sb_top.png\" style=\"margin:0 auto; display:block; max-width:100%;\"><br/><br/>");
		sb.append("<div style=\"text-align: center; margin-bottom: 10px;\">")
			.append("<span style=\"font-size: 22px; color: #00B0A2; font-weight: bold;\">")
			.append(name)
			.append("</span><br/>")
			.append("<span style=\"font-size: 18px; color: #555;\">")
			.append(originalName != null ? originalName : "")
			.append("</span></div><br/><br/>");

		sb.append("<div style=\"text-align: center; margin-bottom: 30px;\">")
			.append("<span style=\"font-size: 20px; color: #EF007C; font-weight: bold;\">")
			.append("[구성품] 총 ")
			.append(bundleCount)
			.append(" 묶음상품 (1개 당 ")
			.append(capInt)
			.append(measureUnit != null ? measureUnit.getDescription() : "")
			.append(")</span></div><br/>");

		if (mainImageUrl != null && !mainImageUrl.isEmpty()) {
			sb.append("<img src=\"").append(mainImageUrl)
				.append("\" style=\"margin:0 auto; display:block; max-width:800px;\"><br/><br/>");
		}
		for (String addImg : additionalImageUrls) {
			sb.append("<img src=\"").append(addImg)
				.append("\" style=\"margin:0 auto; display:block; max-width:800px;\"><br/><br/>");
		}

		sb.append(
			"<div style=\"text-align: left; color: #636363; font-size: 16px; line-height: 1.6; max-width: 800px; margin: 0 auto;\">")
			.append(rawSourceHtml != null ? rawSourceHtml : "")
			.append("</div><br/><br/>");
		sb.append(
			"<img src=\"http://ai.esmplus.com/shouldbe2480/notice/sb_bottom.png\" style=\"margin:0 auto; display:block; max-width:100%;\">");

		return sb.toString();
	}

	private static String defaultString(String str) {
		return str != null ? str : "";
	}

	private static <T> T defaultIfNull(T value, T defaultValue) {
		return value != null ? value : defaultValue;
	}
}
