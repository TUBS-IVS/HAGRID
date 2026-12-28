package hagrid.core.util;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import lombok.Builder;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;
import org.matsim.api.core.v01.Coord;

@Getter
@Setter
@ToString
@Builder(toBuilder = true)
public class Delivery {

  private final HashMap<String, Integer> supplyDistribution;
  private String id;
  private String originalStopId;
  private String customerLinkId;
  private Coord coordinate;
  private String provider;
  private int amount;
  private ParcelType parcelType;
  private String postalCode;
  private ArrayList<Double> individualWeights;
  private DeliveryMode deliveryMode;
  private String stopType;
  private String municipality;
  private List<Parcel> parcels;

  /** Identity and weight stay with the parcel across pooling and vehicle changes. */
  public record Parcel(String id, String provider, double weightKg) {
    public Parcel {
      if (id == null
          || id.isBlank()
          || provider == null
          || provider.isBlank()
          || !Double.isFinite(weightKg)
          || weightKg < 0) {
        throw new IllegalArgumentException("Invalid parcel " + id + " from " + provider);
      }
    }

    public long seed(long comparisonSeed, String purpose) {
      return seed(comparisonSeed, id, purpose);
    }

    /** Order-independent random stream for one comparison date, parcel and purpose. */
    public static long seed(long comparisonSeed, String id, String purpose) {
      long hash = comparisonSeed;
      for (int i = 0; i < id.length(); i++) {
        hash = 31 * hash + id.charAt(i);
      }
      return 31 * hash + purpose.hashCode();
    }
  }

  /** Keep the legacy weight vector in exactly the same order as the parcel identities. */
  public Delivery withParcels(List<Parcel> selected) {
    var weights = new ArrayList<Double>(selected.size());
    for (var parcel : selected) {
      weights.add(parcel.weightKg());
    }
    return toBuilder()
        .parcels(List.copyOf(selected))
        .individualWeights(weights)
        .amount(selected.size())
        .build();
  }

  /** Enumeration representing the type of delivery. */
  public enum ParcelType {
    MIXED,
    B2B,
    B2C,
    C2C,
    WHITE_LABEL
  }

  /** Enumeration representing the delivery mode. */
  public enum DeliveryMode {
    HOME,
    PARCEL_LOCKER,
    PARCEL_LOCKER_EXISTING
  }
}
