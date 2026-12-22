package hagrid.core;

import java.math.BigDecimal;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Providers sharing last-mile depots, vehicles and supply. An empty set disables pooling. */
public record WhiteLabelConfig(List<String> providers, String transshipmentHub, double costPerParcel) {
    public WhiteLabelConfig(List<String> providers) {
        this(providers, "", 0);
    }

    public static final List<String> PROVIDERS =
            List.of("dhl", "hermes", "ups", "amazon", "dpd", "gls", "fedex");
    public static final WhiteLabelConfig OFF = new WhiteLabelConfig(List.of());
    public static final WhiteLabelConfig ALL = new WhiteLabelConfig(PROVIDERS);

    public WhiteLabelConfig {
        Set<String> normalized = new LinkedHashSet<>();
        for (String provider : providers) {
            String name = provider.trim().toLowerCase(Locale.ROOT);
            if (!PROVIDERS.contains(name) || !normalized.add(name)) {
                throw new IllegalArgumentException("Unknown or duplicate White Label provider: " + name);
            }
        }
        providers = List.copyOf(normalized);
        transshipmentHub = transshipmentHub.trim().toLowerCase(Locale.ROOT);
        if (!Double.isFinite(costPerParcel) || costPerParcel < 0) {
            throw new IllegalArgumentException("Invalid transshipment cost per parcel: " + costPerParcel);
        }
        if (providers.isEmpty() && (!transshipmentHub.isEmpty() || costPerParcel != 0)) {
            throw new IllegalArgumentException("Transshipment requires White Label");
        }
    }

    public static WhiteLabelConfig selected(String... providers) {
        if (providers.length == 0) {
            return ALL;
        }
        return new WhiteLabelConfig(List.of(providers));
    }

    public BigDecimal costFor(long inboundParcels) {
        return BigDecimal.valueOf(costPerParcel).multiply(BigDecimal.valueOf(inboundParcels));
    }

    public boolean enabled() {
        return !providers.isEmpty();
    }

    public String operator(String provider) {
        String owner = "dp/dhl".equals(provider) ? "dhl" : provider;
        return providers.contains(owner) ? "wl" : provider;
    }
}
