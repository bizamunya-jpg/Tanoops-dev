package co.tano.tanoops.model;

/**
 * Frontend and backend ports of one environment, with the default scheme.
 */
public record Ports(int frontend, int backend) {

    public Ports {
        check(frontend);
        check(backend);
        if (frontend == backend) {
            throw new IllegalArgumentException("Frontend and backend ports must differ");
        }
    }

    /** Default scheme: prod 3000/8000, staging 3100/8100, test 3200/8200. */
    public static Ports defaultFor(String environment) {
        return switch (environment) {
            case "prod" -> new Ports(3000, 8000);
            case "staging" -> new Ports(3100, 8100);
            case "test" -> new Ports(3200, 8200);
            default -> throw new IllegalArgumentException("Unknown environment: " + environment);
        };
    }

    private static void check(int port) {
        if (port < 1024 || port > 65535) {
            throw new IllegalArgumentException("Port out of range: " + port);
        }
    }
}
