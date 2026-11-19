package hagrid.lausitz.drt.stops;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.events.PersonArrivalEvent;
import org.matsim.api.core.v01.events.PersonDepartureEvent;
import org.matsim.api.core.v01.events.handler.PersonArrivalEventHandler;
import org.matsim.api.core.v01.events.handler.PersonDepartureEventHandler;
import org.matsim.api.core.v01.network.Link;
import org.matsim.contrib.drt.passenger.events.DrtRequestSubmittedEvent;
import org.matsim.contrib.drt.passenger.events.DrtRequestSubmittedEventHandler;
import org.matsim.contrib.dvrp.passenger.PassengerDroppedOffEvent;
import org.matsim.contrib.dvrp.passenger.PassengerDroppedOffEventHandler;
import org.matsim.core.controler.AbstractModule;
import org.matsim.testcases.MatsimTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task B7 (spec 2026-11-17 section 4.7), proof on the production scheme (not {@code door2door}): 1c
 * with {@code SharedUseModule}, {@code serviceAreaBased} over a real service-area shapefile and
 * {@code drtStops=virtual}. A parcel's request leaves exactly at the end of its depot activity from
 * the depot link and is dropped off on its door link, without any walk, even though the door lies
 * 1.5 km from the nearest virtual stop; a passenger in the same run rides stop to stop.
 */
@DisplayName("1c parcel access on the production scheme: depot link -> door link, no walk (B7)")
class ParcelAccessEndToEndTest {

    @RegisterExtension
    public MatsimTestUtils utils = new MatsimTestUtils();

    private static Id<Link> depot() {
        return StopFixtures.gridLink(0, 0, 1, 0);
    }
    private static final double DEPOT_END = 8 * 3600.0 + 17.0;

    @Test
    @DisplayName("parcel request from the depot link at the depot end time, dropped off on the door link, no walk")
    void parcelRidesDepotToDoor() throws Exception {
        Recorder rec = new Recorder();
        VirtualStopsScenario.run(Files.createDirectories(Path.of(utils.getOutputDirectory())),
                VirtualStopsScenario.Setup.virtual(300.0).withSharedUse(),
                sc -> {
                    VirtualStopsScenario.addParcel(sc, "parcel_d_1", depot(), new Coord(150, 40), VirtualStopsScenario.longLink(),
                            new Coord(2400, 560), DEPOT_END);
                    VirtualStopsScenario.addPassenger(sc, "pax", new Coord(210, 330), new Coord(690, 770), 8 * 3600.0);
                },
                new AbstractModule() {
                    @Override
                    public void install() {
                        addEventHandlerBinding().toInstance(rec);
                    }
                });

        // request: generator links exactly, submitted at the depot end time (no access-walk delay)
        assertThat(rec.parcelRequests).singleElement().satisfies(e -> {
            assertThat(e.getFromLinkId()).isEqualTo(depot());
            assertThat(e.getToLinkId()).isEqualTo(VirtualStopsScenario.longLink());
            assertThat(e.getTime()).isEqualTo(DEPOT_END);
        });
        // departures: one, drt, at the depot end time; never walk
        assertThat(rec.parcelDepartures).singleElement().satisfies(e -> {
            assertThat(e.getLegMode()).isEqualTo(TransportMode.drt);
            assertThat(e.getLinkId()).isEqualTo(depot());
            assertThat(e.getTime()).isEqualTo(DEPOT_END);
        });
        // delivered: dropped off and arrived on the door link
        assertThat(rec.parcelDropOffs).isEqualTo(1);
        assertThat(rec.parcelArrivals).singleElement().satisfies(e -> {
            assertThat(e.getLegMode()).isEqualTo(TransportMode.drt);
            assertThat(e.getLinkId()).isEqualTo(VirtualStopsScenario.longLink());
        });
        // the passenger in the same run walks to and from its stops
        assertThat(rec.paxDepartureModes).containsExactly(TransportMode.walk, TransportMode.drt, TransportMode.walk);
    }

    private static final class Recorder implements DrtRequestSubmittedEventHandler, PersonDepartureEventHandler,
            PersonArrivalEventHandler, PassengerDroppedOffEventHandler {
        final List<DrtRequestSubmittedEvent> parcelRequests = new ArrayList<>();
        final List<PersonDepartureEvent> parcelDepartures = new ArrayList<>();
        final List<PersonArrivalEvent> parcelArrivals = new ArrayList<>();
        final List<String> paxDepartureModes = new ArrayList<>();
        int parcelDropOffs;

        @Override
        public void handleEvent(DrtRequestSubmittedEvent e) {
            if (e.getPersonIds().stream().anyMatch(id -> id.toString().startsWith("parcel_"))) {
                parcelRequests.add(e);
            }
        }

        @Override
        public void handleEvent(PersonDepartureEvent e) {
            if (e.getPersonId().toString().startsWith("parcel_")) {
                parcelDepartures.add(e);
            } else if ("pax".equals(e.getPersonId().toString())) {
                paxDepartureModes.add(e.getLegMode());
            }
        }

        @Override
        public void handleEvent(PersonArrivalEvent e) {
            if (e.getPersonId().toString().startsWith("parcel_")) {
                parcelArrivals.add(e);
            }
        }

        @Override
        public void handleEvent(PassengerDroppedOffEvent e) {
            if (e.getPersonId().toString().startsWith("parcel_")) {
                parcelDropOffs++;
            }
        }

        @Override
        public void reset(int iteration) {
            parcelRequests.clear();
            parcelDepartures.clear();
            parcelArrivals.clear();
            paxDepartureModes.clear();
            parcelDropOffs = 0;
        }
    }
}
