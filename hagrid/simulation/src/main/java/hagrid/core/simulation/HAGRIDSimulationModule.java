package hagrid.core.simulation;

import com.google.inject.Inject;
import com.google.inject.Provides;
import com.google.inject.Singleton;

import hagrid.core.routing.VRPTransportCostsFactory;
import hagrid.core.routing.ZoneBasedTransportCostsFactory;

import org.matsim.api.core.v01.Scenario;

import org.matsim.core.config.Config;
import org.matsim.core.controler.AbstractModule;
import org.matsim.core.controler.OutputDirectoryHierarchy;
import org.matsim.core.controler.events.IterationEndsEvent;
import org.matsim.core.controler.listener.IterationEndsListener;
import org.matsim.core.router.util.TravelTime;
import org.matsim.freight.carriers.CarrierVehicleTypes;
import org.matsim.freight.carriers.Carriers;
import org.matsim.freight.carriers.CarriersUtils;
import org.matsim.freight.carriers.controller.CarrierScoringFunctionFactory;
import org.matsim.freight.carriers.controller.CarrierStrategyManager;
import org.matsim.freight.carriers.usecases.analysis.CarrierScoreStats;
import org.matsim.freight.carriers.usecases.analysis.LegHistogram;

import java.util.Map;

public class HAGRIDSimulationModule extends AbstractModule {

	private final Scenario scenario;

	private final CarrierVehicleTypes types;

	private final Boolean isUsingZones;

	private int maxIterationsMATSim;
	private int jspritIterations;

	private final boolean zoneBasedCachingEnabled;

	private final double zoneBasedEuclideanThresholdMeters;

	private final double uTurnPenaltyCost;

	public HAGRIDSimulationModule(Scenario scenario, Boolean isUsingZones, int maxIterationsMATSim, int jspritIterations,
			boolean zoneBasedCachingEnabled, double zoneBasedEuclideanThresholdMeters,
			double uTurnPenaltyCost) {
		this.types = CarriersUtils.getCarrierVehicleTypes(scenario);
		this.scenario = scenario;
		this.isUsingZones = isUsingZones;
		this.maxIterationsMATSim = maxIterationsMATSim;
		this.jspritIterations = jspritIterations;
		this.zoneBasedCachingEnabled = zoneBasedCachingEnabled;
		this.zoneBasedEuclideanThresholdMeters = zoneBasedEuclideanThresholdMeters;
		this.uTurnPenaltyCost = uTurnPenaltyCost;
	}

	ReplanningStrategies replanningStrategies() {
		return new ReplanningStrategies(types, isUsingZones, maxIterationsMATSim, jspritIterations, uTurnPenaltyCost);
	}

	@Inject
	private Config config;

	@Override
	public void install() {
		// Scoring and replanning function
		ScoringFunctions scoringFunctionFactory = new ScoringFunctions(scenario.getNetwork(), uTurnPenaltyCost);		

		bind(Carriers.class).toProvider(new CarrierProvider()).asEagerSingleton();
		var strategies = replanningStrategies();
		bind(CarrierStrategyManager.class).toProvider(strategies).in(Singleton.class);
		addControlerListenerBinding().toInstance(strategies);

		bind(CarrierScoringFunctionFactory.class).toInstance(scoringFunctionFactory);
		
		bind(VRPTransportCostsFactory.class).to(ZoneBasedTransportCostsFactory.class).in(Singleton.class);


		Carriers carriers = CarriersUtils.getCarriers(scenario);
		var timing = new WhiteLabelTiming(carriers);
		if (timing.isActive()) {
			addEventHandlerBinding().toInstance(timing);
			addControlerListenerBinding().toInstance(timing);
		}

		if (scenario.getScenarioElement("parcelLedger") instanceof ParcelLedger ledger) {
			addEventHandlerBinding().toInstance(ledger);
			addControlerListenerBinding().toInstance(ledger);
			addMobsimListenerBinding().toInstance(ledger);
		}
		var microHubs = new MicroHubTiming(carriers);
		if (microHubs.isActive()) {
			addEventHandlerBinding().toInstance(microHubs);
			addControlerListenerBinding().toInstance(microHubs);
		}

		final CarrierScoreStats scores = new CarrierScoreStats(carriers,
				config.controller().getOutputDirectory() + "/carrier_scores", true);
		final int statInterval = 1;
		final LegHistogram freightOnly = new LegHistogram(900);
		freightOnly.setInclPop(false);
		binder().requestInjection(freightOnly);
		final LegHistogram withoutFreight = new LegHistogram(900);
		binder().requestInjection(withoutFreight);

		addEventHandlerBinding().toInstance(withoutFreight);
		addEventHandlerBinding().toInstance(freightOnly);
		addControlerListenerBinding().toInstance(scores);
		addControlerListenerBinding().toInstance(new IterationEndsListener() {

			@Inject
			private OutputDirectoryHierarchy controlerIO;

			@Override
			public void notifyIterationEnds(IterationEndsEvent event) {
				if (event.getIteration() % statInterval != 0)
					return;
				// write plans
				String dir = controlerIO.getIterationPath(event.getIteration());
//				new CarrierPlanXmlWriterV2(carriers).write(dir + "/" + event.getIteration() + ".carrierPlans.xml");

				// write stats
				freightOnly.writeGraphic(dir + "/" + event.getIteration() + ".legHistogram_freight.png");
				freightOnly.reset(event.getIteration());

				withoutFreight.writeGraphic(dir + "/" + event.getIteration() + ".legHistogram_withoutFreight.png");
				withoutFreight.reset(event.getIteration());
			}
		});

	}

	private class CarrierProvider implements com.google.inject.Provider<Carriers> {
		@Inject
		Scenario scenario;

		private CarrierProvider() {
		}

		public Carriers get() {
			return CarriersUtils.getCarriers(this.scenario);
		}
	}

	@Provides
	@Singleton
	private ZoneBasedTransportCostsFactory provideNetworkBasedTransportCostsFactory(Scenario scenario,
			Carriers carriers, Map<String, TravelTime> travelTimes, Config config) {

		return new ZoneBasedTransportCostsFactory(scenario, carriers, travelTimes, config,
				zoneBasedCachingEnabled, zoneBasedEuclideanThresholdMeters);
	}

}
