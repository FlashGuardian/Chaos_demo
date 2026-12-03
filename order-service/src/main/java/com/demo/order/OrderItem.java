package com.demo.order;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

public record OrderItem(@NotBlank String sku, @Min(1) @Max(100000) int quantity) {}
