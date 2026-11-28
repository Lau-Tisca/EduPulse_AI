package com.edupulse.retrievalpost.dto;

/**
 * Body of {@code POST /rerank}, {@code POST /context} and {@code POST /answer}.
 */
public record QueryRequest(String query) {
}
