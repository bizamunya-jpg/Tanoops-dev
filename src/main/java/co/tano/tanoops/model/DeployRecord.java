package co.tano.tanoops.model;

import java.time.Instant;

/**
 * One line of the deploy log: when, environment, commit, result.
 */
public record DeployRecord(Instant time, String environment, String commit, boolean success) {

    // TODO
}
