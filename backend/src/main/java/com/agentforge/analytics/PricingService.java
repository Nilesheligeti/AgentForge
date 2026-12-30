package com.agentforge.analytics;

import java.util.Locale;
import java.util.Map;

import org.springframework.stereotype.Component;

/**
 * Estimated token cost from a small server-side price table.
 * Prices are USD per one million tokens. Ollama runs locally and costs 0.
 * These numbers are estimates for display only, not billing records.
 */
@Component
public class PricingService {

    public record Price(double inputPerMillion, double outputPerMillion) {
    }

    private static final Map<String, Price> PRICES = Map.ofEntries(
            Map.entry("openai/gpt-4o-mini", new Price(0.15, 0.60)),
            Map.entry("openai/gpt-4o", new Price(2.50, 10.00)),
            Map.entry("openai/gpt-4.1-mini", new Price(0.40, 1.60)),
            Map.entry("openai/gpt-4.1", new Price(2.00, 8.00)),
            Map.entry("gemini/gemini-2.0-flash", new Price(0.10, 0.40)),
            Map.entry("gemini/gemini-2.5-flash", new Price(0.30, 2.50)));

    private static final Map<String, Price> PROVIDER_DEFAULTS = Map.of(
            "ollama", new Price(0.0, 0.0),
            "openai", new Price(0.50, 1.50),
            "gemini", new Price(0.10, 0.40));

    public double estimate(String provider, String model, long inputTokens, long outputTokens) {
        if (inputTokens <= 0 && outputTokens <= 0) {
            return 0.0;
        }
        Price price = priceFor(provider, model);
        double cost = (inputTokens / 1_000_000.0) * price.inputPerMillion()
                + (outputTokens / 1_000_000.0) * price.outputPerMillion();
        return Math.round(cost * 1_000_000.0) / 1_000_000.0;
    }

    public Price priceFor(String provider, String model) {
        String normalizedProvider = provider == null ? "" : provider.trim().toLowerCase(Locale.ROOT);
        if (normalizedProvider.equals("ollama")) {
            return PROVIDER_DEFAULTS.get("ollama");
        }
        String normalizedModel = model == null ? "" : model.trim().toLowerCase(Locale.ROOT);
        Price exact = PRICES.get(normalizedProvider + "/" + normalizedModel);
        if (exact != null) {
            return exact;
        }
        return PROVIDER_DEFAULTS.getOrDefault(normalizedProvider, new Price(0.0, 0.0));
    }
}
