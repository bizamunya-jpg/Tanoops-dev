package co.tano.tanoops.app;

import co.tano.tanoops.service.BackgroundExecutor;

/**
 * Creates the shared services once and hands them to screens.
 */
public final class AppContext {

    private final BackgroundExecutor executor = new BackgroundExecutor();

    public BackgroundExecutor executor() {
        return executor;
    }

    // TODO add ServerService, DeployService, AppService, HealthService, LogService, DiagnosisService
}
