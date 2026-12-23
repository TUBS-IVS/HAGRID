package hagrid.hannover;

import com.google.inject.AbstractModule;
import com.google.inject.Provides;
import com.google.inject.Singleton;

import hagrid.core.HagridConfig;
import hagrid.hannover.demand.CarrierGenerator;
import hagrid.hannover.demand.DeliveryGenerator;
import hagrid.hannover.demand.DemandProcessor;
import hagrid.hannover.demand.LogisticsDataProcessor;
import hagrid.hannover.demand.NetworkProcessor;

import org.matsim.api.core.v01.Scenario;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.scenario.ScenarioUtils;

public class HagridModule extends AbstractModule {

    private final String configFilePath;
    private Config config;
    private Scenario scenario;
    private HagridConfig hagridConfig;

    public HagridModule(String configFilePath) {
        this.configFilePath = configFilePath;
    }

    @Override
    protected void configure() {
        this.config = ConfigUtils.loadConfig(configFilePath);
        // Step A reads the network in NetworkProcessor. Step B owns the dynamic MATSim inputs.
        config.network().setInputFile(null);
        config.network().setChangeEventsInputFile(null);
        config.network().setTimeVariantNetwork(false);
        this.scenario = ScenarioUtils.loadScenario(config);
        this.hagridConfig = new HagridConfig();
        this.scenario.addScenarioElement("hagridConfig", hagridConfig);

        // Bind NetworkProcessor as a singleton.
        bind(NetworkProcessor.class).in(Singleton.class);
        // Bind LogisticsDataProcessor as a singleton.
        bind(LogisticsDataProcessor.class).in(Singleton.class);
        // Bind DemandProcessor as a singleton.
        bind(DemandProcessor.class).in(Singleton.class);
        // Bind DeliveryGenerator as a singleton.
        bind(DeliveryGenerator.class).in(Singleton.class);
        // Bind CarrierGenerator as a singleton.
        bind(CarrierGenerator.class).in(Singleton.class);
    }

    @Provides
    @Singleton
    public Config provideConfig() {
        return this.config;
    }

    @Provides
    @Singleton
    public Scenario provideScenario() {
        return this.scenario;
    }

    @Provides
    @Singleton
    public HagridConfig provideHagridConfig() {
        return this.hagridConfig;
    }
}
